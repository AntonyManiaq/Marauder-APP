//! Audio devices. The graph is rendered inside the callback of the main device (ASIO, WASAPI, DirectSound, MME -
//! through the PortAudio library that is shipped next to the program), so the path "input of the interface -> mixer
//! -> output" is one driver buffer in and one out. A second output device or separate input devices run on their own
//! clocks and are coupled through small buffers with drift correction. When nothing is started (or in test mode) a
//! timer-driven NULL device keeps the engine running.
use super::graph::{Meters, Renderer, NIN, NOUT};
use super::rec::WavWriter;
use super::ring::Ring;
use libloading::Library;
use serde_json::{json, Value};
use std::ffi::CStr;
use std::os::raw::{c_char, c_int, c_long, c_ulong, c_void};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{channel, Receiver, Sender};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

pub const NULL_DEV: i32 = -100;
const CAP: usize = 8192;

/* ------------------------------------------------------------------ PortAudio bindings */

#[repr(C)]
struct PaDeviceInfo {
    struct_version: c_int,
    name: *const c_char,
    host_api: c_int,
    max_in: c_int,
    max_out: c_int,
    low_in: f64,
    low_out: f64,
    high_in: f64,
    high_out: f64,
    sr: f64,
}
#[repr(C)]
struct PaHostApiInfo {
    struct_version: c_int,
    type_id: c_int,
    name: *const c_char,
    device_count: c_int,
    def_in: c_int,
    def_out: c_int,
}
#[repr(C)]
struct PaStreamParameters {
    device: c_int,
    channels: c_int,
    format: c_ulong,
    latency: f64,
    host_info: *mut c_void,
}
#[repr(C)]
struct PaStreamInfo {
    struct_version: c_int,
    in_latency: f64,
    out_latency: f64,
    sr: f64,
}
type PaCb = unsafe extern "C" fn(*const c_void, *mut c_void, c_ulong, *const c_void, c_ulong, *mut c_void) -> c_int;
const PA_FLOAT32: c_ulong = 1;
const PA_CLIP_OFF: c_ulong = 1;
const PA_DITHER_OFF: c_ulong = 2;
const API_ASIO: i32 = 3;
const API_CORE: i32 = 5; // Core Audio (macOS)

/// Core Audio only (pa_mac_core.h): passed as the host-specific part of the stream parameters.
#[repr(C)]
struct PaMacCoreStreamInfo {
    size: c_ulong,
    host_api_type: c_int,
    version: c_ulong,
    flags: c_ulong,
    channel_map: *const i32,
    channel_map_size: c_ulong,
}
/// paMacCorePro: PortAudio may set the sample rate and the buffer size of the device itself, so the chosen buffer is the
/// real hardware buffer (without the flag PortAudio keeps the device as it is and converts, which costs latency).
const PA_MAC_CORE_PRO: c_ulong = 0x01;

/// Inputs and outputs of one device run in one driver callback (ASIO, Core Audio): pass-through adds no buffer.
fn duplex_api(api: i32) -> bool {
    api == API_ASIO || api == API_CORE
}

/// Android: AAudio behind the same table of functions (the automated checks use it on Linux too).
#[cfg(any(target_os = "android", target_os = "linux"))]
#[path = "aaudio.rs"]
pub mod aaudio;

struct Pa {
    _lib: Option<Library>,
    file: String,
    init: unsafe extern "C" fn() -> c_int,
    terminate: unsafe extern "C" fn() -> c_int,
    dev_count: unsafe extern "C" fn() -> c_int,
    dev_info: unsafe extern "C" fn(c_int) -> *const PaDeviceInfo,
    api_count: unsafe extern "C" fn() -> c_int,
    api_info: unsafe extern "C" fn(c_int) -> *const PaHostApiInfo,
    open: unsafe extern "C" fn(*mut *mut c_void, *const PaStreamParameters, *const PaStreamParameters, f64, c_ulong, c_ulong, Option<PaCb>, *mut c_void) -> c_int,
    start: unsafe extern "C" fn(*mut c_void) -> c_int,
    stop: unsafe extern "C" fn(*mut c_void) -> c_int,
    close: unsafe extern "C" fn(*mut c_void) -> c_int,
    stream_info: unsafe extern "C" fn(*mut c_void) -> *const PaStreamInfo,
    err_text: unsafe extern "C" fn(c_int) -> *const c_char,
    fmt_ok: unsafe extern "C" fn(*const PaStreamParameters, *const PaStreamParameters, f64) -> c_int,
    version: Option<unsafe extern "C" fn() -> *const c_char>,
    asio_sizes: Option<unsafe extern "C" fn(c_int, *mut c_long, *mut c_long, *mut c_long, *mut c_long) -> c_int>,
    asio_out_name: Option<unsafe extern "C" fn(c_int, c_int, *mut *const c_char) -> c_int>,
    asio_in_name: Option<unsafe extern "C" fn(c_int, c_int, *mut *const c_char) -> c_int>,
    asio_panel: Option<unsafe extern "C" fn(c_int, *mut c_void) -> c_int>,
    mac_setup: Option<unsafe extern "C" fn(*mut PaMacCoreStreamInfo, c_ulong)>,
    mac_ch_name: Option<unsafe extern "C" fn(c_int, c_int, bool) -> *const c_char>,
    mac_buf_range: Option<unsafe extern "C" fn(c_int, *mut c_long, *mut c_long) -> c_int>,
    ok: bool,
}

unsafe fn cstr(p: *const c_char) -> String {
    if p.is_null() {
        String::new()
    } else {
        CStr::from_ptr(p).to_string_lossy().into_owned()
    }
}

