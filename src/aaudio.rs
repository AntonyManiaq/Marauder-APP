//! Android: the sound devices through AAudio, the low-latency audio interface of the system (Android 8.0 and newer).
//!
//! The rest of audio.rs talks to a table of PortAudio functions. On Android that table is filled with the functions of this
//! file, so the device list, the channel routing, the second device with clock matching and the device page of the panel work
//! as they do on a computer.
//!
//!  * Devices: number 0 is the output the system chooses (speaker, headphones, the USB card that was plugged in last), number 1
//!    the input the system chooses; after them come the devices that the Java side reports (AudioManager.getDevices) with their
//!    real channel counts, so a multichannel USB interface offers OUT 3/4 for the headphones.
//!  * A stream asks for the low-latency path, exclusive access when the device grants it, 32-bit float, and keeps two bursts
//!    in the buffer.
//!  * Android closes a stream when its device goes away (headphones unplugged, USB card removed). The stream is then opened
//!    again on the default device and restarted; the callback of the engine does not notice more than a gap.
//!  * Inputs and outputs are separate streams in AAudio; an input is therefore always a "second device" for audio.rs and is
//!    matched to the output clock there.
//!
//! libaaudio.so is loaded at run time. The automated checks on Linux load a stand-in library instead (tests/fakeaaudio,
//! variable DJM800_AAUDIO).

use super::{PaCb, PaDeviceInfo, PaHostApiInfo, PaStreamInfo, PaStreamParameters};
use libloading::Library;
use std::ffi::CString;
use std::os::raw::{c_char, c_int, c_ulong, c_void};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicPtr, AtomicU32, Ordering};
use std::sync::{Mutex, OnceLock};

pub const API_AAUDIO: c_int = 31;
const ERR_NO_LIB: c_int = -9000;
const ERR_DUPLEX: c_int = -9001;
const ERR_DEVICE: c_int = -9002;
const DISCONNECTED: c_int = -899;

type Builder = *mut c_void;
type Handle = *mut c_void;
type DataCb = unsafe extern "C" fn(Handle, *mut c_void, *mut c_void, i32) -> i32;
type ErrCb = unsafe extern "C" fn(Handle, *mut c_void, i32);

struct Api {
    _lib: Library,
    create: unsafe extern "C" fn(*mut Builder) -> i32,
    set_device: unsafe extern "C" fn(Builder, i32),
    set_rate: unsafe extern "C" fn(Builder, i32),
    set_channels: unsafe extern "C" fn(Builder, i32),
    set_format: unsafe extern "C" fn(Builder, i32),
    set_sharing: unsafe extern "C" fn(Builder, i32),
    set_direction: unsafe extern "C" fn(Builder, i32),
    set_perf: unsafe extern "C" fn(Builder, i32),
    set_cb_frames: unsafe extern "C" fn(Builder, i32),
    set_data_cb: unsafe extern "C" fn(Builder, DataCb, *mut c_void),
    set_err_cb: unsafe extern "C" fn(Builder, ErrCb, *mut c_void),
    set_usage: Option<unsafe extern "C" fn(Builder, i32)>,
    set_content: Option<unsafe extern "C" fn(Builder, i32)>,
    set_preset: Option<unsafe extern "C" fn(Builder, i32)>,
    open: unsafe extern "C" fn(Builder, *mut Handle) -> i32,
    delete: unsafe extern "C" fn(Builder) -> i32,
    start: unsafe extern "C" fn(Handle) -> i32,
    stop: unsafe extern "C" fn(Handle) -> i32,
    close: unsafe extern "C" fn(Handle) -> i32,
    rate: unsafe extern "C" fn(Handle) -> i32,
    burst: unsafe extern "C" fn(Handle) -> i32,
    set_buffer: unsafe extern "C" fn(Handle, i32) -> i32,
    buffer: unsafe extern "C" fn(Handle) -> i32,
    xruns: unsafe extern "C" fn(Handle) -> i32,
    sharing: unsafe extern "C" fn(Handle) -> i32,
    perf: unsafe extern "C" fn(Handle) -> i32,
    text: unsafe extern "C" fn(i32) -> *const c_char,
}

