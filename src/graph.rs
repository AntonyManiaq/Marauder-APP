//! The real-time audio graph: a small Web-Audio-compatible node engine. The control surface describes the signal
//! path with the same vocabulary it used in the browser (gain, biquad, delay, panner, oscillator, wave shaper, buffer
//! source, analyser) plus native nodes for device inputs / outputs and the recorder, and this module renders it in
//! quanta of `Q` frames inside the audio callback.
use super::dsp::{coefs, hermite, pan_stereo, BqState, Coefs, FType, Reverb};
use super::ring::{Ring, Spsc};
use super::track::Track;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::Arc;

pub const Q: usize = 64; // render quantum, frames
pub const MAXN: usize = 2048; // node slots
pub const NIN: usize = 3; // input buses: CH3, CH4, MIC
pub const NOUT: usize = 2; // stereo outputs
pub const MAX_SR: f32 = 192000.0;
pub type Buf = [[f32; Q]; 2];
const ZERO: Buf = [[0.0; Q]; 2];

pub struct Io {
    pub ins: [Buf; NIN],
    pub outs: [Buf; NOUT],
}
impl Io {
    pub fn new() -> Io {
        Io { ins: [ZERO; NIN], outs: [ZERO; NOUT] }
    }
}

/// Values shared with the control side (meters, statistics).
pub struct Meters {
    pub an: Vec<AtomicU32>,
    pub inp: [AtomicU32; NIN],
    pub out: [AtomicU32; NOUT],
    pub frames: AtomicU64,
    pub load: AtomicU32,     // peak render load since the last report, 1/1000
    pub xruns: AtomicU32,    // device reported under / overflows
    pub dropped: AtomicU32,  // control messages lost because the queue was full
    pub aux_slips: AtomicU32, // corrections on the second device (skipped or repeated blocks)
    pub faults: AtomicU32,   // 12.4: blocks after a fault in the renderer (the sound went on)
    pub aux_fill: [AtomicU32; 8], // sound waiting in the link to a second device, microseconds: outputs, then inputs
}
impl Meters {
    pub fn new() -> Meters {
        Meters {
            an: (0..MAXN).map(|_| AtomicU32::new(0)).collect(),
            inp: Default::default(),
            out: Default::default(),
            frames: AtomicU64::new(0),
            load: AtomicU32::new(0),
            xruns: AtomicU32::new(0),
            dropped: AtomicU32::new(0),
            aux_slips: AtomicU32::new(0),
            faults: AtomicU32::new(0),
            aux_fill: Default::default(),
        }
    }
}
#[inline]
pub fn peak_store(a: &AtomicU32, v: f32) {
    // positive floats compare like their bit patterns
    let b = v.to_bits();
    if b > a.load(Ordering::Relaxed) && v.is_finite() {
        a.store(b, Ordering::Relaxed);
    }
}
pub fn peak_take(a: &AtomicU32) -> f32 {
    f32::from_bits(a.swap(0, Ordering::Relaxed))
}

/* ------------------------------------------------------------------ parameters */

#[derive(Clone, Copy)]
struct Ev {
    t: u64,
    v: f32,
    lin: bool,
}
pub struct Param {
    v: f32,
    min: f32,
    max: f32,
    tgt: Option<(f32, f32)>,
    evs: Vec<Ev>,
    last_t: u64,
    last_v: f32,
}
#[derive(Clone, Copy, Debug)]
pub enum POp {
    Set(f32),
    Target(f32, f32),
    At(f32, f32),
    Lin(f32, f32),
}
impl Param {
    pub fn new(v: f32, min: f32, max: f32) -> Param {
        Param { v, min, max, tgt: None, evs: Vec::with_capacity(16), last_t: 0, last_v: v }
    }
    fn apply(&mut self, op: POp, now: u64, sr: f32) {
        match op {
            POp::Set(v) => {
                if v.is_finite() {
                    self.v = v;
                    self.tgt = None;
                }
            }
            POp::Target(v, tc) => {
                if v.is_finite() {
                    if tc > 0.0 {
                        self.tgt = Some((v, tc));
                    } else {
                        self.v = v;
                        self.tgt = None;
                    }
                }
            }
            POp::At(v, dt) | POp::Lin(v, dt) => {
                if !v.is_finite() || !dt.is_finite() || self.evs.len() >= self.evs.capacity() {
                    return;
                }
                if self.evs.is_empty() {
                    self.last_t = now;
                    self.last_v = self.v;
                }
                let t = now + (dt.max(0.0) * sr) as u64;
                let lin = matches!(op, POp::Lin(..));
                let at = self.evs.iter().position(|e| e.t > t).unwrap_or(self.evs.len());
                self.evs.insert(at, Ev { t, v, lin });
            }
        }
    }
    /// Fills `out` with the value for every frame of the quantum. Returns true when the value changes inside it.
    #[inline]
    fn run(&mut self, t0: u64, sr: f32, md: Option<&[f32; Q]>, out: &mut [f32; Q]) -> bool {
        if self.tgt.is_none() && self.evs.is_empty() && md.is_none() {
            let v = self.v.max(self.min).min(self.max);
            *out = [v; Q];
            return false;
        }
        let k = match self.tgt {
            Some((_, tc)) => 1.0 - (-1.0 / (tc * sr)).exp(),
            None => 0.0,
        };
        for i in 0..Q {
            let t = t0 + i as u64;
            while let Some(&e) = self.evs.first() {
                if e.t <= t {
                    self.v = e.v;
                    self.last_t = e.t;
                    self.last_v = e.v;
                    if !e.lin {
                        self.tgt = None;
                    }
                    self.evs.remove(0);
                } else {
                    if e.lin {
                        let span = (e.t - self.last_t).max(1) as f32;
                        self.v = self.last_v + (e.v - self.last_v) * (t.saturating_sub(self.last_t) as f32 / span);
                    }
                    break;
                }
            }
            if let Some((tg, _)) = self.tgt {
                self.v += (tg - self.v) * k;
            }
            let m = match md {
                Some(m) => m[i],
                None => 0.0,
            };
            out[i] = (self.v + m).max(self.min).min(self.max);
        }
        if let Some((tg, _)) = self.tgt {
            if (tg - self.v).abs() <= 1e-6 * (1.0 + tg.abs()) {
                self.v = tg;
                self.tgt = None;
            }
        }
        true
    }
}