impl Pa {
    fn load(dir: &PathBuf, log: &mut Vec<String>) -> Option<Pa> {
        #[cfg(any(target_os = "android", target_os = "linux"))]
        if cfg!(target_os = "android") || std::env::var_os("DJM800_AAUDIO").is_some() {
            let mut pa = Pa {
                _lib: None,
                file: "AAudio".into(),
                init: aaudio::pa_init,
                terminate: aaudio::pa_terminate,
                dev_count: aaudio::pa_dev_count,
                dev_info: aaudio::pa_dev_info,
                api_count: aaudio::pa_api_count,
                api_info: aaudio::pa_api_info,
                open: aaudio::pa_open,
                start: aaudio::pa_start,
                stop: aaudio::pa_stop,
                close: aaudio::pa_close,
                stream_info: aaudio::pa_stream_info,
                err_text: aaudio::pa_err_text,
                fmt_ok: aaudio::pa_fmt_ok,
                version: Some(aaudio::pa_version),
                asio_sizes: None,
                asio_out_name: None,
                asio_in_name: None,
                asio_panel: None,
                mac_setup: None,
                mac_ch_name: None,
                mac_buf_range: None,
                ok: false,
            };
            let e = unsafe { (pa.init)() };
            if e != 0 {
                log.push(format!("AAudio: {}", pa.err(e)));
                return None;
            }
            pa.ok = true;
            return Some(pa);
        }
        let names: &[&str] = if cfg!(windows) {
            &["libportaudio64bit-asio.dll", "portaudio-asio.dll", "libportaudio64bit.dll", "portaudio_x64.dll", "portaudio.dll"]
        } else if cfg!(target_os = "macos") {
            &["libportaudio.dylib", "libportaudio.2.dylib"]
        } else {
            &["libportaudio.so.2", "libportaudio.so", "libportaudio.dylib"]
        };
        for n in names {
            // next to the program; inside a macOS application bundle (Contents/MacOS -> Contents/Frameworks); then the
            // system search path and, on macOS, the folders of Homebrew (brew install portaudio)
            let mut cands = vec![dir.join(n)];
            if dir.ends_with("Contents/MacOS") {
                if let Some(c) = dir.parent() {
                    cands.push(c.join("Frameworks").join(n));
                }
            }
            cands.push(PathBuf::from(n));
            if cfg!(target_os = "macos") {
                cands.push(PathBuf::from("/opt/homebrew/lib").join(n));
                cands.push(PathBuf::from("/usr/local/lib").join(n));
            }
            for path in cands.iter() {
                if cfg!(windows) && path.is_relative() {
                    continue; // only the library shipped with the program
                }
                let lib = match unsafe { Library::new(path) } {
                    Ok(l) => l,
                    Err(e) => {
                        if path.exists() {
                            log.push(format!("{}: {}", path.display(), e));
                        }
                        continue;
                    }
                };
                unsafe {
                    macro_rules! sym {
                        ($name:expr) => {
                            match lib.get($name) {
                                Ok(s) => *s,
                                Err(e) => {
                                    log.push(format!("{}: {}", n, e));
                                    continue;
                                }
                            }
                        };
                    }
                    macro_rules! opt {
                        ($name:expr) => {
                            lib.get($name).ok().map(|s| *s)
                        };
                    }
                    let mut pa = Pa {
                        file: n.to_string(),
                        init: sym!(b"Pa_Initialize\0"),
                        terminate: sym!(b"Pa_Terminate\0"),
                        dev_count: sym!(b"Pa_GetDeviceCount\0"),
                        dev_info: sym!(b"Pa_GetDeviceInfo\0"),
                        api_count: sym!(b"Pa_GetHostApiCount\0"),
                        api_info: sym!(b"Pa_GetHostApiInfo\0"),
                        open: sym!(b"Pa_OpenStream\0"),
                        start: sym!(b"Pa_StartStream\0"),
                        stop: sym!(b"Pa_StopStream\0"),
                        close: sym!(b"Pa_CloseStream\0"),
                        stream_info: sym!(b"Pa_GetStreamInfo\0"),
                        err_text: sym!(b"Pa_GetErrorText\0"),
                        fmt_ok: sym!(b"Pa_IsFormatSupported\0"),
                        version: opt!(b"Pa_GetVersionText\0"),
                        asio_sizes: opt!(b"PaAsio_GetAvailableBufferSizes\0"),
                        asio_out_name: opt!(b"PaAsio_GetOutputChannelName\0"),
                        asio_in_name: opt!(b"PaAsio_GetInputChannelName\0"),
                        asio_panel: opt!(b"PaAsio_ShowControlPanel\0"),
                        mac_setup: opt!(b"PaMacCore_SetupStreamInfo\0"),
                        mac_ch_name: opt!(b"PaMacCore_GetChannelName\0"),
                        mac_buf_range: opt!(b"PaMacCore_GetBufferSizeRange\0"),
                        _lib: Some(lib),
                        ok: false,
                    };
                    let e = (pa.init)();
                    if e != 0 {
                        log.push(format!("{}: Pa_Initialize: {}", n, cstr((pa.err_text)(e))));
                        continue;
                    }
                    pa.ok = true;
                    return Some(pa);
                }
            }
        }
        None
    }
    fn err(&self, e: c_int) -> String {
        unsafe { cstr((self.err_text)(e)) }
    }
    fn dev(&self, i: i32) -> Option<&PaDeviceInfo> {
        unsafe { (self.dev_info)(i).as_ref() }
    }
    fn api_type(&self, i: i32) -> i32 {
        self.dev(i).and_then(|d| unsafe { (self.api_info)(d.host_api).as_ref() }).map(|a| a.type_id).unwrap_or(-1)
    }
    /// Host-specific stream settings of a device: Core Audio gets the "Pro" mode, the other drivers nothing.
    fn host_info(&self, dev: i32) -> Option<Box<PaMacCoreStreamInfo>> {
        if self.api_type(dev) != API_CORE {
            return None;
        }
        let mut h = Box::new(PaMacCoreStreamInfo { size: std::mem::size_of::<PaMacCoreStreamInfo>() as c_ulong, host_api_type: API_CORE, version: 1, flags: PA_MAC_CORE_PRO, channel_map: std::ptr::null(), channel_map_size: 0 });
        if let Some(f) = self.mac_setup {
            unsafe { f(&mut *h, PA_MAC_CORE_PRO) }; // the library fills in its own size and version
        }
        Some(h)
    }
    fn list(&self, probe_asio: bool) -> (Vec<Value>, Vec<Value>) {
        let mut apis = Vec::new();
        let mut devs = Vec::new();
        unsafe {
            for a in 0..(self.api_count)().max(0) {
                if let Some(i) = (self.api_info)(a).as_ref() {
                    apis.push(json!({"name": cstr(i.name), "type": i.type_id, "defOut": i.def_out, "defIn": i.def_in, "count": i.device_count}));
                }
            }
            for i in 0..(self.dev_count)().max(0) {
                let d = match self.dev(i) {
                    Some(d) => d,
                    None => continue,
                };
                let api = (self.api_info)(d.host_api).as_ref();
                let ty = api.map(|a| a.type_id).unwrap_or(-1);
                let mut v = json!({"i": i, "name": cstr(d.name), "api": api.map(|a| cstr(a.name)).unwrap_or_default(), "apiType": ty,
                    "ins": d.max_in, "outs": d.max_out, "sr": d.sr, "lowOut": d.low_out, "lowIn": d.low_in});
                if ty == API_ASIO && probe_asio {
                    if let Some(fsz) = self.asio_sizes {
                        let (mut mn, mut mx, mut pf, mut gr): (c_long, c_long, c_long, c_long) = (0, 0, 0, 0);
                        if fsz(i, &mut mn, &mut mx, &mut pf, &mut gr) == 0 {
                            v["asio"] = json!({"min": mn, "max": mx, "pref": pf, "gran": gr});
                        }
                    }
                    let names = |f: Option<unsafe extern "C" fn(c_int, c_int, *mut *const c_char) -> c_int>, n: c_int| -> Vec<String> {
                        let mut out = Vec::new();
                        if let Some(f) = f {
                            for c in 0..n.min(64) {
                                let mut p: *const c_char = std::ptr::null();
                                out.push(if f(i, c, &mut p) == 0 { cstr(p) } else { String::new() });
                            }
                        }
                        out
                    };
                    v["outNames"] = json!(names(self.asio_out_name, d.max_out));
                    v["inNames"] = json!(names(self.asio_in_name, d.max_in));
                }
                if ty == API_CORE && probe_asio {
                    // buffer sizes the device accepts ("pref" 0: Core Audio has no size preferred by the driver)
                    if let Some(f) = self.mac_buf_range {
                        let (mut mn, mut mx): (c_long, c_long) = (0, 0);
                        if f(i, &mut mn, &mut mx) == 0 && mn > 0 && mx >= mn {
                            v["asio"] = json!({"min": mn, "max": mx, "pref": 0, "gran": 0});
                        }
                    }
                    // channel names of the device; PortAudio makes up "<device>: <number>" when the driver has none, and some
                    // drivers name their channels just "1", "2", ... - neither says more than the channel number already shown
                    if let Some(f) = self.mac_ch_name {
                        let made_up = format!("{}: ", cstr(d.name));
                        let names = |n: c_int, input: bool| -> Vec<String> {
                            (0..n.min(64)).map(|c| cstr(f(i, c, input))).map(|s| if s.starts_with(&made_up) || s.trim().chars().all(|c| c.is_ascii_digit()) { String::new() } else { s.trim().to_string() }).collect()
                        };
                        v["outNames"] = json!(names(d.max_out, false));
                        v["inNames"] = json!(names(d.max_in, true));
                    }
                }
                devs.push(v);
            }
        }
        (apis, devs)
    }
}

