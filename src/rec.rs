//! WAV files: the recorder (fed by the audio thread through a ring buffer) and a simple writer.
use super::graph::RecShared;
use std::fs::File;
use std::io::{BufWriter, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};

pub struct WavWriter {
    f: BufWriter<File>,
    bits: u16,
    bytes: u64,
    tmp: Vec<u8>,
}
impl WavWriter {
    pub fn create(path: &Path, channels: u16, sr: u32, bits: u16) -> std::io::Result<WavWriter> {
        let mut f = BufWriter::with_capacity(1 << 16, File::create(path)?);
        let ba = channels * bits / 8;
        f.write_all(b"RIFF\0\0\0\0WAVEfmt ")?;
        f.write_all(&16u32.to_le_bytes())?;
        f.write_all(&1u16.to_le_bytes())?;
        f.write_all(&channels.to_le_bytes())?;
        f.write_all(&sr.to_le_bytes())?;
        f.write_all(&(sr * ba as u32).to_le_bytes())?;
        f.write_all(&ba.to_le_bytes())?;
        f.write_all(&bits.to_le_bytes())?;
        f.write_all(b"data\0\0\0\0")?;
        Ok(WavWriter { f, bits, bytes: 0, tmp: Vec::with_capacity(1 << 16) })
    }
    pub fn write(&mut self, s: &[f32]) -> std::io::Result<()> {
        self.tmp.clear();
        if self.bits == 24 {
            for &v in s {
                let x = (v.max(-1.0).min(1.0) as f64 * 8388607.0).round() as i32;
                self.tmp.extend_from_slice(&x.to_le_bytes()[..3]);
            }
        } else {
            for &v in s {
                let x = (v.max(-1.0).min(1.0) * 32767.0).round() as i16;
                self.tmp.extend_from_slice(&x.to_le_bytes());
            }
        }
        self.bytes += self.tmp.len() as u64;
        self.f.write_all(&self.tmp)
    }
    pub fn bytes(&self) -> u64 {
        self.bytes
    }
    pub fn finish(mut self) -> std::io::Result<()> {
        self.f.flush()?;
        let f = self.f.get_mut();
        let data = self.bytes.min(0xFFFF_FFFF - 36) as u32;
        f.seek(SeekFrom::Start(4))?;
        f.write_all(&(data + 36).to_le_bytes())?;
        f.seek(SeekFrom::Start(40))?;
        f.write_all(&data.to_le_bytes())?;
        f.flush()
    }
}

struct Active {
    w: WavWriter,
    path: PathBuf,
    sr: u32,
    bits: u16,
    err: Option<String>,
}
pub struct Recorder {
    sh: Arc<RecShared>,
    act: Arc<Mutex<Option<Active>>>,
    pub dir: PathBuf,
}
pub struct RecDone {
    pub name: String,
    pub bytes: u64,
    pub seconds: f64,
    pub err: Option<String>,
}
impl Recorder {
    pub fn new(sh: Arc<RecShared>, dir: PathBuf) -> Recorder {
        let act: Arc<Mutex<Option<Active>>> = Arc::new(Mutex::new(None));
        let (s2, a2) = (sh.clone(), act.clone());
        std::thread::Builder::new()
            .name("recorder".into())
            .spawn(move || {
                let mut buf = vec![0.0f32; 1 << 15];
                loop {
                    std::thread::sleep(std::time::Duration::from_millis(40));
                    Recorder::drain(&s2, &a2, &mut buf);
                }
            })
            .expect("thread");
        Recorder { sh, act, dir }
    }
    fn drain(sh: &RecShared, act: &Mutex<Option<Active>>, buf: &mut [f32]) {
        let mut g = match act.lock() {
            Ok(g) => g,
            Err(_) => return,
        };
        loop {
            let n = sh.ring.pop(buf);
            if n == 0 {
                break;
            }
            if let Some(a) = g.as_mut() {
                if a.err.is_none() {
                    if let Err(e) = a.w.write(&buf[..n]) {
                        a.err = Some(e.to_string());
                    }
                }
            }
        }
    }
    pub fn active(&self) -> bool {
        self.act.lock().map(|g| g.is_some()).unwrap_or(false)
    }
    pub fn start(&self, sr: u32, bits: u16, stamp: &str) -> Result<String, String> {
        if self.active() {
            return Err("запись уже идёт".into());
        }
        std::fs::create_dir_all(&self.dir).map_err(|e| format!("не удалось создать папку {}: {}", self.dir.display(), e))?;
        let mut path = self.dir.join(format!("DJM800-set-{}.wav", stamp));
        let mut k = 2;
        while path.exists() {
            path = self.dir.join(format!("DJM800-set-{}-{}.wav", stamp, k));
            k += 1;
        }
        let bits = if bits == 24 { 24 } else { 16 };
        let w = WavWriter::create(&path, 2, sr, bits).map_err(|e| format!("не удалось создать файл {}: {}", path.display(), e))?;
        let name = path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
        *self.act.lock().map_err(|_| "recorder lock")? = Some(Active { w, path, sr, bits, err: None });
        self.sh.lost.store(0, Ordering::Relaxed);
        self.sh.on.store(true, Ordering::Relaxed);
        Ok(name)
    }
    pub fn stop(&self) -> Option<RecDone> {
        self.sh.on.store(false, Ordering::Relaxed);
        std::thread::sleep(std::time::Duration::from_millis(30)); // let the audio thread finish its quantum
        let mut buf = vec![0.0f32; 1 << 15];
        Recorder::drain(&self.sh, &self.act, &mut buf);
        let a = self.act.lock().ok()?.take()?;
        let bytes = a.w.bytes();
        let seconds = bytes as f64 / (a.sr as f64 * 2.0 * (a.bits / 8) as f64);
        let mut err = a.err;
        if let Err(e) = a.w.finish() {
            err.get_or_insert(e.to_string());
        }
        let lost = self.sh.lost.load(Ordering::Relaxed);
        if lost > 0 {
            err.get_or_insert(format!("диск не успевал: потеряно {} блоков", lost));
        }
        Some(RecDone { name: a.path.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default(), bytes, seconds, err })
    }
}