/* ------------------------------------------------------------------ nodes */

const LIM_CAP: usize = 512; // limiter delay line (1.5 ms at 192 kHz = 288 frames)

pub struct RecShared {
    pub ring: Ring,
    pub on: AtomicBool,
    pub lost: AtomicU32,
}

pub enum Node {
    Gain { gain: Param },
    Biquad { t: FType, p: [Param; 4], c: Coefs, s: [BqState; 2], last: [f32; 3] },
    Delay { time: Param, l: Vec<f32>, r: Vec<f32>, mask: usize, w: usize, tb: [f32; Q] },
    Pan { pan: Param },
    Osc { shape: u8, freq: Param, detune: Param, phase: f64, on: bool, stop_at: u64 },
    Shaper { curve: Option<Box<[f32]>> },
    Split,
    Src { track: Option<Arc<Track>>, rev: bool, rate: Param, detune: Param, looped: bool, ls: f64, le: f64, pos: f64, rs: f32, state: u8, start_at: u64, stop_at: u64, fade: f32 },
    An { slot: usize },
    Reverb { rv: Box<Reverb> },
    In { k: usize },
    Out { k: usize },
    Dest,
    Rec { sh: Arc<RecShared> },
    /// Look-ahead peak limiter (master): params 0 = on (0 / 1), 1 = ceiling (linear). Reports its gain reduction like an analyser.
    Limiter { on: Param, ceil: Param, slot: usize, l: Vec<f32>, r: Vec<f32>, w: usize, g: f32, tgt: f32, hold: u32, mix: f32 },
}

pub enum Prop {
    FilterType(FType),
    OscType(u8),
    Curve(Option<Box<[f32]>>),
    Buffer(Option<Arc<Track>>, bool),
    Loop(bool, f64, f64),
    Start(f32, f64),
    Stop(f32),
    RevLen(f32),
}