/* ------------------------------------------------------------------ coupling of a second clock domain */

/// Reads a stereo ring that is filled at another sample clock (a second sound card): linear resampling whose ratio follows the
/// fill level.
///
/// The two devices deliver blocks at unrelated moments, so the number of frames found in the ring depends on how long ago the
/// producer delivered its last block - a sawtooth of one producer block that slides slowly as the clocks drift. Regulating on that
/// raw number makes the loop hunt. The reader therefore adds what the producer has "played into its next block" since its last
/// delivery (time stamp of the push), which gives a smooth level, and holds that level at
/// reserve + one producer block + one consumer block with a slow PI loop. The ring can then never run dry in normal operation.
pub struct Reader {
    ring: Arc<Ring>,
    ratio: f64,   // producer frames per consumer frame
    psr: f64,     // producer rate
    frac: f64,
    reserve: f64, // frames at the producer rate kept beyond the two blocks
    swing: f64,   // extra level learnt from underruns
    primed: bool,
    last_avail: usize,
    pb: f64,      // producer block (largest step seen)
    waited: f64,  // consumer frames spent waiting
    level: f64,   // smoothed level
    integ: f64,
    adj: f64,
    out_sr: f64,
    slot: usize,
    meters: Arc<Meters>,
}
impl Reader {
    fn new(ring: Arc<Ring>, producer_sr: f64, consumer_sr: f64, target_ms: f64, slot: usize, meters: Arc<Meters>) -> Reader {
        let t = target_ms.max(5.0).min(500.0) / 1000.0 * producer_sr;
        meters.aux_fill[slot].store(0, Ordering::Relaxed);
        Reader {
            ring,
            ratio: producer_sr / consumer_sr,
            psr: producer_sr,
            frac: 0.0,
            reserve: (t * 0.5).max(0.002 * producer_sr),
            swing: 0.0,
            primed: false,
            last_avail: 0,
            pb: 0.0,
            waited: 0.0,
            level: 0.0,
            integ: 0.0,
            adj: 0.0,
            out_sr: consumer_sr,
            slot,
            meters,
        }
    }
    fn silence(l: &mut [f32], r: &mut [f32]) {
        l.iter_mut().for_each(|x| *x = 0.0);
        r.iter_mut().for_each(|x| *x = 0.0);
    }
    fn read(&mut self, l: &mut [f32], r: &mut [f32]) {
        let n = l.len();
        let mut avail = self.ring.len() / 2;
        let cb = n as f64 * self.ratio;
        // frames the producer has collected for its next block since the last delivery
        let since = ((super::ring::now_us().saturating_sub(self.ring.stamp())) as f64 * 1e-6 * self.psr).min(self.pb);
        let goal = self.reserve + self.pb + cb + self.swing;
        if !self.primed {
            // watch the producer for a moment to learn the size of its blocks
            if avail > self.last_avail {
                self.pb = self.pb.max((avail - self.last_avail) as f64);
            }
            self.last_avail = avail;
            self.waited += n as f64;
            let start = (goal - since).max(cb + 4.0);
            if self.waited < 0.12 * self.out_sr || self.pb == 0.0 || (avail as f64) < start {
                if (avail as f64) > goal * 4.0 + 8.0 * cb {
                    self.ring.skip(2 * (avail - goal as usize)); // do not let the ring grow while waiting
                    self.last_avail = goal as usize;
                }
                Reader::silence(l, r);
                return;
            }
            self.ring.skip(2 * (avail - start as usize));
            avail = self.ring.len() / 2;
            self.primed = true;
            self.frac = 0.0;
            self.level = goal;
            self.integ = 0.0;
            self.adj = 0.0;
        }
        let step = self.ratio * (1.0 + self.adj);
        let need = (self.frac + step * n as f64).ceil() as usize + 2;
        if avail < need {
            // the producer fell behind: silence, then start again from a higher level
            Reader::silence(l, r);
            self.primed = false;
            self.waited = 0.0;
            self.last_avail = avail;
            self.swing = (self.swing + self.reserve * 0.5 + cb * 0.25).min(0.25 * self.psr);
            self.meters.aux_slips.fetch_add(1, Ordering::Relaxed);
            return;
        }
        if avail as f64 > goal * 4.0 + 8.0 * cb {
            let keep = (goal as usize).max(need);
            self.ring.skip(2 * (avail - keep));
            avail = keep;
            self.level = goal;
            self.integ = 0.0;
            self.meters.aux_slips.fetch_add(1, Ordering::Relaxed);
        }
        for i in 0..n {
            let p = self.frac + step * i as f64;
            let k = p as usize;
            let t = (p - k as f64) as f32;
            l[i] = self.ring.peek(2 * k) * (1.0 - t) + self.ring.peek(2 * k + 2) * t;
            r[i] = self.ring.peek(2 * k + 1) * (1.0 - t) + self.ring.peek(2 * k + 3) * t;
        }
        let adv = self.frac + step * n as f64;
        let used = adv as usize;
        self.frac = adv - used as f64;
        self.ring.skip(2 * used);
        // regulation: smooth level -> goal. PI loop on an integrating plant, critically damped (kp = 0.5 1/s, ki = kp² / 4)
        let dt = n as f64 / self.out_sr;
        self.level += (avail as f64 + since - self.level) * (dt / 0.3).min(1.0);
        let e = (self.level - goal) / self.psr; // seconds of sound too much (+) or too little (-)
        let raw = e * 0.5 + self.integ;
        if raw.abs() < 0.012 {
            self.integ = (self.integ + e * 0.0625 * dt).max(-0.01).min(0.01); // no wind-up while the correction is at its limit
        }
        self.adj = raw.max(-0.012).min(0.012);
        // sound waiting in the link on average (the producer block arrives at once, the consumer block leaves at once)
        self.meters.aux_fill[self.slot].store(((self.level - 0.5 * self.pb - 0.5 * cb).max(0.0) / self.psr * 1e6) as u32, Ordering::Relaxed);
    }
}

/* ------------------------------------------------------------------ callbacks */

