//! DSP building blocks: parameter smoothing, biquad filters (Web Audio formulas, so the sound of the EQ / filters
//! matches the browser version), delay lines, reverb.
use std::f64::consts::PI;

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum FType {
    Lowpass,
    Highpass,
    Bandpass,
    Notch,
    Allpass,
    Peaking,
    Lowshelf,
    Highshelf,
}
impl FType {
    pub fn parse(s: &str) -> Option<FType> {
        Some(match s {
            "lowpass" => FType::Lowpass,
            "highpass" => FType::Highpass,
            "bandpass" => FType::Bandpass,
            "notch" => FType::Notch,
            "allpass" => FType::Allpass,
            "peaking" => FType::Peaking,
            "lowshelf" => FType::Lowshelf,
            "highshelf" => FType::Highshelf,
            _ => return None,
        })
    }
}

#[derive(Clone, Copy)]
pub struct Coefs {
    pub b0: f64,
    pub b1: f64,
    pub b2: f64,
    pub a1: f64,
    pub a2: f64,
}
impl Coefs {
    pub const UNITY: Coefs = Coefs { b0: 1.0, b1: 0.0, b2: 0.0, a1: 0.0, a2: 0.0 };
}

/// Biquad coefficients exactly as defined for BiquadFilterNode (Q of lowpass / highpass is in dB).
pub fn coefs(t: FType, freq: f64, q: f64, gain_db: f64, sr: f64) -> Coefs {
    let f = freq.max(1.0).min(sr * 0.499);
    let w0 = 2.0 * PI * f / sr;
    let (sn, cs) = w0.sin_cos();
    let a = 10f64.powf(gain_db / 40.0);
    let q_lin = q.max(1e-4);
    let aq = sn / (2.0 * q_lin);
    let aq_db = sn / (2.0 * 10f64.powf(q / 20.0));
    let a_s = sn / 2.0 * 2f64.sqrt();
    let (b0, b1, b2, a0, a1, a2) = match t {
        FType::Lowpass => ((1.0 - cs) / 2.0, 1.0 - cs, (1.0 - cs) / 2.0, 1.0 + aq_db, -2.0 * cs, 1.0 - aq_db),
        FType::Highpass => ((1.0 + cs) / 2.0, -(1.0 + cs), (1.0 + cs) / 2.0, 1.0 + aq_db, -2.0 * cs, 1.0 - aq_db),
        FType::Bandpass => (aq, 0.0, -aq, 1.0 + aq, -2.0 * cs, 1.0 - aq),
        FType::Notch => (1.0, -2.0 * cs, 1.0, 1.0 + aq, -2.0 * cs, 1.0 - aq),
        FType::Allpass => (1.0 - aq, -2.0 * cs, 1.0 + aq, 1.0 + aq, -2.0 * cs, 1.0 - aq),
        FType::Peaking => (1.0 + aq * a, -2.0 * cs, 1.0 - aq * a, 1.0 + aq / a, -2.0 * cs, 1.0 - aq / a),
        FType::Lowshelf => {
            let k = 2.0 * a_s * a.sqrt();
            (
                a * ((a + 1.0) - (a - 1.0) * cs + k),
                2.0 * a * ((a - 1.0) - (a + 1.0) * cs),
                a * ((a + 1.0) - (a - 1.0) * cs - k),
                (a + 1.0) + (a - 1.0) * cs + k,
                -2.0 * ((a - 1.0) + (a + 1.0) * cs),
                (a + 1.0) + (a - 1.0) * cs - k,
            )
        }
        FType::Highshelf => {
            let k = 2.0 * a_s * a.sqrt();
            (
                a * ((a + 1.0) + (a - 1.0) * cs + k),
                -2.0 * a * ((a - 1.0) + (a + 1.0) * cs),
                a * ((a + 1.0) + (a - 1.0) * cs - k),
                (a + 1.0) - (a - 1.0) * cs + k,
                2.0 * ((a - 1.0) - (a + 1.0) * cs),
                (a + 1.0) - (a - 1.0) * cs - k,
            )
        }
    };
    Coefs { b0: b0 / a0, b1: b1 / a0, b2: b2 / a0, a1: a1 / a0, a2: a2 / a0 }
}

#[derive(Clone, Copy, Default)]
pub struct BqState {
    z1: f64,
    z2: f64,
}
impl BqState {
    #[inline]
    pub fn tick(&mut self, c: &Coefs, x: f64) -> f64 {
        let y = c.b0 * x + self.z1;
        self.z1 = c.b1 * x - c.a1 * y + self.z2;
        self.z2 = c.b2 * x - c.a2 * y;
        y
    }
    pub fn reset(&mut self) {
        self.z1 = 0.0;
        self.z2 = 0.0;
    }
}

/// StereoPannerNode algorithm for a stereo input (equal power).
#[inline]
pub fn pan_stereo(l: f32, r: f32, pan: f32) -> (f32, f32) {
    let p = pan.max(-1.0).min(1.0);
    if p <= 0.0 {
        let x = (p + 1.0) * std::f32::consts::FRAC_PI_2;
        (l + r * x.cos(), r * x.sin())
    } else {
        let x = p * std::f32::consts::FRAC_PI_2;
        (l * x.cos(), r + l * x.sin())
    }
}