static API: OnceLock<Option<Api>> = OnceLock::new();
/// What the Java side knows about the devices: "N|rate|burst" and one line "D|id|o or i|channels|name" per device.
static DEVICE_TEXT: Mutex<String> = Mutex::new(String::new());

pub fn set_devices(text: &str) {
    *DEVICE_TEXT.lock().unwrap() = text.to_string();
}

fn api() -> Option<&'static Api> {
    API.get_or_init(|| unsafe {
        let name = std::env::var("DJM800_AAUDIO").unwrap_or_else(|_| "libaaudio.so".into());
        let lib = Library::new(&name).ok()?;
        macro_rules! sym {
            ($n:expr) => {
                *lib.get($n).ok()?
            };
        }
        macro_rules! opt {
            ($n:expr) => {
                lib.get($n).ok().map(|s| *s)
            };
        }
        Some(Api {
            create: sym!(b"AAudio_createStreamBuilder\0"),
            set_device: sym!(b"AAudioStreamBuilder_setDeviceId\0"),
            set_rate: sym!(b"AAudioStreamBuilder_setSampleRate\0"),
            set_channels: sym!(b"AAudioStreamBuilder_setChannelCount\0"),
            set_format: sym!(b"AAudioStreamBuilder_setFormat\0"),
            set_sharing: sym!(b"AAudioStreamBuilder_setSharingMode\0"),
            set_direction: sym!(b"AAudioStreamBuilder_setDirection\0"),
            set_perf: sym!(b"AAudioStreamBuilder_setPerformanceMode\0"),
            set_cb_frames: sym!(b"AAudioStreamBuilder_setFramesPerDataCallback\0"),
            set_data_cb: sym!(b"AAudioStreamBuilder_setDataCallback\0"),
            set_err_cb: sym!(b"AAudioStreamBuilder_setErrorCallback\0"),
            set_usage: opt!(b"AAudioStreamBuilder_setUsage\0"),
            set_content: opt!(b"AAudioStreamBuilder_setContentType\0"),
            set_preset: opt!(b"AAudioStreamBuilder_setInputPreset\0"),
            open: sym!(b"AAudioStreamBuilder_openStream\0"),
            delete: sym!(b"AAudioStreamBuilder_delete\0"),
            start: sym!(b"AAudioStream_requestStart\0"),
            stop: sym!(b"AAudioStream_requestStop\0"),
            close: sym!(b"AAudioStream_close\0"),
            rate: sym!(b"AAudioStream_getSampleRate\0"),
            burst: sym!(b"AAudioStream_getFramesPerBurst\0"),
            set_buffer: sym!(b"AAudioStream_setBufferSizeInFrames\0"),
            buffer: sym!(b"AAudioStream_getBufferSizeInFrames\0"),
            xruns: sym!(b"AAudioStream_getXRunCount\0"),
            sharing: sym!(b"AAudioStream_getSharingMode\0"),
            perf: sym!(b"AAudioStream_getPerformanceMode\0"),
            text: sym!(b"AAudio_convertResultToText\0"),
            _lib: lib,
        })
    })
    .as_ref()
}

/* ------------------------------------------------------------------ device table */

struct Table {
    infos: Vec<PaDeviceInfo>,
    ids: Vec<i32>,
    _names: Vec<CString>,
    host: PaHostApiInfo,
    _host_name: CString,
}
unsafe impl Send for Table {}
/// The tables stay in memory for the life of the program: audio.rs keeps pointers into them (a new one is made per rescan).
static TABLE: AtomicPtr<Table> = AtomicPtr::new(std::ptr::null_mut());