pub struct MainCb {
    r: Arc<Mutex<Renderer>>,
    meters: Arc<Meters>,
    sr: f64,
    in_ch: usize,
    out_ch: usize,
    in_map: [Option<[usize; 2]>; NIN],
    out_map: [Option<[usize; 2]>; NOUT],
    aux_in: [Option<Reader>; NIN],
    aux_out: [Option<Arc<Ring>>; NOUT],
    bi: Vec<Vec<f32>>, // NIN * 2 planar buffers
    bo: Vec<Vec<f32>>, // NOUT * 2
    il: Vec<f32>,
}
impl MainCb {
    fn new(r: Arc<Mutex<Renderer>>, meters: Arc<Meters>, sr: f64) -> MainCb {
        MainCb {
            r,
            meters,
            sr,
            in_ch: 0,
            out_ch: 0,
            in_map: [None; NIN],
            out_map: [None; NOUT],
            aux_in: Default::default(),
            aux_out: Default::default(),
            bi: (0..NIN * 2).map(|_| vec![0.0; CAP]).collect(),
            bo: (0..NOUT * 2).map(|_| vec![0.0; CAP]).collect(),
            il: vec![0.0; CAP * 2],
        }
    }
    fn process(&mut self, inp: Option<&[f32]>, out: &mut [f32], n: usize) {
        let t0 = Instant::now();
        let mut done = 0;
        while done < n {
            let m = (n - done).min(CAP);
            for k in 0..NIN {
                let (a, b) = self.bi.split_at_mut(2 * k + 1);
                let (l, r) = (&mut a[2 * k][..m], &mut b[0][..m]);
                match (self.in_map[k], inp, self.aux_in[k].as_mut()) {
                    (Some([ca, cb]), Some(inp), _) => {
                        let ic = self.in_ch;
                        for i in 0..m {
                            l[i] = inp[(done + i) * ic + ca];
                            r[i] = inp[(done + i) * ic + cb];
                        }
                    }
                    (_, _, Some(rd)) => rd.read(l, r),
                    _ => {
                        l.iter_mut().for_each(|x| *x = 0.0);
                        r.iter_mut().for_each(|x| *x = 0.0);
                    }
                }
            }
            {
                let bi = &self.bi;
                let ins: [[&[f32]; 2]; NIN] = [[&bi[0][..m], &bi[1][..m]], [&bi[2][..m], &bi[3][..m]], [&bi[4][..m], &bi[5][..m]]];
                let (o0, o1) = self.bo.split_at_mut(2);
                let (o0l, o0r) = o0.split_at_mut(1);
                let (o1l, o1r) = o1.split_at_mut(1);
                let mut outs: [[&mut [f32]; 2]; NOUT] = [[&mut o0l[0][..m], &mut o0r[0][..m]], [&mut o1l[0][..m], &mut o1r[0][..m]]];
                match self.r.try_lock() {
                    Ok(mut r) => r.render(&ins, &mut outs, m),
                    // 12.4: a fault (panic) inside one block used to leave the lock "poisoned" and the output silent
                    // until the program was restarted. The renderer is taken back and the next blocks are played.
                    Err(std::sync::TryLockError::Poisoned(p)) => {
                        self.r.clear_poison();
                        self.meters.faults.fetch_add(1, Ordering::Relaxed);
                        p.into_inner().render(&ins, &mut outs, m)
                    }
                    Err(_) => {
                        for o in outs.iter_mut() {
                            o[0].iter_mut().for_each(|x| *x = 0.0);
                            o[1].iter_mut().for_each(|x| *x = 0.0);
                        }
                    }
                }
            }
            let oc = self.out_ch;
            if oc > 0 {
                out[done * oc..(done + m) * oc].iter_mut().for_each(|x| *x = 0.0);
            }
            for k in 0..NOUT {
                let (l, r) = (&self.bo[2 * k][..m], &self.bo[2 * k + 1][..m]);
                if let Some([ca, cb]) = self.out_map[k] {
                    for i in 0..m {
                        out[(done + i) * oc + ca] += l[i];
                        out[(done + i) * oc + cb] += r[i];
                    }
                }
                if let Some(ring) = &self.aux_out[k] {
                    for i in 0..m {
                        self.il[2 * i] = l[i];
                        self.il[2 * i + 1] = r[i];
                    }
                    if ring.push(&self.il[..2 * m]) < 2 * m {
                        self.meters.aux_slips.fetch_add(1, Ordering::Relaxed);
                    }
                }
            }
            done += m;
        }
        clip(out);
        let load = t0.elapsed().as_secs_f64() / (n as f64 / self.sr) * 1000.0;
        let load = load.min(100000.0) as u32;
        if load > self.meters.load.load(Ordering::Relaxed) {
            self.meters.load.store(load, Ordering::Relaxed);
        }
    }
}
/// Hard limit at full scale: a float stream that goes far beyond 1.0 can produce very loud output on some drivers.
fn clip(out: &mut [f32]) {
    for v in out.iter_mut() {
        if *v > 1.0 {
            *v = 1.0;
        } else if *v < -1.0 {
            *v = -1.0;
        }
    }
}

unsafe extern "C" fn main_cb(input: *const c_void, output: *mut c_void, frames: c_ulong, _t: *const c_void, flags: c_ulong, user: *mut c_void) -> c_int {
    let cb = &mut *(user as *mut MainCb);
    let n = frames as usize;
    if flags != 0 {
        cb.meters.xruns.fetch_add(1, Ordering::Relaxed);
    }
    let inp = if input.is_null() || cb.in_ch == 0 { None } else { Some(std::slice::from_raw_parts(input as *const f32, n * cb.in_ch)) };
    let mut empty: [f32; 0] = [];
    let out: &mut [f32] = if output.is_null() || cb.out_ch == 0 { &mut empty } else { std::slice::from_raw_parts_mut(output as *mut f32, n * cb.out_ch) };
    if cb.out_ch == 0 || output.is_null() {
        return 0;
    }
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| cb.process(inp, out, n)));
    0
}

/// Stream on a second device: plays one output bus and / or captures input buses.
struct AuxCb {
    meters: Arc<Meters>,
    out: Option<(Reader, [usize; 2])>,
    out_ch: usize,
    ins: Vec<(Arc<Ring>, [usize; 2])>,
    in_ch: usize,
    l: Vec<f32>,
    r: Vec<f32>,
    il: Vec<f32>,
}
unsafe extern "C" fn aux_cb(input: *const c_void, output: *mut c_void, frames: c_ulong, _t: *const c_void, _flags: c_ulong, user: *mut c_void) -> c_int {
    let cb = &mut *(user as *mut AuxCb);
    let n = frames as usize;
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if !output.is_null() && cb.out_ch > 0 {
            let out = std::slice::from_raw_parts_mut(output as *mut f32, n * cb.out_ch);
            out.iter_mut().for_each(|x| *x = 0.0);
            if let Some((rd, [a, b])) = cb.out.as_mut() {
                let mut done = 0;
                while done < n {
                    let m = (n - done).min(CAP);
                    rd.read(&mut cb.l[..m], &mut cb.r[..m]);
                    for i in 0..m {
                        out[(done + i) * cb.out_ch + *a] = cb.l[i].max(-1.0).min(1.0);
                        out[(done + i) * cb.out_ch + *b] = cb.r[i].max(-1.0).min(1.0);
                    }
                    done += m;
                }
            }
        }
        if !input.is_null() && cb.in_ch > 0 {
            let inp = std::slice::from_raw_parts(input as *const f32, n * cb.in_ch);
            for (ring, [a, b]) in cb.ins.iter() {
                let mut done = 0;
                while done < n {
                    let m = (n - done).min(CAP);
                    for i in 0..m {
                        cb.il[2 * i] = inp[(done + i) * cb.in_ch + *a];
                        cb.il[2 * i + 1] = inp[(done + i) * cb.in_ch + *b];
                    }
                    if ring.push(&cb.il[..2 * m]) < 2 * m {
                        cb.meters.aux_slips.fetch_add(1, Ordering::Relaxed);
                    }
                    done += m;
                }
            }
        }
    }));
    0
}

/* ------------------------------------------------------------------ configuration and the device thread */

#[derive(Clone, Copy, Debug)]
pub struct Sel {
    pub dev: i32,
    pub ch: [i32; 2],
}
#[derive(Clone, Debug)]
pub struct StartCfg {
    pub rate: f64,
    pub block: u32,
    pub outs: [Option<Sel>; NOUT],
    pub ins: [Option<Sel>; NIN],
    pub aux_ms: f64,
}
impl StartCfg {
    pub fn from_json(v: &Value) -> StartCfg {
        let sel = |x: Option<&Value>| -> Option<Sel> {
            let x = x?;
            let dev = x.get("dev")?.as_i64()? as i32;
            let ch = x.get("ch")?.as_array()?;
            let a = ch.first()?.as_i64()? as i32;
            let b = ch.get(1).and_then(|c| c.as_i64()).unwrap_or(a as i64) as i32;
            if a < 0 || b < 0 {
                return None;
            }
            Some(Sel { dev, ch: [a, b] })
        };
        let arr = |name: &str, i: usize| v.get(name).and_then(|a| a.as_array()).and_then(|a| a.get(i));
        StartCfg {
            rate: v.get("rate").and_then(|x| x.as_f64()).unwrap_or(0.0),
            block: v.get("block").and_then(|x| x.as_u64()).unwrap_or(0) as u32,
            outs: [sel(arr("outs", 0)), sel(arr("outs", 1))],
            ins: [sel(arr("ins", 0)), sel(arr("ins", 1)), sel(arr("ins", 2))],
            aux_ms: v.get("auxMs").and_then(|x| x.as_f64()).unwrap_or(30.0),
        }
    }
}