impl Node {
    /// Built on the control thread (this is where all memory is allocated).
    pub fn create(kind: &str, arg: f64, sr: f32, slot: usize, rec: &Arc<RecShared>) -> Option<Node> {
        Some(match kind {
            "gain" => Node::Gain { gain: Param::new(1.0, -1e6, 1e6) },
            "biquad" => Node::Biquad {
                t: FType::Lowpass,
                p: [Param::new(350.0, 1.0, 96000.0), Param::new(1.0, -100.0, 1000.0), Param::new(0.0, -200.0, 200.0), Param::new(0.0, -153600.0, 153600.0)],
                c: Coefs::UNITY,
                s: [BqState::default(); 2],
                last: [f32::NAN; 3],
            },
            "delay" => {
                let max = if arg > 0.0 { arg.min(10.0) as f32 } else { 1.0 };
                let cap = ((max * MAX_SR) as usize + 2 * Q + 4).next_power_of_two();
                Node::Delay { time: Param::new(0.0, 0.0, max), l: vec![0.0; cap], r: vec![0.0; cap], mask: cap - 1, w: 0, tb: [0.0; Q] }
            }
            "pan" => Node::Pan { pan: Param::new(0.0, -1.0, 1.0) },
            "osc" => Node::Osc { shape: 0, freq: Param::new(440.0, -96000.0, 96000.0), detune: Param::new(0.0, -153600.0, 153600.0), phase: 0.0, on: false, stop_at: u64::MAX },
            "shaper" => Node::Shaper { curve: None },
            "split" => Node::Split,
            "src" => Node::Src {
                track: None,
                rev: false,
                rate: Param::new(1.0, -64.0, 64.0),
                detune: Param::new(0.0, -153600.0, 153600.0),
                looped: false,
                ls: 0.0,
                le: 0.0,
                pos: 0.0,
                rs: 0.0,
                state: 0,
                start_at: 0,
                stop_at: u64::MAX,
                fade: 0.0,
            },
            "an" => Node::An { slot },
            "reverb" => Node::Reverb { rv: Box::new(Reverb::new(sr)) },
            "in" => Node::In { k: (arg as usize).min(NIN - 1) },
            "out" => Node::Out { k: (arg as usize).min(NOUT - 1) },
            "dest" => Node::Dest,
            "rec" => Node::Rec { sh: rec.clone() },
            "limiter" => Node::Limiter { on: Param::new(1.0, 0.0, 1.0), ceil: Param::new(0.966, 0.05, 1.0), slot, l: vec![0.0; LIM_CAP], r: vec![0.0; LIM_CAP], w: 0, g: 1.0, tgt: 1.0, hold: 0, mix: 1.0 },
            _ => return None,
        })
    }
    fn param(&mut self, i: usize) -> Option<&mut Param> {
        match self {
            Node::Gain { gain } if i == 0 => Some(gain),
            Node::Biquad { p, .. } if i < 4 => Some(&mut p[i]),
            Node::Delay { time, .. } if i == 0 => Some(time),
            Node::Pan { pan } if i == 0 => Some(pan),
            Node::Limiter { on, ceil, .. } => match i {
                0 => Some(on),
                1 => Some(ceil),
                _ => None,
            },
            Node::Osc { freq, detune, .. } => match i {
                0 => Some(freq),
                1 => Some(detune),
                _ => None,
            },
            Node::Src { rate, detune, .. } => match i {
                0 => Some(rate),
                1 => Some(detune),
                _ => None,
            },
            _ => None,
        }
    }
    /// Returns a value the audio thread must not free itself.
    fn set_prop(&mut self, p: Prop, now: u64, sr: f32) -> Option<Garbage> {
        match (self, p) {
            (Node::Biquad { t, last, .. }, Prop::FilterType(nt)) => {
                *t = nt;
                last[0] = f32::NAN;
                None
            }
            (Node::Osc { shape, .. }, Prop::OscType(s)) => {
                *shape = s;
                None
            }
            (Node::Shaper { curve }, Prop::Curve(c)) => std::mem::replace(curve, c).map(Garbage::Curve),
            (Node::Src { track, rev, .. }, Prop::Buffer(tr, r)) => {
                *rev = r;
                std::mem::replace(track, tr).map(Garbage::Track)
            }
            (Node::Src { looped, ls, le, .. }, Prop::Loop(on, a, b)) => {
                *looped = on;
                *ls = a;
                *le = b;
                None
            }
            (Node::Src { state, start_at, pos, track, fade, rs, .. }, Prop::Start(dt, off)) => {
                if *state == 0 {
                    *state = 1;
                    *start_at = now + (dt.max(0.0) * sr) as u64;
                    *pos = off.max(0.0) * track.as_ref().map(|t| t.sr).unwrap_or(44100.0);
                    *fade = 0.0;
                    *rs = -1.0; // take the rate of the first rendered frame without a ramp
                }
                None
            }
            (Node::Src { stop_at, .. }, Prop::Stop(dt)) => {
                *stop_at = now + (dt.max(0.0) * sr) as u64;
                None
            }
            (Node::Osc { on, .. }, Prop::Start(..)) => {
                *on = true;
                None
            }
            (Node::Osc { stop_at, .. }, Prop::Stop(dt)) => {
                *stop_at = now + (dt.max(0.0) * sr) as u64;
                None
            }
            (Node::Reverb { rv }, Prop::RevLen(l)) => {
                rv.set_len(l);
                None
            }
            (_, Prop::Curve(Some(c))) => Some(Garbage::Curve(c)),
            (_, Prop::Buffer(Some(t), _)) => Some(Garbage::Track(t)),
            _ => None,
        }
    }
    fn set_sr(&mut self, sr: f32) {
        match self {
            Node::Delay { l, r, w, .. } => {
                l.iter_mut().for_each(|x| *x = 0.0);
                r.iter_mut().for_each(|x| *x = 0.0);
                *w = 0;
            }
            Node::Reverb { rv } => rv.set_sr(sr),
            Node::Biquad { s, last, .. } => {
                s[0].reset();
                s[1].reset();
                last[0] = f32::NAN;
            }
            _ => {}
        }
    }
}