fn build_table() -> Table {
    let mut text = DEVICE_TEXT.lock().unwrap().clone();
    if text.is_empty() {
        text = std::env::var("DJM800_AAUDIO_DEVICES").unwrap_or_default().replace(';', "\n"); // automated checks
    }
    let (mut rate, mut burst) = (48000.0f64, 192.0f64);
    let mut devs: Vec<(i32, bool, i32, String)> = vec![(0, false, 2, "Выход Android (выбирает система)".into()), (0, true, 2, "Вход Android (выбирает система)".into())];
    for line in text.lines() {
        let p: Vec<&str> = line.splitn(5, '|').collect();
        match p.first().copied() {
            Some("N") if p.len() >= 3 => {
                rate = p[1].trim().parse().ok().filter(|r| *r >= 8000.0 && *r <= 384000.0).unwrap_or(rate);
                burst = p[2].trim().parse().ok().filter(|b| *b >= 16.0 && *b <= 16384.0).unwrap_or(burst);
            }
            Some("D") if p.len() >= 5 => {
                if let (Ok(id), Ok(ch)) = (p[1].trim().parse::<i32>(), p[3].trim().parse::<i32>()) {
                    let name: String = p[4].trim().chars().filter(|c| *c != '\0').take(80).collect();
                    if id > 0 && !name.is_empty() && devs.len() < 64 {
                        devs.push((id, p[2].trim() == "i", ch.clamp(1, 32).max(if p[2].trim() == "i" { 1 } else { 2 }), name));
                    }
                }
            }
            _ => {}
        }
    }
    let names: Vec<CString> = devs.iter().map(|d| CString::new(d.3.clone()).unwrap_or_default()).collect();
    let low = 2.0 * burst / rate;
    let infos = devs
        .iter()
        .zip(names.iter())
        .map(|(d, n)| PaDeviceInfo { struct_version: 2, name: n.as_ptr(), host_api: 0, max_in: if d.1 { d.2 } else { 0 }, max_out: if d.1 { 0 } else { d.2 }, low_in: low, low_out: low, high_in: 4.0 * low, high_out: 4.0 * low, sr: rate })
        .collect::<Vec<_>>();
    let host_name = CString::new("AAudio").unwrap();
    Table { ids: devs.iter().map(|d| d.0).collect(), host: PaHostApiInfo { struct_version: 1, type_id: API_AAUDIO, name: host_name.as_ptr(), device_count: infos.len() as c_int, def_in: 1, def_out: 0 }, infos, _names: names, _host_name: host_name }
}
fn table() -> Option<&'static Table> {
    unsafe { TABLE.load(Ordering::SeqCst).as_ref() }
}

pub(super) unsafe extern "C" fn pa_init() -> c_int {
    if api().is_none() {
        return ERR_NO_LIB;
    }
    TABLE.store(Box::into_raw(Box::new(build_table())), Ordering::SeqCst); // the old table is left alone on purpose (see TABLE)
    0
}
pub(super) unsafe extern "C" fn pa_terminate() -> c_int {
    0
}
pub(super) unsafe extern "C" fn pa_dev_count() -> c_int {
    table().map(|t| t.infos.len() as c_int).unwrap_or(0)
}
pub(super) unsafe extern "C" fn pa_dev_info(i: c_int) -> *const PaDeviceInfo {
    table().and_then(|t| t.infos.get(i as usize)).map(|d| d as *const PaDeviceInfo).unwrap_or(std::ptr::null())
}
pub(super) unsafe extern "C" fn pa_api_count() -> c_int {
    1
}
pub(super) unsafe extern "C" fn pa_api_info(i: c_int) -> *const PaHostApiInfo {
    match table() {
        Some(t) if i == 0 => &t.host,
        _ => std::ptr::null(),
    }
}
pub(super) unsafe extern "C" fn pa_fmt_ok(i: *const PaStreamParameters, o: *const PaStreamParameters, _sr: f64) -> c_int {
    // AAudio converts the sample rate itself; only a stream with both directions cannot be made
    if !i.is_null() && !o.is_null() {
        ERR_DUPLEX
    } else {
        0
    }
}
pub(super) unsafe extern "C" fn pa_err_text(e: c_int) -> *const c_char {
    match e {
        ERR_NO_LIB => b"AAudio \xD0\xBD\xD0\xB5\xD0\xB4\xD0\xBE\xD1\x81\xD1\x82\xD1\x83\xD0\xBF\xD0\xB5\xD0\xBD (\xD0\xBD\xD1\x83\xD0\xB6\xD0\xB5\xD0\xBD Android 8.0 \xD0\xB8\xD0\xBB\xD0\xB8 \xD0\xBD\xD0\xBE\xD0\xB2\xD0\xB5\xD0\xB5)\0".as_ptr() as *const c_char,
        ERR_DUPLEX => b"AAudio: input and output are separate streams\0".as_ptr() as *const c_char,
        ERR_DEVICE => b"AAudio: no such device\0".as_ptr() as *const c_char,
        _ => match api() {
            Some(a) => (a.text)(e),
            None => b"AAudio\0".as_ptr() as *const c_char,
        },
    }
}
pub(super) unsafe extern "C" fn pa_version() -> *const c_char {
    b"AAudio (Android)\0".as_ptr() as *const c_char
}