pub struct Opts {
    pub exe_dir: PathBuf,
    pub null_dev: bool,          // offer the NULL test device in the list
    pub dump: Option<PathBuf>,   // test: write what the NULL device "plays" to a WAV file
    pub null_block: usize,
}

enum Req {
    List(bool, Sender<Value>),
    Start(StartCfg, Sender<Result<Value, String>>),
    Stop(Sender<Value>),
    Panel(i32, Sender<String>),
    State(Sender<Value>),
    Quit(Sender<()>),
}
#[derive(Clone)]
pub struct Audio {
    tx: Sender<Req>,
}
impl Audio {
    pub fn spawn(r: Arc<Mutex<Renderer>>, meters: Arc<Meters>, opts: Opts) -> Audio {
        let (tx, rx) = channel();
        std::thread::Builder::new().name("devices".into()).spawn(move || device_thread(rx, r, meters, opts)).expect("thread");
        Audio { tx }
    }
    fn ask<T>(&self, f: impl FnOnce(Sender<T>) -> Req, wait: u64) -> Option<T> {
        let (tx, rx) = channel();
        self.tx.send(f(tx)).ok()?;
        rx.recv_timeout(Duration::from_secs(wait)).ok()
    }
    pub fn list(&self, rescan: bool) -> Value {
        self.ask(|t| Req::List(rescan, t), 60).unwrap_or_else(|| json!({"err": "устройства не отвечают"}))
    }
    pub fn start(&self, cfg: StartCfg) -> Result<Value, String> {
        self.ask(|t| Req::Start(cfg, t), 60).unwrap_or_else(|| Err("драйвер не ответил за 60 секунд".into()))
    }
    pub fn stop(&self) -> Value {
        self.ask(Req::Stop, 30).unwrap_or(Value::Null)
    }
    pub fn panel(&self, dev: i32) -> String {
        self.ask(|t| Req::Panel(dev, t), 600).unwrap_or_default()
    }
    pub fn state(&self) -> Value {
        self.ask(Req::State, 10).unwrap_or(Value::Null)
    }
    pub fn quit(&self) {
        let _ = self.ask(Req::Quit, 10);
    }
}

struct NullRun {
    stop: Arc<AtomicBool>,
    handle: std::thread::JoinHandle<()>,
}
struct Run {
    main: *mut c_void,
    main_cb: *mut MainCb,
    aux: Vec<(*mut c_void, *mut AuxCb)>,
    null: Option<NullRun>,
    info: Value,
}

fn null_thread(mut cb: Box<MainCb>, sr: f64, block: usize, synth: bool, dump: Option<PathBuf>, stop: Arc<AtomicBool>) {
    let mut wav = dump.and_then(|p| if cb.out_ch > 0 { WavWriter::create(&p, cb.out_ch as u16, sr as u32, 16).ok() } else { None });
    let mut inp = vec![0.0f32; block * cb.in_ch.max(1)];
    let mut out = vec![0.0f32; block * cb.out_ch.max(1)];
    let mut ph = [0.0f64; 2];
    let start = Instant::now();
    let mut blocks: u64 = 0;
    let per = block as f64 / sr;
    while !stop.load(Ordering::Relaxed) {
        let due = blocks as f64 * per;
        let now = start.elapsed().as_secs_f64();
        if now < due {
            std::thread::sleep(Duration::from_secs_f64((due - now).min(0.05)));
            continue;
        }
        if now - due > 1.0 {
            blocks = (now / per) as u64; // the machine was suspended or very busy: do not try to catch up
        }
        if synth && cb.in_ch > 0 {
            let ic = cb.in_ch;
            for i in 0..block {
                let a = (ph[0] * std::f64::consts::TAU).sin() as f32 * 0.25;
                let b = (ph[1] * std::f64::consts::TAU).sin() as f32 * 0.25;
                ph[0] = (ph[0] + 440.0 / sr).fract();
                ph[1] = (ph[1] + 660.0 / sr).fract();
                for c in 0..ic {
                    inp[i * ic + c] = if c < 2 { a } else { b };
                }
            }
        }
        let has_in = cb.in_ch > 0;
        cb.process(if has_in { Some(&inp[..]) } else { None }, &mut out[..block * cb.out_ch], block);
        if let Some(w) = wav.as_mut() {
            let _ = w.write(&out[..block * cb.out_ch]);
        }
        blocks += 1;
    }
    if let Some(w) = wav {
        let _ = w.finish();
    }
}

struct Devices {
    pa: Option<Pa>,
    pa_log: Vec<String>,
    r: Arc<Mutex<Renderer>>,
    meters: Arc<Meters>,
    opts: Opts,
    run: Option<Run>,
    sr: f64,
}

fn device_thread(rx: Receiver<Req>, r: Arc<Mutex<Renderer>>, meters: Arc<Meters>, opts: Opts) {
    let mut log = Vec::new();
    let pa = Pa::load(&opts.exe_dir, &mut log);
    let sr = r.lock().map(|g| g.graph.sr as f64).unwrap_or(48000.0);
    let mut d = Devices { pa, pa_log: log, r, meters, opts, run: None, sr };
    d.idle();
    for req in rx.iter() {
        match req {
            Req::List(rescan, tx) => {
                let _ = tx.send(d.list(rescan));
            }
            Req::Start(cfg, tx) => {
                d.halt();
                let res = d.start(&cfg);
                if res.is_err() {
                    d.halt();
                    d.idle();
                }
                let _ = tx.send(res);
            }
            Req::Stop(tx) => {
                d.halt();
                d.idle();
                let _ = tx.send(d.state());
            }
            Req::Panel(dev, tx) => {
                let _ = tx.send(d.panel(dev));
            }
            Req::State(tx) => {
                let _ = tx.send(d.state());
            }
            Req::Quit(tx) => {
                d.halt();
                if let Some(pa) = d.pa.as_ref() {
                    unsafe { (pa.terminate)() };
                }
                let _ = tx.send(());
                return;
            }
        }
    }
}

