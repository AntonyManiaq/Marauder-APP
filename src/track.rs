//! Track decoding (MP3, WAV, FLAC, OGG Vorbis, AAC / M4A, AIFF, ALAC) and analysis (waveform peaks, BPM, first sound),
//! plus the two built-in demo tracks.

pub struct Track {
    pub id: u32,
    pub name: String,
    pub sr: f64,
    pub ch: [Vec<f32>; 2],
    pub frames: usize,
    pub src_channels: usize,
    /// 12.5: tags of the file (lower-case names: title, artist, album, genre, year, bpm, key)
    pub tags: Vec<(String, String)>,
}
impl Track {
    pub fn duration(&self) -> f64 {
        self.frames as f64 / self.sr
    }
}
use serde_json::{json, Value};
use symphonia::core::audio::SampleBuffer;
use symphonia::core::codecs::{DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SErr;
use symphonia::core::formats::FormatOptions;
use symphonia::core::io::MediaSourceStream;
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

pub fn decode(bytes: Vec<u8>, file_name: &str, id: u32) -> Result<Track, String> {
    let ext = file_name.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
    let stem = match file_name.rfind('.') {
        Some(i) if i > 0 => &file_name[..i],
        _ => file_name,
    };
    let mss = MediaSourceStream::new(Box::new(std::io::Cursor::new(bytes)), Default::default());
    let mut hint = Hint::new();
    if !ext.is_empty() && ext.len() <= 5 {
        hint.with_extension(&ext);
    }
    let probed = symphonia::default::get_probe()
        .format(&hint, mss, &FormatOptions::default(), &MetadataOptions::default())
        .map_err(|e| format!("формат не распознан ({})", e))?;
    let mut probed = probed;
    let mut tags: Vec<(String, String)> = Vec::new();
    {
        use symphonia::core::meta::StandardTagKey as K;
        let mut take = |list: &[symphonia::core::meta::Tag]| {
            for t in list {
                let raw = t.key.to_ascii_lowercase();
                let name = match t.std_key {
                    Some(K::TrackTitle) => "title",
                    Some(K::Artist) => "artist",
                    Some(K::Album) => "album",
                    Some(K::Genre) => "genre",
                    Some(K::Date) | Some(K::ReleaseDate) | Some(K::OriginalDate) => "year",
                    Some(K::Bpm) => "bpm",
                    _ if raw == "tkey" || raw == "tke" || raw == "key" || raw.ends_with("initialkey") || raw.ends_with("initial key") => "key",
                    _ if raw == "tbpm" || raw == "bpm" || raw == "tempo" => "bpm",
                    _ => continue,
                };
                let v = t.value.to_string();
                let v = v.trim().trim_matches('\0').trim();
                if !v.is_empty() && v.len() <= 300 && !tags.iter().any(|(k, _)| k == name) {
                    tags.push((name.to_string(), v.to_string()));
                }
            }
        };
        // tags in front of the sound (ID3v2) and tags of the container (Vorbis comments, MP4 atoms, RIFF INFO)
        if let Some(m) = probed.metadata.get() {
            if let Some(rev) = m.current() {
                take(rev.tags());
            }
        }
        if let Some(rev) = probed.format.metadata().current() {
            take(rev.tags());
        }
    }
    let mut format = probed.format;
    let (track_id, params) = {
        let t = format.tracks().iter().find(|t| t.codec_params.codec != CODEC_TYPE_NULL).ok_or("в файле нет звуковой дорожки")?;
        (t.id, t.codec_params.clone())
    };
    let mut decoder = symphonia::default::get_codecs().make(&params, &DecoderOptions::default()).map_err(|e| format!("кодек не поддерживается ({})", e))?;
    let mut sr = params.sample_rate.unwrap_or(0) as f64;
    let mut src_ch = 0usize;
    let mut l: Vec<f32> = Vec::new();
    let mut r: Vec<f32> = Vec::new();
    if let (Some(n), Some(rate)) = (params.n_frames, params.sample_rate) {
        if rate > 0 && n < 4 * 3600 * rate as u64 {
            l.reserve(n as usize + 4096);
            r.reserve(n as usize + 4096);
        }
    }
    let mut sbuf: Option<SampleBuffer<f32>> = None;
    let mut sb_cap = 0usize;
    let mut errors = 0u32;
    loop {
        let packet = match format.next_packet() {
            Ok(p) => p,
            Err(_) => break, // end of stream (or an unreadable tail): keep what was decoded
        };
        if packet.track_id() != track_id {
            continue;
        }
        match decoder.decode(&packet) {
            Ok(buf) => {
                let spec = *buf.spec();
                let nch = spec.channels.count();
                if nch == 0 {
                    continue;
                }
                if sr == 0.0 {
                    sr = spec.rate as f64;
                }
                src_ch = nch;
                if sbuf.is_none() || buf.capacity() > sb_cap {
                    sb_cap = buf.capacity();
                    sbuf = Some(SampleBuffer::<f32>::new(sb_cap as u64, spec));
                }
                let sb = sbuf.as_mut().unwrap();
                sb.copy_interleaved_ref(buf);
                let s = sb.samples();
                let frames = s.len() / nch;
                if nch == 1 {
                    l.extend_from_slice(&s[..frames]);
                    r.extend_from_slice(&s[..frames]);
                } else {
                    for f in 0..frames {
                        l.push(s[f * nch]);
                        r.push(s[f * nch + 1]);
                    }
                }
            }
            Err(SErr::DecodeError(_)) | Err(SErr::IoError(_)) => {
                errors += 1;
                if errors > 2000 {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    if l.is_empty() || sr <= 0.0 {
        return Err("не удалось декодировать звук".into());
    }
    for v in l.iter_mut().chain(r.iter_mut()) {
        if !v.is_finite() {
            *v = 0.0;
        }
    }
    let frames = l.len();
    Ok(Track { id, name: stem.to_string(), sr, ch: [l, r], frames, src_channels: src_ch.max(1), tags })
}

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> f32 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        ((self.0 >> 40) as f32) / (1u64 << 24) as f32
    }
}

/// The built-in demo groove (same synthesis as in the browser version).
pub fn demo(bpm: f64, root: f64, id: u32, name: &str, beats: usize) -> Track {
    let sr = 44100.0f64;
    let beat = 60.0 / bpm;
    let n = (sr * beat * beats as f64).floor() as usize;
    let notes = [0.0, 0.0, 3.0, 0.0, 5.0, 0.0, 3.0, 7.0];
    let p = 2.0 * std::f64::consts::PI;
    let mut rng = Rng(0x9E37_79B9_7F4A_7C15 ^ (bpm as u64) << 20);
    let mut l = vec![0.0f32; n];
    let mut r = vec![0.0f32; n];
    for i in 0..n {
        let t = i as f64 / sr;
        let bp = t / beat;
        let bi = bp.floor();
        let ib = t - bi * beat;
        let fr = bp - bi;
        let mut s = 0.0f64;
        let mut h = 0.0f64;
        let rnd = |g: &mut Rng| g.next() as f64 * 2.0 - 1.0;
        if ib < 0.3 {
            s += (p * (46.0 * ib + 3.6 * (1.0 - (-ib * 30.0).exp()))).sin() * (-ib * 8.0).exp() * 0.85;
        }
        if fr >= 0.5 && fr < 0.62 {
            h += rnd(&mut rng) * 0.2 * (-(fr - 0.5) * beat * 55.0).exp();
        }
        let q = (bp * 4.0) % 1.0;
        if q < 0.2 && bi >= 8.0 {
            h += rnd(&mut rng) * 0.06 * (-q * beat * 30.0).exp();
        }
        if (bi as i64) % 2 == 1 && ib < 0.14 {
            s += rnd(&mut rng) * 0.3 * (-ib * 32.0).exp();
        }
        let e8 = (bp * 2.0).floor() as i64;
        if e8 % 2 == 1 {
            let f = root * 2f64.powf(notes[((e8 >> 1) % 8) as usize] / 12.0);
            let te = (bp * 2.0 - e8 as f64) * beat / 2.0;
            s += ((p * f * t).sin() + 0.35 * (p * 2.0 * f * t).sin()) * 0.3 * (-te * 5.0).exp();
        }
        if bi >= 16.0 {
            let a = 0.035 * (0.6 + 0.4 * (p * t / (beat * 4.0)).sin());
            s += ((p * root * 4.0 * t).sin() + (p * root * 4.0 * 1.1892 * t).sin() + (p * root * 4.0 * 1.4983 * t).sin()) * a;
        }
        l[i] = ((s + h * 0.7) * 0.8) as f32;
        r[i] = ((s + h * 1.3) * 0.8) as f32;
    }
    Track { id, name: name.to_string(), sr, ch: [l, r], frames: n, src_channels: 2, tags: Vec::new() }
}

pub fn first_sound(t: &Track) -> f64 {
    let c = &t.ch[0];
    let n = c.len().min((t.sr * 30.0) as usize);
    for (i, &v) in c[..n].iter().enumerate() {
        if v > 0.02 || v < -0.02 {
            return (i as f64 / t.sr - 0.004).max(0.0);
        }
    }
    0.0
}

pub fn peaks(t: &Track, n: usize) -> Vec<f32> {
    let c = &t.ch[0];
    let step = c.len() as f64 / n as f64;
    let hop = ((step / 200.0).floor() as usize).max(1);
    let mut p = vec![0.0f32; n];
    for (x, out) in p.iter_mut().enumerate() {
        let s = (x as f64 * step).floor() as usize;
        let e = (((x + 1) as f64 * step).floor() as usize).min(c.len());
        let mut m = 0.0f32;
        let mut i = s;
        while i < e {
            let v = c[i].abs();
            if v > m {
                m = v;
            }
            i += hop;
        }
        *out = m;
    }
    p
}

/// Tempo estimate: autocorrelation of the onset envelope (the same algorithm as in the browser version).
pub fn detect_bpm(t: &Track) -> f64 {
    let sr = t.sr;
    let ch = &t.ch[0];
    let hop = 128usize;
    let fps = sr / hop as f64;
    let len = ch.len().min((sr * 30.0).floor() as usize);
    let start = ((ch.len() as f64 * 0.2).floor() as usize).min(ch.len() - len);
    let n = len / hop;
    if n < 600 {
        return 0.0;
    }
    let mut env = vec![0.0f32; n];
    let mut prev = 0.0f32;
    for i in 0..n {
        let o = start + i * hop;
        let mut s = 0.0f32;
        for j in 0..hop {
            let x = ch[o + j];
            s += x * x;
        }
        let e = (s / hop as f32).sqrt();
        env[i] = if e > prev { e - prev } else { 0.0 };
        prev = e;
    }
    let max_lag = (n - 2).min((fps * 60.0 / 70.0 * 4.0).ceil() as usize + 2);
    let mut acf = vec![0.0f64; max_lag + 2];
    for lag in 1..=max_lag {
        let m = n - lag;
        let mut s = 0.0f64;
        for i in 0..m {
            s += (env[i] * env[i + lag]) as f64;
        }
        acf[lag] = s / m as f64;
    }
    let at = |x: f64| -> f64 {
        if x >= max_lag as f64 {
            return 0.0;
        }
        let i = x.floor() as usize;
        let f = x - i as f64;
        acf[i] * (1.0 - f) + acf[i + 1] * f
    };
    let mut best = 0.0;
    let mut bs = -1.0;
    for k in 700..=1800 {
        let bpm = k as f64 / 10.0;
        let lag = fps * 60.0 / bpm;
        let w = 0.75 + 0.25 * (-0.5 * ((bpm - 126.0) / 35.0).powi(2)).exp();
        let s = (at(lag) + at(2.0 * lag) + at(4.0 * lag)) * w;
        if s > bs {
            bs = s;
            best = bpm;
        }
    }
    if bs > 0.0 {
        (best * 10.0).round() / 10.0
    } else {
        0.0
    }
}

/// What the control surface needs to know about a track.
pub fn meta(t: &Track, bpm: Option<f64>) -> Value {
    let pk: Vec<Value> = peaks(t, 560).iter().map(|&v| json!((v as f64 * 1000.0).round() / 1000.0)).collect();
    // 12.5: key, loudness, tags
    let key = super::analysis::detect_key(t);
    let (lufs, peak_db) = super::analysis::loudness(t);
    let r1 = |v: f64| (v * 10.0).round() / 10.0;
    let mut tags = serde_json::Map::new();
    for (k, v) in &t.tags {
        match k.as_str() {
            "bpm" => {
                if let Some(b) = v.replace(',', ".").parse::<f64>().ok().filter(|b| *b >= 30.0 && *b <= 300.0) {
                    tags.insert("bpm".into(), json!(r1(b)));
                }
            }
            "key" => {
                tags.insert("keyRaw".into(), json!(v));
                if let Some(k) = super::analysis::parse_key(v) {
                    tags.insert("key".into(), json!(super::analysis::key_name(k)));
                    tags.insert("camelot".into(), json!(super::analysis::camelot(k)));
                }
            }
            "year" => {
                tags.insert("year".into(), json!(v.chars().take(4).collect::<String>()));
            }
            _ => {
                tags.insert(k.clone(), json!(v));
            }
        }
    }
    json!({
        "id": t.id, "name": t.name, "duration": t.duration(), "sampleRate": t.sr, "channels": t.src_channels,
        "bpm": bpm.unwrap_or_else(|| detect_bpm(t)), "cue": first_sound(t), "peaks": pk,
        "key": key.map(|k| super::analysis::key_name(k.0)).unwrap_or_default(),
        "camelot": key.map(|k| super::analysis::camelot(k.0)).unwrap_or_default(),
        "keyConf": key.map(|k| (k.1 * 100.0).round() / 100.0).unwrap_or(0.0),
        "lufs": lufs.map(r1), "peakDb": peak_db.map(r1), "tags": tags, "an": 2
    })
}