/* ------------------------------------------------------------------ streams */

struct Stream {
    input: bool,
    device: AtomicI32,
    channels: i32,
    /// Channels of the system stream. Smaller than `channels` after a fall-back from a multi-channel card to the phone's own output:
    /// the extra channels (headphone cue on 3/4) must be dropped there, never mixed into the main output by the system.
    open_ch: AtomicI32,
    scratch: std::cell::UnsafeCell<Vec<f32>>,
    rate: i32,
    frames: i32,
    cb: PaCb,
    user: *mut c_void,
    handle: AtomicPtr<c_void>,
    started: AtomicBool,
    closing: AtomicBool,
    reopening: AtomicBool,
    last_xruns: AtomicI32,
    lock: Mutex<()>,
    info: std::cell::UnsafeCell<PaStreamInfo>,
}
unsafe impl Send for Stream {}
unsafe impl Sync for Stream {}

/// Streams that were reopened after their device went away (shown in the device state).
pub static REOPENED: AtomicU32 = AtomicU32::new(0);
/// 1 = the last stream that was opened got exclusive access, 0 = shared; 2 = it is on the low-latency path (bit).
pub static LAST_MODE: AtomicI32 = AtomicI32::new(-1);

unsafe extern "C" fn data_cb(h: Handle, user: *mut c_void, data: *mut c_void, n: i32) -> i32 {
    let s = &*(user as *const Stream);
    if n <= 0 || s.closing.load(Ordering::Relaxed) {
        return 0;
    }
    let mut flags: c_ulong = 0;
    if let Some(a) = api() {
        let x = (a.xruns)(h);
        if x > s.last_xruns.swap(x, Ordering::Relaxed) {
            flags = if s.input { 2 } else { 4 }; // paInputOverflow / paOutputUnderflow
        }
    }
    let (ch, oc) = (s.channels as usize, s.open_ch.load(Ordering::Relaxed) as usize);
    if oc == ch {
        if s.input {
            (s.cb)(data as *const c_void, std::ptr::null_mut(), n as c_ulong, std::ptr::null(), flags, s.user);
        } else {
            (s.cb)(std::ptr::null(), data, n as c_ulong, std::ptr::null(), flags, s.user);
        }
        return 0;
    }
    // fewer channels in the system stream than the engine works with: go through the prepared buffer in pieces
    let tmp = &mut *s.scratch.get();
    let dev = std::slice::from_raw_parts_mut(data as *mut f32, n as usize * oc);
    let (mut done, n) = (0usize, n as usize);
    while done < n {
        let m = (n - done).min(tmp.len() / ch);
        if s.input {
            for i in 0..m {
                for c in 0..ch {
                    tmp[i * ch + c] = if c < oc { dev[(done + i) * oc + c] } else { 0.0 };
                }
            }
            (s.cb)(tmp.as_ptr() as *const c_void, std::ptr::null_mut(), m as c_ulong, std::ptr::null(), flags, s.user);
        } else {
            (s.cb)(std::ptr::null(), tmp.as_mut_ptr() as *mut c_void, m as c_ulong, std::ptr::null(), flags, s.user);
            for i in 0..m {
                for c in 0..oc {
                    dev[(done + i) * oc + c] = tmp[i * ch + c];
                }
            }
        }
        done += m;
    }
    0
}