impl Devices {
    fn state(&self) -> Value {
        match &self.run {
            Some(r) => r.info.clone(),
            None => json!({"running": false}),
        }
    }
    fn list(&mut self, rescan: bool) -> Value {
        let idle = self.run.as_ref().map(|r| r.main.is_null() && r.aux.is_empty()).unwrap_or(true);
        if rescan && idle {
            if let Some(pa) = self.pa.as_ref() {
                unsafe {
                    (pa.terminate)();
                    let e = (pa.init)();
                    if e != 0 {
                        self.pa_log.push(format!("Pa_Initialize: {}", pa.err(e)));
                    }
                }
            }
        }
        let (mut apis, mut devs) = match self.pa.as_ref() {
            Some(pa) => pa.list(true),
            None => (Vec::new(), Vec::new()),
        };
        if self.opts.null_dev {
            apis.push(json!({"name": "NULL (тест)", "type": -100, "defOut": NULL_DEV, "defIn": NULL_DEV, "count": 1}));
            devs.push(json!({"i": NULL_DEV, "name": "NULL — тестовое устройство без звука", "api": "NULL (тест)", "apiType": -100, "ins": 4, "outs": 4, "sr": 48000.0, "lowOut": 0.0, "lowIn": 0.0,
                "asio": {"min": 64, "max": 2048, "pref": 256, "gran": -1}, "outNames": ["Null Out 1", "Null Out 2", "Null Out 3", "Null Out 4"], "inNames": ["Null In 1", "Null In 2", "Null In 3", "Null In 4"]}));
        }
        let ver = self.pa.as_ref().and_then(|p| p.version.map(|f| unsafe { cstr(f()) })).unwrap_or_default();
        json!({"t": "devs", "apis": apis, "devs": devs, "lib": self.pa.as_ref().map(|p| p.file.clone()), "libVersion": ver, "log": self.pa_log, "state": self.state()})
    }
    fn panel(&mut self, dev: i32) -> String {
        match self.pa.as_ref() {
            Some(pa) if pa.api_type(dev) == API_ASIO => match pa.asio_panel {
                Some(f) => {
                    let e = unsafe { f(dev, std::ptr::null_mut()) };
                    if e == 0 {
                        String::new()
                    } else {
                        format!("панель драйвера не открылась: {}", pa.err(e))
                    }
                }
                None => "эта сборка PortAudio без поддержки ASIO".into(),
            },
            // Core Audio has no driver panel: the devices are set up in the system program "Audio MIDI Setup"
            Some(pa) if pa.api_type(dev) == API_CORE => {
                if cfg!(target_os = "macos") {
                    match std::process::Command::new("open").args(["-a", "Audio MIDI Setup"]).spawn() {
                        Ok(_) => String::new(),
                        Err(e) => format!("программа «Настройка Audio-MIDI» не открылась: {}", e),
                    }
                } else {
                    "программа «Настройка Audio-MIDI» есть только в macOS".into()
                }
            }
            Some(_) => "панель управления есть только у ASIO-драйверов".into(),
            None => "библиотека PortAudio не загружена".into(),
        }
    }
    fn halt(&mut self) {
        if let Some(run) = self.run.take() {
            if let Some(n) = run.null {
                n.stop.store(true, Ordering::Relaxed);
                let _ = n.handle.join();
            }
            if let Some(pa) = self.pa.as_ref() {
                unsafe {
                    if !run.main.is_null() {
                        (pa.stop)(run.main);
                        (pa.close)(run.main);
                    }
                    for (s, _) in run.aux.iter() {
                        (pa.stop)(*s);
                        (pa.close)(*s);
                    }
                }
            }
            unsafe {
                if !run.main_cb.is_null() {
                    drop(Box::from_raw(run.main_cb));
                }
                for (_, cb) in run.aux {
                    drop(Box::from_raw(cb));
                }
            }
        }
    }
    fn prepare(&mut self, sr: f64) {
        self.sr = sr;
        {
            let mut r = self.r.lock().unwrap_or_else(|e| e.into_inner());
            r.graph.set_sr(sr as f32);
            r.reset_io();
        }
    }
    /// Nothing is started: a silent timer keeps the engine alive (messages are applied, time runs).
    fn idle(&mut self) {
        let sr = self.sr;
        self.prepare(sr);
        let cb = Box::new(MainCb::new(self.r.clone(), self.meters.clone(), sr));
        let stop = Arc::new(AtomicBool::new(false));
        let s2 = stop.clone();
        let handle = std::thread::Builder::new().name("idle-clock".into()).spawn(move || null_thread(cb, sr, 512, false, None, s2)).expect("thread");
        self.run = Some(Run { main: std::ptr::null_mut(), main_cb: std::ptr::null_mut(), aux: Vec::new(), null: Some(NullRun { stop, handle }), info: json!({"running": false, "sr": sr}) });
    }
    fn start(&mut self, cfg: &StartCfg) -> Result<Value, String> {
        let o1 = cfg.outs[0].ok_or("не выбран стерео-выход 1")?;
        let mut warn: Vec<String> = Vec::new();
        let mut cb = Box::new(MainCb::new(self.r.clone(), self.meters.clone(), 48000.0));
        if o1.dev == NULL_DEV {
            if !self.opts.null_dev {
                return Err("тестовое устройство выключено".into());
            }
            let sr = if cfg.rate > 0.0 { cfg.rate } else { 48000.0 };
            let block = if cfg.block > 0 { cfg.block as usize } else { self.opts.null_block };
            cb.sr = sr;
            cb.out_ch = 4;
            cb.in_ch = 4;
            for (k, o) in cfg.outs.iter().enumerate() {
                if let Some(o) = o {
                    if o.dev == NULL_DEV && o.ch[0] < 4 && o.ch[1] < 4 {
                        cb.out_map[k] = Some([o.ch[0] as usize, o.ch[1] as usize]);
                    } else {
                        warn.push(format!("выход {} пропущен: у тестового устройства 4 канала", k + 1));
                    }
                }
            }
            for (k, i) in cfg.ins.iter().enumerate() {
                if let Some(i) = i {
                    if i.dev == NULL_DEV && i.ch[0] < 4 && i.ch[1] < 4 {
                        cb.in_map[k] = Some([i.ch[0] as usize, i.ch[1] as usize]);
                    }
                }
            }
            self.prepare(sr);
            let stop = Arc::new(AtomicBool::new(false));
            let s2 = stop.clone();
            let dump = self.opts.dump.clone();
            let info = json!({"running": true, "api": "NULL (тест)", "apiType": -100, "device": "NULL", "sr": sr, "block": block, "outLatency": 0.0, "inLatency": 0.0,
                "outs": cb.out_map.iter().map(|m| m.is_some()).collect::<Vec<bool>>(), "ins": cb.in_map.iter().map(|m| m.is_some()).collect::<Vec<bool>>(), "aux": [], "warn": warn});
            let handle = std::thread::Builder::new().name("null-device".into()).spawn(move || null_thread(cb, sr, block, true, dump, s2)).map_err(|e| e.to_string())?;
            self.run = Some(Run { main: std::ptr::null_mut(), main_cb: std::ptr::null_mut(), aux: Vec::new(), null: Some(NullRun { stop, handle }), info: info.clone() });
            return Ok(info);
        }
        let aux_ms = cfg.aux_ms;
        let meters = self.meters.clone();
        let pa = self.pa.as_ref().ok_or_else(|| format!("{}: {}. {}", if cfg!(target_os = "android") { "звук Android недоступен" } else { "библиотека PortAudio не загружена" }, if cfg!(target_os = "android") { "нужен Android 8.0 или новее" } else if cfg!(target_os = "macos") { "в программе должен быть файл Contents/Frameworks/libportaudio.dylib" } else { "положите libportaudio64bit-asio.dll рядом с программой" }, self.pa_log.join("; ")))?;
        let di = pa.dev(o1.dev).ok_or("устройство выхода 1 не найдено — обновите список устройств")?;
        let api = pa.api_type(o1.dev);
        let is_asio = duplex_api(api); // ASIO or Core Audio: the inputs of the main device run inside the main stream
        let dev_name = unsafe { cstr(di.name) };
        let api_name = unsafe { (pa.api_info)(di.host_api).as_ref().map(|a| cstr(a.name)).unwrap_or_default() };
        if di.max_out < 1 {
            return Err(format!("у устройства «{}» нет выходов", dev_name));
        }
        // ---- channel layout of the main stream
        let mut out_ch = 2usize;
        for (k, o) in cfg.outs.iter().enumerate() {
            if let Some(o) = o {
                if o.dev == o1.dev {
                    let top = o.ch[0].max(o.ch[1]) as usize;
                    if top < di.max_out as usize {
                        cb.out_map[k] = Some([o.ch[0] as usize, o.ch[1] as usize]);
                        out_ch = out_ch.max(top + 1);
                    } else {
                        warn.push(format!("выход {} пропущен: у устройства только {} вых. каналов", k + 1, di.max_out));
                    }
                }
            }
        }
        if cb.out_map[0].is_none() {
            return Err(format!("каналы выхода 1 недоступны: у устройства {} вых. каналов", di.max_out));
        }
        let out_ch = out_ch.min(di.max_out as usize).max(1);
        if out_ch == 1 {
            cb.out_map[0] = Some([0, 0]);
        }
        let mut in_ch = 0usize;
        for (k, i) in cfg.ins.iter().enumerate() {
            if let Some(i) = i {
                if i.dev == o1.dev && is_asio {
                    let top = i.ch[0].max(i.ch[1]) as usize;
                    if top < di.max_in as usize {
                        cb.in_map[k] = Some([i.ch[0] as usize, i.ch[1] as usize]);
                        in_ch = in_ch.max(top + 1);
                    } else {
                        warn.push(format!("вход {} пропущен: у устройства только {} вх. каналов", ["CH3", "CH4", "MIC"][k], di.max_in));
                    }
                }
            }
        }
        // ---- open the main stream
        let want_sr = if cfg.rate > 0.0 { cfg.rate } else { di.sr };
        let lat = |low: f64, sr: f64| if cfg.block > 0 { cfg.block as f64 / sr } else { low };
        let user = Box::into_raw(cb);
        let mut stream: *mut c_void = std::ptr::null_mut();
        let mut tries: Vec<(f64, usize)> = vec![(want_sr, in_ch)];
        if in_ch > 0 {
            tries.push((want_sr, 0));
        }
        if (want_sr - di.sr).abs() > 0.5 {
            tries.push((di.sr, in_ch));
            if in_ch > 0 {
                tries.push((di.sr, 0));
            }
        }
        let mut last_err = String::new();
        let mut used = (want_sr, in_ch);
        // Core Audio: first with the right to set the device's rate and buffer ("Pro"), then, if that is refused, without
        let host = pa.host_info(o1.dev);
        let host_ptr = host.as_ref().map(|h| &**h as *const PaMacCoreStreamInfo as *mut c_void).unwrap_or(std::ptr::null_mut());
        let tries: Vec<(f64, usize, *mut c_void)> = if host.is_some() {
            tries.iter().map(|&(s, c)| (s, c, host_ptr)).chain(tries.iter().map(|&(s, c)| (s, c, std::ptr::null_mut()))).collect()
        } else {
            tries.iter().map(|&(s, c)| (s, c, std::ptr::null_mut())).collect()
        };
        for (i, &(sr, ic, hp)) in tries.iter().enumerate() {
            let op = PaStreamParameters { device: o1.dev, channels: out_ch as c_int, format: PA_FLOAT32, latency: lat(di.low_out, sr), host_info: hp };
            let ip = PaStreamParameters { device: o1.dev, channels: ic as c_int, format: PA_FLOAT32, latency: lat(di.low_in, sr), host_info: hp };
            unsafe {
                (*user).in_ch = ic;
                (*user).out_ch = out_ch;
                (*user).sr = sr;
                let e = (pa.open)(&mut stream, if ic > 0 { &ip } else { std::ptr::null() }, &op, sr, cfg.block as c_ulong, PA_CLIP_OFF | PA_DITHER_OFF, Some(main_cb), user as *mut c_void);
                if e == 0 {
                    used = (sr, ic);
                    if host.is_some() && hp.is_null() {
                        warn.push(format!("устройство не дало программе задать свои частоту и буфер ({}) — работает в общем режиме, задержка может быть больше", last_err));
                    }
                    if i > 0 {
                        if ic != in_ch {
                            warn.push(format!("входы не открылись ({}) — работает только вывод", last_err));
                        }
                        if (sr - want_sr).abs() > 0.5 {
                            warn.push(format!("частота {} Гц не поддерживается ({}) — используется {} Гц", want_sr, last_err, sr));
                        }
                    }
                    break;
                }
                last_err = pa.err(e);
                stream = std::ptr::null_mut();
            }
        }
        if stream.is_null() {
            unsafe { drop(Box::from_raw(user)) };
            return Err(format!("драйвер не открыл устройство «{}»: {}", dev_name, last_err));
        }
        if used.1 == 0 {
            unsafe { (*user).in_map = [None; NIN] };
        }
        let si = unsafe { (pa.stream_info)(stream).as_ref() };
        let sr = si.map(|s| s.sr).filter(|s| *s > 1000.0).unwrap_or(used.0);
        unsafe { (*user).sr = sr };
        let (out_lat, in_lat) = si.map(|s| (s.out_latency, if used.1 > 0 { s.in_latency } else { 0.0 })).unwrap_or((0.0, 0.0));
        #[cfg(any(target_os = "android", target_os = "linux"))]
        if api == aaudio::API_AAUDIO {
            let m = aaudio::LAST_MODE.load(Ordering::SeqCst);
            if m >= 0 && m & 2 == 0 {
                warn.push("система не дала быстрый тракт (low latency) для этого устройства — задержка больше обычной".into());
            }
        }
        // ---- other devices
        let mut aux: Vec<(*mut c_void, *mut AuxCb)> = Vec::new();
        let mut aux_info: Vec<Value> = Vec::new();
        let mut open_aux = |dev: i32, out: Option<(usize, [i32; 2])>, ins: Vec<(usize, [i32; 2])>, warn: &mut Vec<String>| {
            let d = match pa.dev(dev) {
                Some(d) => d,
                None => {
                    warn.push("второе устройство не найдено — обновите список".into());
                    return;
                }
            };
            let name = unsafe { cstr(d.name) };
            let ahost = pa.host_info(dev);
            let ahp = ahost.as_ref().map(|h| &**h as *const PaMacCoreStreamInfo as *mut c_void).unwrap_or(std::ptr::null_mut());
            let mk = |ch: c_int, low: f64, s: f64| PaStreamParameters { device: dev, channels: ch, format: PA_FLOAT32, latency: lat(low, s), host_info: ahp };
            let och = out.map(|(_, c)| (c[0].max(c[1]) + 1).max(2).min(d.max_out)).unwrap_or(0);
            let ich = ins.iter().map(|(_, c)| c[0].max(c[1]) + 1).max().unwrap_or(0).min(d.max_in);
            if (out.is_some() && och < 1) || (!ins.is_empty() && ich < 1) {
                warn.push(format!("«{}»: нет нужных каналов", name));
                return;
            }
            // the parameter blocks must outlive the calls: keep them in named variables (a temporary inside the `if` would dangle)
            let (ip0, op0) = (mk(ich, d.low_in, sr), mk(och, d.low_out, sr));
            let same = unsafe { (pa.fmt_ok)(if ich > 0 { &ip0 as *const PaStreamParameters } else { std::ptr::null() }, if och > 0 { &op0 as *const PaStreamParameters } else { std::ptr::null() }, sr) } == 0;
            let asr = if same { sr } else { d.sr };
            let mut acb = Box::new(AuxCb { meters: meters.clone(), out: None, out_ch: och as usize, ins: Vec::new(), in_ch: ich as usize, l: vec![0.0; CAP], r: vec![0.0; CAP], il: vec![0.0; CAP * 2] });
            let mut main_out: Option<(usize, Arc<Ring>)> = None;
            let mut main_in: Vec<(usize, Reader)> = Vec::new();
            if let Some((k, c)) = out {
                let ring = Arc::new(Ring::new(1 << 18));
                let top = (och - 1).max(0);
                acb.out = Some((Reader::new(ring.clone(), sr, asr, aux_ms, k, meters.clone()), [c[0].min(top) as usize, c[1].min(top) as usize]));
                main_out = Some((k, ring));
            }
            for (k, c) in ins.iter() {
                let ring = Arc::new(Ring::new(1 << 18));
                let top = (ich - 1).max(0);
                acb.ins.push((ring.clone(), [c[0].min(top) as usize, c[1].min(top) as usize]));
                main_in.push((*k, Reader::new(ring, asr, sr, aux_ms, NOUT + *k, meters.clone())));
            }
            let auser = Box::into_raw(acb);
            let mut st: *mut c_void = std::ptr::null_mut();
            let (ip1, op1) = (mk(ich, d.low_in, asr), mk(och, d.low_out, asr));
            let (mut ip1, mut op1) = (ip1, op1);
            let mut e = unsafe {
                (pa.open)(&mut st, if ich > 0 { &ip1 as *const PaStreamParameters } else { std::ptr::null() }, if och > 0 { &op1 as *const PaStreamParameters } else { std::ptr::null() }, asr, cfg.block as c_ulong, PA_CLIP_OFF | PA_DITHER_OFF, Some(aux_cb), auser as *mut c_void)
            };
            if e != 0 && !ahp.is_null() {
                // Core Audio refused the "Pro" mode: once more without the right to change the device
                ip1.host_info = std::ptr::null_mut();
                op1.host_info = std::ptr::null_mut();
                st = std::ptr::null_mut();
                e = unsafe {
                    (pa.open)(&mut st, if ich > 0 { &ip1 as *const PaStreamParameters } else { std::ptr::null() }, if och > 0 { &op1 as *const PaStreamParameters } else { std::ptr::null() }, asr, cfg.block as c_ulong, PA_CLIP_OFF | PA_DITHER_OFF, Some(aux_cb), auser as *mut c_void)
                };
            }
            if e != 0 {
                unsafe { drop(Box::from_raw(auser)) };
                warn.push(format!("«{}» не открылось: {}", name, pa.err(e)));
                return;
            }
            unsafe {
                if let Some((k, ring)) = main_out {
                    (*user).aux_out[k] = Some(ring);
                }
                for (k, rd) in main_in {
                    (*user).aux_in[k] = Some(rd);
                }
            }
            let asi = unsafe { (pa.stream_info)(st).as_ref() };
            aux_info.push(json!({"device": name, "sr": asr, "out": out.map(|(k, _)| k), "ins": ins.iter().map(|(k, _)| *k).collect::<Vec<usize>>(),
                "outLatency": asi.map(|s| s.out_latency).unwrap_or(0.0), "inLatency": asi.map(|s| s.in_latency).unwrap_or(0.0), "bufferMs": aux_ms}));
            aux.push((st, auser));
        };
        // second output on another device
        if let Some(o2) = cfg.outs[1] {
            if o2.dev != o1.dev {
                if o2.dev == NULL_DEV {
                    warn.push("выход 2: тестовое устройство нельзя сочетать с настоящим".into());
                } else {
                    open_aux(o2.dev, Some((1, o2.ch)), Vec::new(), &mut warn);
                }
            }
        }
        // inputs that are not part of the main (ASIO) stream, grouped by device
        let mut by_dev: Vec<(i32, Vec<(usize, [i32; 2])>)> = Vec::new();
        for (k, i) in cfg.ins.iter().enumerate() {
            if let Some(i) = i {
                if unsafe { (*user).in_map[k].is_some() } || i.dev == NULL_DEV {
                    continue;
                }
                if i.dev == o1.dev && is_asio {
                    continue; // was requested in the main stream and could not be opened
                }
                match by_dev.iter_mut().find(|(d, _)| *d == i.dev) {
                    Some((_, v)) => v.push((k, i.ch)),
                    None => by_dev.push((i.dev, vec![(k, i.ch)])),
                }
            }
        }
        for (dev, ins) in by_dev {
            open_aux(dev, None, ins, &mut warn);
        }
        drop(open_aux);
        // ---- go
        self.sr = sr;
        {
            let mut r = self.r.lock().unwrap_or_else(|e| e.into_inner());
            r.graph.set_sr(sr as f32);
            r.reset_io();
        }
        let mut err = String::new();
        unsafe {
            for (s, _) in aux.iter() {
                let e = (pa.start)(*s);
                if e != 0 {
                    warn.push(format!("второе устройство не запустилось: {}", pa.err(e)));
                }
            }
            let e = (pa.start)(stream);
            if e != 0 {
                err = pa.err(e);
            }
        }
        let (outs_on, ins_on) = unsafe {
            let u = &*user;
            (
                (0..NOUT).map(|k| u.out_map[k].is_some() || u.aux_out[k].is_some()).collect::<Vec<bool>>(),
                (0..NIN).map(|k| u.in_map[k].is_some() || u.aux_in[k].is_some()).collect::<Vec<bool>>(),
            )
        };
        let info = json!({"running": true, "api": api_name, "apiType": api, "device": dev_name, "sr": sr, "block": cfg.block, "outChannels": out_ch, "inChannels": used.1,
            "outLatency": out_lat, "inLatency": in_lat, "outs": outs_on, "ins": ins_on, "aux": aux_info, "warn": warn});
        self.run = Some(Run { main: stream, main_cb: user, aux, null: None, info: info.clone() });
        if !err.is_empty() {
            return Err(format!("драйвер не запустил поток: {}", err));
        }
        Ok(info)
    }
}