#[inline]
fn delay_read(l: &[f32], r: &[f32], mask: usize, w: usize, tb: &[f32; Q], sr: f32, min_d: f32, out: &mut Buf) {
    let cap = (mask + 1) as f32;
    for i in 0..Q {
        let d = (tb[i] * sr).max(min_d).min(cap - (2 * Q) as f32);
        let di = d as usize;
        let f = d - di as f32;
        let i0 = (w + i).wrapping_sub(di) & mask;
        let i1 = i0.wrapping_sub(1) & mask;
        out[0][i] = l[i0] * (1.0 - f) + l[i1] * f;
        out[1][i] = r[i0] * (1.0 - f) + r[i1] * f;
    }
}

struct Ctx<'a> {
    sr: f32,
    frame: u64,
    io: &'a mut Io,
    meters: &'a Meters,
}

impl Node {
    #[inline]
    fn process(&mut self, inb: &Buf, out: &mut Buf, pm: &[[f32; Q]; 4], has: &[bool; 4], cx: &mut Ctx) {
        let md = |i: usize| if has[i] { Some(&pm[i]) } else { None };
        let mut pb = [0.0f32; Q];
        match self {
            Node::Gain { gain } => {
                if gain.run(cx.frame, cx.sr, md(0), &mut pb) {
                    for i in 0..Q {
                        out[0][i] = inb[0][i] * pb[i];
                        out[1][i] = inb[1][i] * pb[i];
                    }
                } else {
                    let g = pb[0];
                    for i in 0..Q {
                        out[0][i] = inb[0][i] * g;
                        out[1][i] = inb[1][i] * g;
                    }
                }
            }
            Node::Biquad { t, p, c, s, last } => {
                let mut fb = [0.0f32; Q];
                let mut qb = [0.0f32; Q];
                let mut gb = [0.0f32; Q];
                let mut db = [0.0f32; Q];
                let a = p[0].run(cx.frame, cx.sr, md(0), &mut fb) | p[1].run(cx.frame, cx.sr, md(1), &mut qb) | p[2].run(cx.frame, cx.sr, md(2), &mut gb) | p[3].run(cx.frame, cx.sr, md(3), &mut db);
                let sr = cx.sr as f64;
                if a {
                    const STEP: usize = 8;
                    for b in 0..Q / STEP {
                        let i0 = b * STEP;
                        let f = fb[i0] as f64 * 2f64.powf(db[i0] as f64 / 1200.0);
                        *c = coefs(*t, f, qb[i0] as f64, gb[i0] as f64, sr);
                        for i in i0..i0 + STEP {
                            out[0][i] = s[0].tick(c, inb[0][i] as f64) as f32;
                            out[1][i] = s[1].tick(c, inb[1][i] as f64) as f32;
                        }
                    }
                    last[0] = f32::NAN;
                } else {
                    let f = fb[0] * 2f32.powf(db[0] / 1200.0);
                    if last[0] != f || last[1] != qb[0] || last[2] != gb[0] {
                        *last = [f, qb[0], gb[0]];
                        *c = coefs(*t, f as f64, qb[0] as f64, gb[0] as f64, sr);
                    }
                    for i in 0..Q {
                        out[0][i] = s[0].tick(c, inb[0][i] as f64) as f32;
                        out[1][i] = s[1].tick(c, inb[1][i] as f64) as f32;
                    }
                }
                // a filter that blew up (extreme modulation) must not stay silent / loud for ever
                if !(out[0][Q - 1].abs() < 1e4) || !(out[1][Q - 1].abs() < 1e4) {
                    s[0].reset();
                    s[1].reset();
                    *out = ZERO;
                }
            }
            Node::Delay { time, l, r, mask, w, tb } => {
                // not in a feedback loop: write first, then read (any delay from 0)
                time.run(cx.frame, cx.sr, md(0), tb);
                for i in 0..Q {
                    l[(*w + i) & *mask] = inb[0][i];
                    r[(*w + i) & *mask] = inb[1][i];
                }
                delay_read(l, r, *mask, *w, tb, cx.sr, 0.0, out);
                *w = (*w + Q) & *mask;
            }
            Node::Pan { pan } => {
                pan.run(cx.frame, cx.sr, md(0), &mut pb);
                for i in 0..Q {
                    let (a, b) = pan_stereo(inb[0][i], inb[1][i], pb[i]);
                    out[0][i] = a;
                    out[1][i] = b;
                }
            }
            Node::Osc { shape, freq, detune, phase, on, stop_at } => {
                let mut db = [0.0f32; Q];
                freq.run(cx.frame, cx.sr, md(0), &mut pb);
                let da = detune.run(cx.frame, cx.sr, md(1), &mut db);
                if !*on || cx.frame >= *stop_at {
                    *out = ZERO;
                    return;
                }
                let dk = if da { 1.0 } else { 2f32.powf(db[0] / 1200.0) };
                for i in 0..Q {
                    let f = if da { pb[i] * 2f32.powf(db[i] / 1200.0) } else { pb[i] * dk };
                    let ph = *phase;
                    let v = match *shape {
                        1 => {
                            if ph < 0.5 {
                                1.0
                            } else {
                                -1.0
                            }
                        }
                        2 => 2.0 * (ph + 0.5).fract() - 1.0,
                        3 => {
                            let x = (ph + 0.25).fract();
                            1.0 - 4.0 * (x - 0.5).abs()
                        }
                        _ => (ph * std::f64::consts::TAU).sin(),
                    } as f32;
                    let v = if cx.frame + i as u64 >= *stop_at { 0.0 } else { v };
                    out[0][i] = v;
                    out[1][i] = v;
                    *phase = (ph + f as f64 / cx.sr as f64).rem_euclid(1.0);
                }
            }
            Node::Shaper { curve } => match curve {
                Some(c) if c.len() >= 2 => {
                    let n = c.len();
                    let h = (n - 1) as f32 * 0.5;
                    for ch in 0..2 {
                        for i in 0..Q {
                            let v = h * (inb[ch][i] + 1.0);
                            out[ch][i] = if !(v > 0.0) {
                                c[0]
                            } else if v >= (n - 1) as f32 {
                                c[n - 1]
                            } else {
                                let k = v as usize;
                                let f = v - k as f32;
                                c[k] * (1.0 - f) + c[k + 1] * f
                            };
                        }
                    }
                }
                _ => *out = *inb,
            },
            Node::Split => *out = *inb,
            Node::Src { track, rev, rate, detune, looped, ls, le, pos, rs, state, start_at, stop_at, fade } => {
                let mut db = [0.0f32; Q];
                rate.run(cx.frame, cx.sr, md(0), &mut pb);
                detune.run(cx.frame, cx.sr, md(1), &mut db);
                *out = ZERO;
                let t = match track {
                    Some(t) if *state == 1 => t,
                    _ => return,
                };
                let n = t.frames as isize;
                let step = t.sr / cx.sr as f64;
                let k = 1.0 - (-1.0 / (0.0015 * cx.sr)).exp();
                let (lsf, lef) = (*ls * t.sr, (*le * t.sr).min(n as f64));
                let lp = *looped && lef - lsf > 4.0;
                let at = |c: usize, i: isize| -> f32 {
                    if i < 0 || i >= n {
                        0.0
                    } else if *rev {
                        t.ch[c][(n - 1 - i) as usize]
                    } else {
                        t.ch[c][i as usize]
                    }
                };
                for i in 0..Q {
                    let now = cx.frame + i as u64;
                    if now < *start_at {
                        continue;
                    }
                    let want = pb[i].max(0.0) * if db[i] != 0.0 { 2f32.powf(db[i] / 1200.0) } else { 1.0 };
                    if *rs < 0.0 {
                        *rs = want;
                    }
                    *rs += (want - *rs) * k;
                    if (want - *rs).abs() < 1e-5 {
                        *rs = want;
                    }
                    if now >= *stop_at {
                        *fade -= 1.0 / 96.0;
                        if *fade <= 0.0 {
                            *state = 2;
                            break;
                        }
                    } else if *fade < 1.0 {
                        *fade = (*fade + 1.0 / 96.0).min(1.0);
                    }
                    // a held record must be silent, not a DC offset
                    let g = *fade * (*rs * 60.0).min(1.0);
                    if g > 0.0 {
                        let ip = pos.floor();
                        let fr = (*pos - ip) as f32;
                        let ix = ip as isize;
                        if fr == 0.0 {
                            out[0][i] = at(0, ix) * g;
                            out[1][i] = at(1, ix) * g;
                        } else {
                            out[0][i] = hermite(at(0, ix - 1), at(0, ix), at(0, ix + 1), at(0, ix + 2), fr) * g;
                            out[1][i] = hermite(at(1, ix - 1), at(1, ix), at(1, ix + 1), at(1, ix + 2), fr) * g;
                        }
                    }
                    *pos += *rs as f64 * step;
                    if lp {
                        if *pos >= lef {
                            *pos -= lef - lsf;
                        }
                    } else if *pos >= n as f64 {
                        *state = 2;
                        break;
                    }
                }
            }
            Node::Limiter { on, ceil, slot, l, r, w, g, tgt, hold, mix } => {
                // 1.5 ms look-ahead: the gain is already down when a peak leaves the delay line; attack inside the look-ahead,
                // release 120 ms, both channels get the same gain. A last clamp guarantees the ceiling.
                let mut cb = [0.0f32; Q];
                on.run(cx.frame, cx.sr, md(0), &mut pb);
                ceil.run(cx.frame, cx.sr, md(1), &mut cb);
                let la = ((0.0015 * cx.sr) as usize).max(8).min(LIM_CAP - 1);
                let att = 1.0 - (-5.0 / la as f32).exp();
                let rel = 1.0 - (-1.0 / (0.12 * cx.sr)).exp();
                let slew = 1.0 / (0.01 * cx.sr);
                let mask = LIM_CAP - 1;
                let mut red = 0.0f32;
                for i in 0..Q {
                    let (xl, xr) = (inb[0][i], inb[1][i]);
                    let c = cb[i];
                    let p = xl.abs().max(xr.abs());
                    let gt = if p > c { c / p } else { 1.0 };
                    if gt < *tgt {
                        *tgt = gt;
                        *hold = la as u32;
                    } else if *hold > 0 {
                        *hold -= 1;
                    } else {
                        *tgt = 1.0;
                    }
                    *g += (*tgt - *g) * if *tgt < *g { att } else { rel };
                    let k = (*w + LIM_CAP - la) & mask;
                    let (dl, dr) = (l[k], r[k]);
                    l[*w] = xl;
                    r[*w] = xr;
                    *w = (*w + 1) & mask;
                    let want = if pb[i] >= 0.5 { 1.0 } else { 0.0 };
                    *mix += (want - *mix).max(-slew).min(slew);
                    if *mix <= 0.0 {
                        out[0][i] = xl; // off: straight through, no delay
                        out[1][i] = xr;
                    } else {
                        let (yl, yr) = ((dl * *g).max(-c).min(c), (dr * *g).max(-c).min(c));
                        out[0][i] = xl * (1.0 - *mix) + yl * *mix;
                        out[1][i] = xr * (1.0 - *mix) + yr * *mix;
                        red = red.max(1.0 - *g);
                    }
                }
                peak_store(&cx.meters.an[*slot], red);
            }
            Node::An { slot } => {
                let mut pk = 0.0f32;
                for i in 0..Q {
                    let v = ((inb[0][i] + inb[1][i]) * 0.5).abs();
                    if v > pk {
                        pk = v;
                    }
                }
                peak_store(&cx.meters.an[*slot], pk);
                *out = *inb;
            }
            Node::Reverb { rv } => {
                for i in 0..Q {
                    let (a, b) = rv.tick(inb[0][i], inb[1][i]);
                    out[0][i] = a;
                    out[1][i] = b;
                }
            }
            Node::In { k } => *out = cx.io.ins[*k],
            Node::Out { k } => {
                let o = &mut cx.io.outs[*k];
                for i in 0..Q {
                    o[0][i] += inb[0][i];
                    o[1][i] += inb[1][i];
                }
                *out = *inb;
            }
            Node::Dest => *out = ZERO,
            Node::Rec { sh } => {
                if sh.on.load(Ordering::Relaxed) {
                    let mut il = [0.0f32; 2 * Q];
                    for i in 0..Q {
                        il[2 * i] = inb[0][i];
                        il[2 * i + 1] = inb[1][i];
                    }
                    if sh.ring.push(&il) < 2 * Q {
                        sh.lost.fetch_add(1, Ordering::Relaxed);
                    }
                }
                *out = ZERO;
            }
        }
    }
}