unsafe extern "C" fn err_cb(_h: Handle, user: *mut c_void, error: i32) {
    let s = &*(user as *const Stream);
    if error != DISCONNECTED || s.closing.load(Ordering::SeqCst) || s.reopening.swap(true, Ordering::SeqCst) {
        return;
    }
    // AAudio forbids closing a stream inside its own callback: another thread does it
    let p = user as usize;
    let _ = std::thread::Builder::new().name("aaudio-reopen".into()).spawn(move || {
        let s = unsafe { &*(p as *const Stream) };
        let _g = s.lock.lock().unwrap();
        if !s.closing.load(Ordering::SeqCst) {
            if let Some(a) = api() {
                let old = s.handle.swap(std::ptr::null_mut(), Ordering::SeqCst);
                if !old.is_null() {
                    unsafe {
                        (a.stop)(old);
                        (a.close)(old);
                    }
                }
                // the device that was asked for may be the one that is gone: first the same one, then whatever the system offers
                let mut ok = unsafe { open_handle(a, s) } == 0;
                if !ok && s.device.load(Ordering::SeqCst) != 0 {
                    s.device.store(0, Ordering::SeqCst);
                    s.open_ch.store(s.channels.min(2), Ordering::SeqCst);
                    ok = unsafe { open_handle(a, s) } == 0;
                }
                if ok {
                    REOPENED.fetch_add(1, Ordering::SeqCst);
                    if s.started.load(Ordering::SeqCst) {
                        unsafe { (a.start)(s.handle.load(Ordering::SeqCst)) };
                    }
                }
            }
        }
        s.reopening.store(false, Ordering::SeqCst);
    });
}

unsafe fn open_handle(a: &Api, s: &Stream) -> i32 {
    let mut b: Builder = std::ptr::null_mut();
    let e = (a.create)(&mut b);
    if e != 0 || b.is_null() {
        return if e != 0 { e } else { ERR_NO_LIB };
    }
    let dev = s.device.load(Ordering::SeqCst);
    if dev != 0 {
        (a.set_device)(b, dev);
    }
    (a.set_direction)(b, if s.input { 1 } else { 0 });
    (a.set_rate)(b, s.rate);
    (a.set_channels)(b, s.open_ch.load(Ordering::SeqCst));
    (a.set_format)(b, 2); // 32-bit float
    (a.set_perf)(b, 12); // low latency
    (a.set_sharing)(b, 0); // exclusive; the system gives a shared stream when it cannot
    if s.frames > 0 {
        (a.set_cb_frames)(b, s.frames);
    }
    if s.input {
        if let Some(f) = a.set_preset {
            f(b, 6); // "voice recognition": the input without the system's gain control and noise filter
        }
    } else {
        if let Some(f) = a.set_usage {
            f(b, 1); // media
        }
        if let Some(f) = a.set_content {
            f(b, 2); // music
        }
    }
    (a.set_data_cb)(b, data_cb, s as *const Stream as *mut c_void);
    (a.set_err_cb)(b, err_cb, s as *const Stream as *mut c_void);
    let mut h: Handle = std::ptr::null_mut();
    let e = (a.open)(b, &mut h);
    (a.delete)(b);
    if e != 0 || h.is_null() {
        return if e != 0 { e } else { ERR_DEVICE };
    }
    let burst = (a.burst)(h).max(1);
    // two bursts in the buffer: the smallest size that does not crackle on most phones; a larger block needs room for itself
    let want = (2 * burst).max(if s.frames > 0 { s.frames + burst } else { 0 });
    let got = if s.input { (a.buffer)(h) } else { (a.set_buffer)(h, want) };
    let size = if got > 0 { got } else { (a.buffer)(h).max(want) };
    let sr = (a.rate)(h).max(1) as f64;
    let info = &mut *s.info.get();
    info.struct_version = 1;
    info.sr = sr;
    info.in_latency = if s.input { size as f64 / sr } else { 0.0 };
    info.out_latency = if s.input { 0.0 } else { size as f64 / sr };
    s.last_xruns.store((a.xruns)(h), Ordering::Relaxed);
    if !s.input {
        LAST_MODE.store((if (a.sharing)(h) == 0 { 1 } else { 0 }) | (if (a.perf)(h) == 12 { 2 } else { 0 }), Ordering::SeqCst);
    }
    s.handle.store(h, Ordering::SeqCst);
    0
}