/// Algorithmic stereo reverb (8 damped combs + 4 allpasses per side). Buffers are sized for 192 kHz once, so a change
/// of the sample rate needs no allocation.
pub struct Reverb {
    comb: Vec<Vec<f32>>, // 16 lines: 8 left, 8 right
    clen: [usize; 16],
    ci: [usize; 16],
    cfb: [f32; 16],
    cst: [f32; 16],
    ap: Vec<Vec<f32>>, // 8 lines
    alen: [usize; 8],
    ai: [usize; 8],
    pub sr: f32,
    rt: f32,
    gain: f32,
}
const COMB_LEN: [usize; 8] = [1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617];
const AP_LEN: [usize; 4] = [556, 441, 341, 225];
const RV_MAX_SR: f32 = 192000.0;
const RV_DAMP: f32 = 0.22;
impl Reverb {
    pub fn new(sr: f32) -> Reverb {
        let k = RV_MAX_SR / 44100.0;
        let comb = (0..16).map(|i| vec![0.0f32; ((COMB_LEN[i % 8] + 23) as f32 * k) as usize + 2]).collect();
        let ap = (0..8).map(|i| vec![0.0f32; ((AP_LEN[i % 4] + 23) as f32 * k) as usize + 2]).collect();
        let mut r = Reverb { comb, clen: [1; 16], ci: [0; 16], cfb: [0.0; 16], cst: [0.0; 16], ap, alen: [1; 8], ai: [0; 8], sr, rt: 1.6, gain: 1.0 };
        r.set_sr(sr);
        r
    }
    pub fn set_sr(&mut self, sr: f32) {
        self.sr = sr.min(RV_MAX_SR).max(8000.0);
        let k = self.sr / 44100.0;
        for i in 0..16 {
            let spread = if i >= 8 { 23 } else { 0 };
            self.clen[i] = (((COMB_LEN[i % 8] + spread) as f32 * k) as usize).max(1).min(self.comb[i].len());
            self.ci[i] = 0;
            self.cst[i] = 0.0;
            self.comb[i].iter_mut().for_each(|x| *x = 0.0);
        }
        for i in 0..8 {
            let spread = if i >= 4 { 23 } else { 0 };
            self.alen[i] = (((AP_LEN[i % 4] + spread) as f32 * k) as usize).max(1).min(self.ap[i].len());
            self.ai[i] = 0;
            self.ap[i].iter_mut().for_each(|x| *x = 0.0);
        }
        let l = self.rt;
        self.set_len(l);
    }
    /// `len` is the length of the impulse response in seconds (the browser version convolved with decaying noise of
    /// this length); the level is matched to the normalised ConvolverNode.
    pub fn set_len(&mut self, len: f32) {
        self.rt = len.max(0.2).min(8.0);
        let rt60 = self.rt * 0.9;
        let mut pw = 0.0f32;
        for i in 0..16 {
            let g = 10f32.powf(-3.0 * self.clen[i] as f32 / (self.sr * rt60));
            self.cfb[i] = g;
            if i < 8 {
                pw += 1.0 / (1.0 - g * g);
            }
        }
        let target = 0.00125 * (self.rt * 44100.0).sqrt() * (44100.0 / self.sr).sqrt();
        self.gain = target / pw.sqrt() * 1.43; // 1.43: what the damping in the loops takes away (measured)
    }
    #[inline]
    pub fn tick(&mut self, l: f32, r: f32) -> (f32, f32) {
        let x = (l + r) * 0.5 * self.gain;
        let mut out = [0.0f32; 2];
        for side in 0..2 {
            let mut s = 0.0;
            for c in side * 8..side * 8 + 8 {
                let i = self.ci[c];
                let o = self.comb[c][i];
                self.cst[c] = o * (1.0 - RV_DAMP) + self.cst[c] * RV_DAMP;
                self.comb[c][i] = x + self.cst[c] * self.cfb[c];
                self.ci[c] = if i + 1 >= self.clen[c] { 0 } else { i + 1 };
                s += o;
            }
            for a in side * 4..side * 4 + 4 {
                let i = self.ai[a];
                let b = self.ap[a][i];
                let v = s + b * 0.5;
                let o = b - v * 0.5;
                self.ap[a][i] = v;
                self.ai[a] = if i + 1 >= self.alen[a] { 0 } else { i + 1 };
                s = o;
            }
            out[side] = s;
        }
        (out[0], out[1])
    }
}

/// Cubic (Hermite) interpolation between x0 and x1.
#[inline]
pub fn hermite(xm1: f32, x0: f32, x1: f32, x2: f32, t: f32) -> f32 {
    let c = (x1 - xm1) * 0.5;
    let v = x0 - x1;
    let w = c + v;
    let a = w + v + (x2 - x0) * 0.5;
    let b = w + a;
    ((a * t - b) * t + c) * t + x0
}