/* ------------------------------------------------------------------ plan and commands */

pub struct Step {
    pub node: u32,
    pub ins: Vec<(u32, i8)>,      // (source slot, -1 = stereo | 0 / 1 = that channel of a splitter)
    pub pins: Vec<(u8, u32, i8)>, // (parameter index, source slot, channel)
    pub cyclic: bool,             // a delay that closes a feedback loop
}
pub struct Plan {
    pub steps: Vec<Step>,
}

pub enum Cmd {
    Add(u32, Box<Node>),
    Del(u32),
    Plan(Box<Plan>),
    Param(u32, u8, POp),
    Prop(u32, Prop),
    Batch(Vec<Cmd>),
    Reset,
}
/// Values the audio thread hands back so that they are freed on the control thread.
#[allow(dead_code)]
pub enum Garbage {
    Node(Box<Node>),
    Plan(Box<Plan>),
    Batch(Vec<Cmd>),
    Curve(Box<[f32]>),
    Track(Arc<Track>),
}

pub struct Graph {
    pub sr: f32,
    pub frame: u64,
    nodes: Vec<Option<Box<Node>>>,
    bufs: Vec<Buf>,
    plan: Box<Plan>,
    cmds: Arc<Spsc<Cmd>>,
    garbage: Arc<Spsc<Garbage>>,
    pub meters: Arc<Meters>,
}