pub(super) unsafe extern "C" fn pa_open(out: *mut *mut c_void, ip: *const PaStreamParameters, op: *const PaStreamParameters, sr: f64, frames: c_ulong, _flags: c_ulong, cb: Option<PaCb>, user: *mut c_void) -> c_int {
    let a = match api() {
        Some(a) => a,
        None => return ERR_NO_LIB,
    };
    let (p, input) = match (ip.as_ref(), op.as_ref()) {
        (Some(_), Some(_)) => return ERR_DUPLEX,
        (Some(p), None) => (p, true),
        (None, Some(p)) => (p, false),
        (None, None) => return ERR_DEVICE,
    };
    let (cb, t) = match (cb, table()) {
        (Some(c), Some(t)) => (c, t),
        _ => return ERR_DEVICE,
    };
    let id = match t.ids.get(p.device as usize) {
        Some(id) => *id,
        None => return ERR_DEVICE,
    };
    let s = Box::new(Stream {
        input,
        device: AtomicI32::new(id),
        channels: p.channels.max(1),
        open_ch: AtomicI32::new(p.channels.max(1)),
        scratch: std::cell::UnsafeCell::new(vec![0.0; 2048 * p.channels.max(1) as usize]),
        rate: sr.round() as i32,
        frames: frames.min(8192) as i32,
        cb,
        user,
        handle: AtomicPtr::new(std::ptr::null_mut()),
        started: AtomicBool::new(false),
        closing: AtomicBool::new(false),
        reopening: AtomicBool::new(false),
        last_xruns: AtomicI32::new(0),
        lock: Mutex::new(()),
        info: std::cell::UnsafeCell::new(PaStreamInfo { struct_version: 1, in_latency: 0.0, out_latency: 0.0, sr }),
    });
    let e = open_handle(a, &s);
    if e != 0 {
        return e;
    }
    *out = Box::into_raw(s) as *mut c_void;
    0
}
pub(super) unsafe extern "C" fn pa_start(st: *mut c_void) -> c_int {
    let (a, s) = match (api(), (st as *const Stream).as_ref()) {
        (Some(a), Some(s)) => (a, s),
        _ => return ERR_DEVICE,
    };
    let _g = s.lock.lock().unwrap();
    s.started.store(true, Ordering::SeqCst);
    let h = s.handle.load(Ordering::SeqCst);
    if h.is_null() {
        return ERR_DEVICE;
    }
    (a.start)(h)
}
pub(super) unsafe extern "C" fn pa_stop(st: *mut c_void) -> c_int {
    let (a, s) = match (api(), (st as *const Stream).as_ref()) {
        (Some(a), Some(s)) => (a, s),
        _ => return ERR_DEVICE,
    };
    let _g = s.lock.lock().unwrap();
    s.started.store(false, Ordering::SeqCst);
    let h = s.handle.load(Ordering::SeqCst);
    if h.is_null() {
        0
    } else {
        (a.stop)(h)
    }
}
pub(super) unsafe extern "C" fn pa_close(st: *mut c_void) -> c_int {
    let (a, s) = match (api(), (st as *const Stream).as_ref()) {
        (Some(a), Some(s)) => (a, s),
        _ => return ERR_DEVICE,
    };
    s.closing.store(true, Ordering::SeqCst);
    {
        let _g = s.lock.lock().unwrap();
        let h = s.handle.swap(std::ptr::null_mut(), Ordering::SeqCst);
        if !h.is_null() {
            (a.close)(h); // returns when no callback is running any more
        }
    }
    // a reopen thread that was just starting has to see "closing" before the memory goes
    for _ in 0..200 {
        if !s.reopening.load(Ordering::SeqCst) {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    drop(Box::from_raw(st as *mut Stream));
    0
}
pub(super) unsafe extern "C" fn pa_stream_info(st: *mut c_void) -> *const PaStreamInfo {
    match (st as *const Stream).as_ref() {
        Some(s) => s.info.get() as *const PaStreamInfo,
        None => std::ptr::null(),
    }
}
