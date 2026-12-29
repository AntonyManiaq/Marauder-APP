//! 12.5: what the library shows about a track besides tempo - musical key, loudness, and the tags of the file.
use super::track::Track;

pub const PC: [&str; 12] = ["C", "Db", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B"];

/// key index: 0..11 = C..B major, 12..23 = C..B minor
pub fn key_name(k: usize) -> String {
    if k < 12 {
        PC[k].to_string()
    } else {
        format!("{}m", PC[k - 12])
    }
}

/// Camelot wheel code ("8A" = A minor, "8B" = C major): neighbours on the wheel mix harmonically
pub fn camelot(k: usize) -> String {
    let (pc, letter) = if k < 12 { (k, 'B') } else { ((k - 12 + 3) % 12, 'A') };
    format!("{}{}", (pc * 7 % 12 + 7) % 12 + 1, letter)
}

/// A key written in a tag: "Am", "A minor", "F#m", "Gb", "Bbmin", "8A", "08B", "A♭m" ...
pub fn parse_key(text: &str) -> Option<usize> {
    let s: String = text.trim().replace('♯', "#").replace('♭', "b");
    if s.is_empty() {
        return None;
    }
    let low = s.to_ascii_lowercase();
    // Camelot / Open Key ("8A", "08B"; open key "1m" = Am, "1d" = C)
    let digits: String = low.chars().take_while(|c| c.is_ascii_digit()).collect();
    if !digits.is_empty() {
        let n: usize = digits.parse().ok()?;
        let rest = low[digits.len()..].trim();
        if n < 1 || n > 12 {
            return None;
        }
        let (num, minor) = match rest {
            "a" => (n, true),
            "b" => (n, false),
            "m" => ((n + 6) % 12 + 1, true),  // open key 1m = 8A
            "d" => ((n + 6) % 12 + 1, false), // open key 1d = 8B
            _ => return None,
        };
        for k in 0..24 {
            if camelot(k) == format!("{}{}", num, if minor { 'A' } else { 'B' }) {
                return Some(k);
            }
        }
        return None;
    }
    let mut it = s.chars();
    let mut pc: i32 = match it.next()?.to_ascii_uppercase() {
        'C' => 0,
        'D' => 2,
        'E' => 4,
        'F' => 5,
        'G' => 7,
        'A' => 9,
        'B' | 'H' => 11,
        _ => return None,
    };
    let mut rest: String = it.collect();
    // "#" raises; "b" lowers - but "Bm" / "Bmin" is B minor and a lone "B" is B, so the first letter is never the flat sign
    if rest.starts_with('#') {
        pc += 1;
        rest.remove(0);
    } else if rest.starts_with('b') {
        pc -= 1;
        rest.remove(0);
    }
    let r = rest.trim().to_ascii_lowercase();
    let minor = match r.as_str() {
        "" | "maj" | "major" | "dur" | "-dur" => false,
        "m" | "min" | "minor" | "moll" | "-moll" => true,
        _ => return None,
    };
    Some(((pc + 12) % 12) as usize + if minor { 12 } else { 0 })
}

/// Musical key by the pitch-class profile of the whole track (profiles of Sha'ath's KeyFinder).
/// Returns (key index, confidence 0..1: how far the best key is ahead of the next one that is not its relative).
pub fn detect_key(t: &Track) -> Option<(usize, f64)> {
    if t.frames < (t.sr as usize) * 2 {
        return None;
    }
    // mono, reduced to about 11 kHz (two box filters in a row, then every dec-th sample)
    let dec = ((t.sr / 11025.0).round() as usize).max(1);
    let fs = t.sr / dec as f64;
    let n_out = t.frames / dec;
    let mut x = Vec::with_capacity(n_out);
    let (l, r) = (&t.ch[0], &t.ch[1]);
    let mut prev = 0.0f32;
    for i in 0..n_out {
        let mut s = 0.0f32;
        for j in 0..dec {
            s += l[i * dec + j] + r[i * dec + j];
        }
        let v = s / (2 * dec) as f32;
        x.push(0.5 * (v + prev));
        prev = v;
    }
    const N: usize = 4096;
    const BINS: usize = 48; // C3 ... B6
    if x.len() < N * 2 {
        return None;
    }
    let win: Vec<f32> = (0..N).map(|i| 0.5 - 0.5 * (2.0 * std::f32::consts::PI * i as f32 / N as f32).cos()).collect();
    let coef: Vec<f32> = (0..BINS).map(|b| 2.0 * (2.0 * std::f64::consts::PI * 130.8128 * 2f64.powf(b as f64 / 12.0) / fs).cos() as f32).collect();
    let frames = x.len() / N;
    // at most 400 frames, spread evenly: long tracks do not take longer
    let step = (frames as f64 / 400.0).max(1.0);
    let mut chroma = [0.0f64; 12];
    let mut buf = vec![0.0f32; N];
    let mut used = 0;
    let mut fi = 0.0f64;
    while (fi as usize) < frames {
        let o = fi as usize * N;
        fi += step;
        let mut e = 0.0f32;
        for i in 0..N {
            buf[i] = x[o + i] * win[i];
            e += buf[i] * buf[i];
        }
        if e / (N as f32) < 1e-7 {
            continue; // silence
        }
        let mut frame = [0.0f64; 12];
        for b in 0..BINS {
            let c = coef[b];
            let (mut s1, mut s2) = (0.0f32, 0.0f32);
            for &v in buf.iter() {
                let s0 = v + c * s1 - s2;
                s2 = s1;
                s1 = s0;
            }
            let p = (s1 * s1 + s2 * s2 - c * s1 * s2).max(0.0) as f64;
            frame[b % 12] += p.sqrt();
        }
        let sum: f64 = frame.iter().sum();
        if sum > 0.0 {
            for i in 0..12 {
                chroma[i] += frame[i] / sum;
            }
            used += 1;
        }
    }
    if used < 4 {
        return None;
    }
    const MAJ: [f64; 12] = [6.6, 2.0, 3.5, 2.3, 4.6, 4.0, 2.5, 5.2, 2.4, 3.8, 2.3, 3.4];
    const MIN: [f64; 12] = [6.5, 2.8, 3.5, 5.4, 2.7, 3.5, 2.5, 5.1, 4.0, 2.7, 4.3, 3.2];
    let corr = |prof: &[f64; 12], root: usize| -> f64 {
        let (mut sa, mut sb) = (0.0, 0.0);
        for i in 0..12 {
            sa += chroma[(i + root) % 12];
            sb += prof[i];
        }
        let (ma, mb) = (sa / 12.0, sb / 12.0);
        let (mut num, mut da, mut db) = (0.0, 0.0, 0.0);
        for i in 0..12 {
            let a = chroma[(i + root) % 12] - ma;
            let b = prof[i] - mb;
            num += a * b;
            da += a * a;
            db += b * b;
        }
        if da <= 0.0 {
            0.0
        } else {
            num / (da * db).sqrt()
        }
    };
    let mut score = [0.0f64; 24];
    for root in 0..12 {
        score[root] = corr(&MAJ, root);
        score[12 + root] = corr(&MIN, root);
    }
    let best = (0..24).max_by(|&a, &b| score[a].partial_cmp(&score[b]).unwrap_or(std::cmp::Ordering::Equal))?;
    if score[best] <= 0.0 {
        return None;
    }
    let relative = if best < 12 { 12 + (best + 9) % 12 } else { (best - 12 + 3) % 12 };
    let next = (0..24).filter(|&k| k != best && k != relative).map(|k| score[k]).fold(f64::MIN, f64::max);
    Some((best, (score[best] - next).clamp(0.0, 1.0)))
}

struct Bq {
    b: [f64; 3],
    a: [f64; 2],
    z: [f64; 2],
}
impl Bq {
    fn run(&mut self, x: f64) -> f64 {
        let y = self.b[0] * x + self.z[0];
        self.z[0] = self.b[1] * x - self.a[0] * y + self.z[1];
        self.z[1] = self.b[2] * x - self.a[1] * y;
        y
    }
}
/// the two filters of the K weighting (ITU-R BS.1770) for any sample rate
fn k_weight(fs: f64) -> (Bq, Bq) {
    let pi = std::f64::consts::PI;
    let (f0, g, q) = (1681.974450955533, 3.999843853973347, 0.7071752369554196);
    let k = (pi * f0 / fs).tan();
    let vh = 10f64.powf(g / 20.0);
    let vb = vh.powf(0.4996667741545416);
    let a0 = 1.0 + k / q + k * k;
    let shelf = Bq { b: [(vh + vb * k / q + k * k) / a0, 2.0 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0], a: [2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0], z: [0.0; 2] };
    let (f0, q) = (38.13547087602444, 0.5003270373238773);
    let k = (pi * f0 / fs).tan();
    let a0 = 1.0 + k / q + k * k;
    let hp = Bq { b: [1.0, -2.0, 1.0], a: [2.0 * (k * k - 1.0) / a0, (1.0 - k / q + k * k) / a0], z: [0.0; 2] };
    (shelf, hp)
}

/// Integrated loudness in LUFS (ITU-R BS.1770-4: K weighting, 400 ms blocks every 100 ms, gates at -70 LUFS and -10 LU)
/// and the highest sample in dBFS. None for a silent or too short track.
pub fn loudness(t: &Track) -> (Option<f64>, Option<f64>) {
    let mut peak = 0.0f32;
    for c in 0..2 {
        for &v in &t.ch[c] {
            let a = v.abs();
            if a > peak {
                peak = a;
            }
        }
    }
    let peak_db = if peak > 0.0 { Some(20.0 * (peak as f64).log10()) } else { None };
    let step = (t.sr * 0.1).round() as usize;
    if step == 0 || t.frames < step * 4 {
        return (None, peak_db);
    }
    let n_steps = t.frames / step;
    let mut energy = vec![0.0f64; n_steps]; // per 100 ms, both channels
    for c in 0..2 {
        let (mut f1, mut f2) = k_weight(t.sr);
        let ch = &t.ch[c];
        for s in 0..n_steps {
            let mut e = 0.0f64;
            for &v in &ch[s * step..(s + 1) * step] {
                let y = f2.run(f1.run(v as f64));
                e += y * y;
            }
            energy[s] += e / step as f64;
        }
    }
    let blocks: Vec<f64> = (0..n_steps.saturating_sub(3)).map(|i| (energy[i] + energy[i + 1] + energy[i + 2] + energy[i + 3]) / 4.0).collect();
    let lk = |z: f64| -0.691 + 10.0 * z.log10();
    let abs: Vec<f64> = blocks.iter().copied().filter(|&z| z > 0.0 && lk(z) > -70.0).collect();
    if abs.is_empty() {
        return (None, peak_db);
    }
    let rel = lk(abs.iter().sum::<f64>() / abs.len() as f64) - 10.0;
    let gated: Vec<f64> = abs.iter().copied().filter(|&z| lk(z) > rel).collect();
    if gated.is_empty() {
        return (None, peak_db);
    }
    (Some(lk(gated.iter().sum::<f64>() / gated.len() as f64)), peak_db)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn track(sr: f64, l: Vec<f32>, r: Vec<f32>) -> Track {
        let frames = l.len();
        Track { id: 1, name: "t".into(), sr, ch: [l, r], frames, src_channels: 2, tags: Vec::new() }
    }
    fn sine(sr: f64, f: f64, amp: f64, sec: f64) -> Vec<f32> {
        (0..(sr * sec) as usize).map(|i| (amp * (2.0 * std::f64::consts::PI * f * i as f64 / sr).sin()) as f32).collect()
    }

    #[test]
    fn loudness_of_reference_tones() {
        // BS.1770: a 997 Hz sine at full scale in one channel reads -3.01 LKFS; in both channels 0.0
        for sr in [44100.0, 48000.0, 96000.0] {
            let s = sine(sr, 997.0, 0.1, 6.0); // -20 dBFS
            let (l, p) = loudness(&track(sr, s.clone(), s.clone()));
            assert!((l.unwrap() + 20.0).abs() < 0.1, "stereo -20 dBFS at {} Hz: {:?}", sr, l);
            assert!((p.unwrap() + 20.0).abs() < 0.05, "peak {:?}", p);
            let (l, _) = loudness(&track(sr, s.clone(), vec![0.0; s.len()]));
            assert!((l.unwrap() + 23.01).abs() < 0.1, "one channel: {:?}", l);
        }
        // the K weighting: 100 Hz reads lower than 1 kHz, 4 kHz higher (shelf of +4 dB)
        let lo = loudness(&track(48000.0, sine(48000.0, 100.0, 0.1, 5.0), sine(48000.0, 100.0, 0.1, 5.0))).0.unwrap();
        let hi = loudness(&track(48000.0, sine(48000.0, 4000.0, 0.1, 5.0), sine(48000.0, 4000.0, 0.1, 5.0))).0.unwrap();
        assert!(lo < -20.5 && lo > -22.5, "100 Hz: {}", lo);
        assert!(hi > -17.5 && hi < -15.5, "4 kHz: {}", hi);
    }

    #[test]
    fn loudness_gate_ignores_silence_and_quiet_parts() {
        let sr = 48000.0;
        let mut s = sine(sr, 997.0, 0.1, 5.0);
        s.extend(vec![0.0f32; (sr * 20.0) as usize]); // 20 s of silence do not pull the value down
        let (l, _) = loudness(&track(sr, s.clone(), s));
        assert!((l.unwrap() + 20.0).abs() < 0.15, "{:?}", l);
        let mut s = sine(sr, 997.0, 0.1, 10.0);
        s.extend(sine(sr, 997.0, 0.001, 10.0)); // a part 40 dB lower is below the relative gate
        let (l, _) = loudness(&track(sr, s.clone(), s));
        assert!((l.unwrap() + 20.0).abs() < 0.2, "{:?}", l);
        assert_eq!(loudness(&track(sr, vec![0.0; 96000], vec![0.0; 96000])), (None, None));
    }

    /// chords of a key as a sum of sines with a few harmonics, one chord per second
    fn progression(sr: f64, root: usize, minor: bool) -> Vec<f32> {
        // I - IV - V - I (major), i - iv - v - i with a raised 7th in the dominant (minor); a bass on the root of each chord
        let chords: Vec<Vec<usize>> = if minor { vec![vec![0, 3, 7], vec![5, 8, 12], vec![7, 10, 14], vec![0, 3, 7], vec![8, 12, 15], vec![7, 11, 14], vec![0, 3, 7], vec![0, 3, 7]] } else { vec![vec![0, 4, 7], vec![5, 9, 12], vec![7, 11, 14], vec![0, 4, 7], vec![9, 12, 16], vec![7, 11, 14], vec![0, 4, 7], vec![0, 4, 7]] };
        let n = (sr * 1.0) as usize;
        let mut out = Vec::with_capacity(n * chords.len() * 2);
        for _ in 0..2 {
            for ch in &chords {
                for i in 0..n {
                    let t = i as f64 / sr;
                    let env = (-t * 2.0).exp();
                    let mut s = 0.0;
                    for (j, &semi) in ch.iter().enumerate() {
                        let f = 261.6256 * 2f64.powf((root + semi) as f64 / 12.0);
                        for h in 1..=4 {
                            s += (2.0 * std::f64::consts::PI * f * h as f64 * t).sin() / (h * h) as f64 * if j == 0 { 1.0 } else { 0.8 };
                        }
                    }
                    let fb = 65.4064 * 2f64.powf((root + ch[0]) as f64 / 12.0);
                    s += 1.5 * (2.0 * std::f64::consts::PI * fb * t).sin() + 0.7 * (2.0 * std::f64::consts::PI * 2.0 * fb * t).sin();
                    out.push((0.12 * s * env) as f32);
                }
            }
        }
        out
    }

    #[test]
    fn key_of_chord_progressions_in_all_24_keys() {
        for sr in [44100.0, 48000.0] {
            for root in 0..12 {
                for minor in [false, true] {
                    let s = progression(sr, root, minor);
                    let want = root + if minor { 12 } else { 0 };
                    let (k, conf) = detect_key(&track(sr, s.clone(), s)).expect("a key");
                    assert_eq!(k, want, "{} Hz: wanted {} got {} (confidence {:.2})", sr, key_name(want), key_name(k), conf);
                }
            }
        }
        assert!(detect_key(&track(48000.0, vec![0.0; 480000], vec![0.0; 480000])).is_none());
    }

    #[test]
    fn key_names_camelot_and_tags() {
        assert_eq!((key_name(21), camelot(21)), ("Am".to_string(), "8A".to_string()));
        assert_eq!((key_name(0), camelot(0)), ("C".to_string(), "8B".to_string()));
        let wheel_minor = ["Abm", "Ebm", "Bbm", "Fm", "Cm", "Gm", "Dm", "Am", "Em", "Bm", "F#m", "Dbm"];
        let wheel_major = ["B", "F#", "Db", "Ab", "Eb", "Bb", "F", "C", "G", "D", "A", "E"];
        for k in 0..24 {
            let c = camelot(k);
            let n: usize = c[..c.len() - 1].parse().unwrap();
            assert_eq!(key_name(k), if c.ends_with('A') { wheel_minor[n - 1] } else { wheel_major[n - 1] }, "{}", c);
            assert_eq!(parse_key(&c), Some(k));
            assert_eq!(parse_key(&key_name(k)), Some(k), "{}", key_name(k));
        }
        for (text, want) in [("A minor", "Am"), ("Amin", "Am"), ("F#m", "F#m"), ("Gb", "F#"), ("C#m", "Dbm"), ("G#", "Ab"), ("A♭m", "Abm"), ("08A", "Am"), ("1m", "Am"), ("1d", "C"), ("Bbm", "Bbm"), ("Bm", "Bm"), ("B", "B"), ("Bb", "Bb"), ("b", "B"), ("D major", "D"), ("Hm", "Bm")] {
            assert_eq!(parse_key(text).map(key_name).as_deref(), Some(want), "{}", text);
        }
        for bad in ["", "o", "13A", "0B", "X", "Am7", "128"] {
            assert_eq!(parse_key(bad), None, "{}", bad);
        }
    }
}