impl Graph {
    pub fn new(sr: f32, cmds: Arc<Spsc<Cmd>>, garbage: Arc<Spsc<Garbage>>, meters: Arc<Meters>) -> Graph {
        Graph { sr, frame: 0, nodes: (0..MAXN).map(|_| None).collect(), bufs: vec![ZERO; MAXN], plan: Box::new(Plan { steps: Vec::new() }), cmds, garbage, meters }
    }
    fn trash(&self, g: Garbage) {
        // when the queue is full the value is freed here (rare; costs a few microseconds)
        let _ = self.garbage.push(g);
    }
    pub fn set_sr(&mut self, sr: f32) {
        if sr == self.sr {
            return;
        }
        self.sr = sr;
        for n in self.nodes.iter_mut().flatten() {
            n.set_sr(sr);
        }
    }
    fn apply(&mut self, c: Cmd) {
        match c {
            Cmd::Add(i, n) => {
                let i = i as usize;
                if i < MAXN {
                    let mut n = n;
                    if let Node::Reverb { rv } = &mut *n {
                        if rv.sr != self.sr {
                            rv.set_sr(self.sr); // created just before the device changed its rate
                        }
                    }
                    if let Some(old) = self.nodes[i].replace(n) {
                        self.trash(Garbage::Node(old));
                    }
                    self.bufs[i] = ZERO;
                } else {
                    self.trash(Garbage::Node(n));
                }
            }
            Cmd::Del(i) => {
                if let Some(old) = self.nodes.get_mut(i as usize).and_then(|s| s.take()) {
                    self.trash(Garbage::Node(old));
                }
            }
            Cmd::Plan(p) => {
                let old = std::mem::replace(&mut self.plan, p);
                self.trash(Garbage::Plan(old));
            }
            Cmd::Param(i, pi, op) => {
                let (now, sr) = (self.frame, self.sr);
                if let Some(Some(n)) = self.nodes.get_mut(i as usize) {
                    if let Some(p) = n.param(pi as usize) {
                        p.apply(op, now, sr);
                    }
                }
            }
            Cmd::Prop(i, p) => {
                let (now, sr) = (self.frame, self.sr);
                let g = match self.nodes.get_mut(i as usize) {
                    Some(Some(n)) => n.set_prop(p, now, sr),
                    _ => match p {
                        Prop::Curve(Some(c)) => Some(Garbage::Curve(c)),
                        Prop::Buffer(Some(t), _) => Some(Garbage::Track(t)),
                        _ => None,
                    },
                };
                if let Some(g) = g {
                    self.trash(g);
                }
            }
            Cmd::Batch(mut v) => {
                for c in v.drain(..) {
                    self.apply(c);
                }
                self.trash(Garbage::Batch(v));
            }
            Cmd::Reset => {
                for i in 0..MAXN {
                    if let Some(old) = self.nodes[i].take() {
                        self.trash(Garbage::Node(old));
                    }
                }
                self.plan.steps.clear();
            }
        }
    }
    #[inline]
    fn gather(bufs: &[Buf], ins: &[(u32, i8)], acc: &mut Buf) {
        *acc = ZERO;
        for &(s, ch) in ins {
            let b = &bufs[s as usize];
            match ch {
                0 | 1 => {
                    let c = &b[ch as usize];
                    for i in 0..Q {
                        acc[0][i] += c[i];
                        acc[1][i] += c[i];
                    }
                }
                _ => {
                    for i in 0..Q {
                        acc[0][i] += b[0][i];
                        acc[1][i] += b[1][i];
                    }
                }
            }
        }
    }
    /// Renders one quantum: reads io.ins, fills io.outs.
    pub fn quantum(&mut self, io: &mut Io) {
        while let Some(c) = self.cmds.pop() {
            self.apply(c);
        }
        io.outs = [ZERO; NOUT];
        let mut inb = ZERO;
        let mut out = ZERO;
        let mut pm = [[0.0f32; Q]; 4];
        let meters = self.meters.clone();
        let mut cx = Ctx { sr: self.sr, frame: self.frame, io, meters: &meters };
        let mut any_cyclic = false;
        for st in self.plan.steps.iter() {
            let idx = st.node as usize;
            let node = match self.nodes[idx].as_mut() {
                Some(n) => n,
                None => continue,
            };
            let mut has = [false; 4];
            for &(pi, s, ch) in st.pins.iter() {
                let pi = pi as usize;
                if pi >= 4 {
                    continue;
                }
                if !has[pi] {
                    pm[pi] = [0.0; Q];
                    has[pi] = true;
                }
                let b = &self.bufs[s as usize];
                for i in 0..Q {
                    pm[pi][i] += match ch {
                        0 => b[0][i],
                        1 => b[1][i],
                        _ => (b[0][i] + b[1][i]) * 0.5,
                    };
                }
            }
            if st.cyclic {
                if let Node::Delay { time, l, r, mask, w, tb } = &mut **node {
                    // read what was written in earlier quanta; this quantum is written at the end
                    any_cyclic = true;
                    time.run(cx.frame, cx.sr, if has[0] { Some(&pm[0]) } else { None }, tb);
                    delay_read(l, r, *mask, *w, tb, cx.sr, Q as f32, &mut out);
                    self.bufs[idx] = out;
                    continue;
                }
            }
            Graph::gather(&self.bufs, &st.ins, &mut inb);
            node.process(&inb, &mut out, &pm, &has, &mut cx);
            self.bufs[idx] = out;
        }
        if any_cyclic {
            for st in self.plan.steps.iter().filter(|s| s.cyclic) {
                Graph::gather(&self.bufs, &st.ins, &mut inb);
                if let Some(n) = self.nodes[st.node as usize].as_mut() {
                    if let Node::Delay { l, r, mask, w, .. } = &mut **n {
                        for i in 0..Q {
                            l[(*w + i) & *mask] = inb[0][i];
                            r[(*w + i) & *mask] = inb[1][i];
                        }
                        *w = (*w + Q) & *mask;
                    }
                }
            }
        }
        for k in 0..NIN {
            let mut pk = 0.0f32;
            for i in 0..Q {
                pk = pk.max(cx.io.ins[k][0][i].abs()).max(cx.io.ins[k][1][i].abs());
            }
            peak_store(&meters.inp[k], pk);
        }
        for k in 0..NOUT {
            let mut pk = 0.0f32;
            for c in 0..2 {
                for v in cx.io.outs[k][c].iter_mut() {
                    if !v.is_finite() {
                        *v = 0.0;
                    }
                    pk = pk.max(v.abs());
                }
            }
            peak_store(&meters.out[k], pk);
        }
        self.frame += Q as u64;
        meters.frames.store(self.frame, Ordering::Relaxed);
    }
}