#[cfg(test)]
mod fault_tests {
    use super::*;
    use serde_json::json;

    /// 12.4: a panic while the renderer is locked (a fault inside one block) must not leave the output silent for good.
    #[test]
    fn the_sound_goes_on_after_a_fault_in_the_renderer() {
        let (mut ctl, r) = crate::engine::new_engine(48000.0);
        ctl.batch(json!([["n", 1, "osc"], ["n", 2, "out", 0], ["c", 1, 2, -1, 0], ["p", 1, 0, 0, 1000.0, 0], ["t", 1, "start", 0, 0]]).as_array().unwrap());
        let meters = Arc::new(Meters::new());
        let r = Arc::new(Mutex::new(r));
        let mut cb = MainCb::new(r.clone(), meters.clone(), 48000.0);
        cb.out_ch = 2;
        cb.out_map[0] = Some([0, 1]);
        let peak = |x: &[f32]| x.iter().fold(0.0f32, |a, v| a.max(v.abs()));
        let mut out = vec![0.0f32; 2 * 4800];
        cb.process(None, &mut out, 4800);
        assert!(peak(&out) > 0.5, "the oscillator is heard before the fault: {}", peak(&out));
        // the fault: a panic while the renderer is locked, as a panic inside render() would be
        let r2 = r.clone();
        let _ = std::thread::spawn(move || {
            let _g = r2.lock().unwrap();
            panic!("fault inside a block (made by the test)");
        })
        .join();
        assert!(r.is_poisoned());
        let mut out = vec![0.0f32; 2 * 4800];
        cb.process(None, &mut out, 4800);
        assert!(peak(&out) > 0.5, "the output is silent after the fault: {}", peak(&out));
        assert_eq!(meters.faults.load(Ordering::Relaxed), 1, "the fault is counted once");
        assert!(!r.is_poisoned());
        let mut out = vec![0.0f32; 2 * 4800];
        cb.process(None, &mut out, 4800);
        assert!(peak(&out) > 0.5);
        assert_eq!(meters.faults.load(Ordering::Relaxed), 1);
    }
}