/// Adapts the fixed quantum to whatever block size the device asks for. When the device block is a multiple of `Q`
/// no latency is added; otherwise the inputs are delayed by less than one quantum.
pub struct Renderer {
    pub graph: Graph,
    io: Io,
    have: usize,             // rendered frames not yet delivered (the tail of io.outs)
    inq: [[Vec<f32>; 2]; NIN], // input frames waiting for the next quantum
    inq_len: usize,
    primed: bool,
}
impl Renderer {
    pub fn new(graph: Graph) -> Renderer {
        let mk = || [Vec::with_capacity(16384), Vec::with_capacity(16384)];
        Renderer { graph, io: Io::new(), have: 0, inq: [mk(), mk(), mk()], inq_len: 0, primed: false }
    }
    pub fn reset_io(&mut self) {
        self.have = 0;
        self.inq_len = 0;
        self.primed = false;
        for b in self.inq.iter_mut() {
            b[0].clear();
            b[1].clear();
        }
    }
    /// `ins[k][c]` / `outs[k][c]` are planar buffers of `n` frames.
    pub fn render(&mut self, ins: &[[&[f32]; 2]; NIN], outs: &mut [[&mut [f32]; 2]; NOUT], n: usize) {
        if !self.primed {
            self.primed = true;
            if n % Q != 0 {
                for b in self.inq.iter_mut() {
                    b[0].resize(Q - 1, 0.0);
                    b[1].resize(Q - 1, 0.0);
                }
                self.inq_len = Q - 1;
            }
        }
        if self.inq_len + n > 16384 {
            self.reset_io();
            self.primed = true;
        }
        for k in 0..NIN {
            for c in 0..2 {
                self.inq[k][c].extend_from_slice(&ins[k][c][..n]);
            }
        }
        self.inq_len += n;
        let mut done = 0;
        let mut used = 0; // input frames consumed
        while done < n {
            if self.have == 0 {
                let avail = self.inq_len - used;
                for k in 0..NIN {
                    for c in 0..2 {
                        let src = &self.inq[k][c][used..used + avail.min(Q)];
                        self.io.ins[k][c][..src.len()].copy_from_slice(src);
                        for v in self.io.ins[k][c][src.len()..].iter_mut() {
                            *v = 0.0;
                        }
                    }
                }
                used += avail.min(Q);
                self.graph.quantum(&mut self.io);
                self.have = Q;
            }
            let take = self.have.min(n - done);
            let from = Q - self.have;
            for k in 0..NOUT {
                for c in 0..2 {
                    outs[k][c][done..done + take].copy_from_slice(&self.io.outs[k][c][from..from + take]);
                }
            }
            self.have -= take;
            done += take;
        }
        for k in 0..NIN {
            for c in 0..2 {
                self.inq[k][c].drain(..used);
            }
        }
        self.inq_len -= used;
    }
}
