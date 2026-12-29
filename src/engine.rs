//! Control side of the audio graph: receives the description of the signal path from the control surface (JSON
//! batches), keeps the topology, allocates nodes, computes the processing order and hands everything to the audio
//! thread through a lock-free queue.
use super::dsp::FType;
use super::graph::*;
use super::ring::{Ring, Spsc};
use super::track::Track;
use serde_json::{json, Value};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::Arc;

#[derive(Clone, Copy, PartialEq)]
struct Conn {
    src: u32,
    dst: u32,
    pidx: i8, // -1 = audio input, else the parameter index
    port: i8, // output index of the source (channel of a splitter)
}
#[derive(Clone)]
struct Info {
    kind: String,
    id: u32,
}

pub struct Control {
    cmds: Arc<Spsc<Cmd>>,
    garbage: Arc<Spsc<Garbage>>,
    pub meters: Arc<Meters>,
    pub rec: Arc<RecShared>,
    pub sr: f32,
    ids: HashMap<u32, u32>,
    free: Vec<u32>,
    info: Vec<Option<Info>>,
    conns: Vec<Conn>,
    pub tracks: HashMap<u32, Arc<Track>>,
    next_track: u32,
    pub analysed: u32, // 12.4: files that were analysed (BPM, waveform), not only decoded
    pub errors: Vec<String>,
}

pub fn new_engine(sr: f32) -> (Control, Renderer) {
    let cmds = Arc::new(Spsc::new(8192));
    let garbage = Arc::new(Spsc::new(8192));
    let meters = Arc::new(Meters::new());
    let rec = Arc::new(RecShared { ring: Ring::new(1 << 21), on: AtomicBool::new(false), lost: AtomicU32::new(0) });
    let graph = Graph::new(sr, cmds.clone(), garbage.clone(), meters.clone());
    let ctl = Control {
        cmds,
        garbage,
        meters,
        rec,
        sr,
        ids: HashMap::new(),
        free: (0..MAXN as u32).rev().collect(),
        info: vec![None; MAXN],
        conns: Vec::new(),
        tracks: HashMap::new(),
        next_track: 1,
        analysed: 0,
        errors: Vec::new(),
    };
    (ctl, Renderer::new(graph))
}

fn f(v: Option<&Value>) -> f64 {
    v.and_then(|x| x.as_f64()).unwrap_or(0.0)
}

impl Control {
    pub fn collect_garbage(&self) {
        while self.garbage.pop().is_some() {}
    }
    fn send(&mut self, c: Cmd) {
        let mut c = c;
        for _ in 0..400 {
            match self.cmds.push(c) {
                Ok(()) => return,
                Err(back) => {
                    c = back;
                    std::thread::sleep(std::time::Duration::from_millis(1));
                }
            }
        }
        self.meters.dropped.fetch_add(1, Ordering::Relaxed);
    }
    /// A new control surface connected: forget the previous graph.
    pub fn reset(&mut self) {
        self.send(Cmd::Reset);
        self.ids.clear();
        self.free = (0..MAXN as u32).rev().collect();
        self.info = vec![None; MAXN];
        self.conns.clear();
        self.tracks.clear();
        self.rec.on.store(false, Ordering::Relaxed);
        self.collect_garbage();
    }
    pub fn add_track(&mut self, mut t: Track) -> Arc<Track> {
        t.id = self.next_track;
        self.next_track += 1;
        let a = Arc::new(t);
        self.tracks.insert(a.id, a.clone());
        a
    }

    /// Applies one batch of graph operations (see ui/engine.js for the vocabulary).
    pub fn batch(&mut self, ops: &[Value]) {
        self.collect_garbage();
        let mut out: Vec<Cmd> = Vec::with_capacity(ops.len() + 1);
        let mut replan = false;
        for op in ops {
            let a = match op.as_array() {
                Some(a) if !a.is_empty() => a,
                _ => continue,
            };
            let id = a.get(1).and_then(|v| v.as_u64()).unwrap_or(u64::MAX) as u32;
            match a[0].as_str().unwrap_or("") {
                "n" => {
                    let kind = a.get(2).and_then(|v| v.as_str()).unwrap_or("");
                    if self.ids.contains_key(&id) {
                        continue;
                    }
                    let slot = match self.free.pop() {
                        Some(s) => s,
                        None => {
                            self.err("слишком много узлов звукового графа".into());
                            continue;
                        }
                    };
                    match Node::create(kind, f(a.get(3)), self.sr, slot as usize, &self.rec) {
                        Some(n) => {
                            self.ids.insert(id, slot);
                            self.info[slot as usize] = Some(Info { kind: kind.to_string(), id });
                            self.meters.an[slot as usize].store(0, Ordering::Relaxed);
                            out.push(Cmd::Add(slot, Box::new(n)));
                            replan = true;
                        }
                        None => {
                            self.free.push(slot);
                            self.err(format!("неизвестный тип узла «{}»", kind));
                        }
                    }
                }
                "d" => {
                    if let Some(slot) = self.ids.remove(&id) {
                        self.info[slot as usize] = None;
                        self.conns.retain(|c| c.src != slot && c.dst != slot);
                        self.free.insert(0, slot); // reuse as late as possible
                        out.push(Cmd::Del(slot));
                        replan = true;
                    }
                }
                "c" => {
                    let dst = a.get(2).and_then(|v| v.as_u64()).unwrap_or(u64::MAX) as u32;
                    if let (Some(&s), Some(&d)) = (self.ids.get(&id), self.ids.get(&dst)) {
                        let pidx = a.get(3).and_then(|v| v.as_i64()).unwrap_or(-1) as i8;
                        let is_split = self.info[s as usize].as_ref().map(|i| i.kind == "split").unwrap_or(false);
                        let port = if is_split { a.get(4).and_then(|v| v.as_i64()).unwrap_or(0).min(1) as i8 } else { -1 };
                        let c = Conn { src: s, dst: d, pidx, port };
                        if !self.conns.contains(&c) {
                            self.conns.push(c);
                            replan = true;
                        }
                    }
                }
                "x" => {
                    if let Some(&s) = self.ids.get(&id) {
                        let before = self.conns.len();
                        match a.get(2).and_then(|v| v.as_u64()).map(|d| self.ids.get(&(d as u32)).copied()) {
                            Some(Some(d)) => self.conns.retain(|c| !(c.src == s && c.dst == d)),
                            Some(None) => {}
                            None => self.conns.retain(|c| c.src != s),
                        }
                        replan |= self.conns.len() != before;
                    }
                }
                "p" => {
                    if let Some(&s) = self.ids.get(&id) {
                        let pi = a.get(2).and_then(|v| v.as_u64()).unwrap_or(99) as u8;
                        let v = f(a.get(4)) as f32;
                        let t = f(a.get(5)) as f32;
                        let op = match a.get(3).and_then(|v| v.as_u64()).unwrap_or(0) {
                            1 => POp::Target(v, t),
                            2 => POp::At(v, t),
                            3 => POp::Lin(v, t),
                            _ => POp::Set(v),
                        };
                        out.push(Cmd::Param(s, pi, op));
                    }
                }
                "t" => {
                    let s = match self.ids.get(&id) {
                        Some(&s) => s,
                        None => continue,
                    };
                    let kind = self.info[s as usize].as_ref().map(|i| i.kind.clone()).unwrap_or_default();
                    let prop = match a.get(2).and_then(|v| v.as_str()).unwrap_or("") {
                        "type" => {
                            let name = a.get(3).and_then(|v| v.as_str()).unwrap_or("");
                            if kind == "osc" {
                                Some(Prop::OscType(match name {
                                    "square" => 1,
                                    "sawtooth" => 2,
                                    "triangle" => 3,
                                    _ => 0,
                                }))
                            } else {
                                FType::parse(name).map(Prop::FilterType)
                            }
                        }
                        "curve" => Some(Prop::Curve(a.get(3).and_then(|v| v.as_array()).map(|arr| arr.iter().map(|x| x.as_f64().unwrap_or(0.0) as f32).collect::<Vec<f32>>().into_boxed_slice()))),
                        "buf" => {
                            let tr = a.get(3).and_then(|v| v.as_u64()).and_then(|t| self.tracks.get(&(t as u32)).cloned());
                            Some(Prop::Buffer(tr, a.get(4).and_then(|v| v.as_bool()).unwrap_or(false)))
                        }
                        "loop" => Some(Prop::Loop(a.get(3).and_then(|v| v.as_bool()).unwrap_or(false), f(a.get(4)), f(a.get(5)))),
                        "start" => Some(Prop::Start(f(a.get(3)) as f32, f(a.get(4)))),
                        "stop" => Some(Prop::Stop(f(a.get(3)) as f32)),
                        "len" => Some(Prop::RevLen(f(a.get(3)) as f32)),
                        _ => None,
                    };
                    if let Some(p) = prop {
                        out.push(Cmd::Prop(s, p));
                    }
                }
                _ => {}
            }
        }
        if replan {
            out.push(Cmd::Plan(Box::new(self.plan())));
        }
        if !out.is_empty() {
            self.send(Cmd::Batch(out));
        }
    }
    fn err(&mut self, m: String) {
        if self.errors.len() < 20 {
            self.errors.push(m);
        }
    }

    /// Processing order: only nodes that reach a sink, sources first; a feedback loop is cut at one of its delays.
    fn plan(&self) -> Plan {
        let n = MAXN;
        let kind = |i: usize| self.info[i].as_ref().map(|x| x.kind.as_str()).unwrap_or("");
        let mut live = vec![false; n];
        let mut stack: Vec<usize> = (0..n).filter(|&i| matches!(kind(i), "out" | "dest" | "rec" | "an")).collect();
        for &i in &stack {
            live[i] = true;
        }
        while let Some(i) = stack.pop() {
            for c in self.conns.iter().filter(|c| c.dst as usize == i) {
                let s = c.src as usize;
                if !live[s] && self.info[s].is_some() {
                    live[s] = true;
                    stack.push(s);
                }
            }
        }
        let mut deps: Vec<Vec<usize>> = vec![Vec::new(); n];
        for c in &self.conns {
            let (s, d) = (c.src as usize, c.dst as usize);
            if live[s] && live[d] && !deps[d].contains(&s) {
                deps[d].push(s);
            }
        }
        let mut left: Vec<usize> = (0..n).filter(|&i| live[i]).collect();
        let mut done = vec![false; n];
        let mut cyclic = vec![false; n];
        let mut order: Vec<usize> = Vec::with_capacity(left.len());
        while !left.is_empty() {
            let before = order.len();
            left.retain(|&i| {
                if cyclic[i] || deps[i].iter().all(|&d| done[d]) {
                    done[i] = true;
                    order.push(i);
                    false
                } else {
                    true
                }
            });
            if order.len() > before {
                continue;
            }
            // stuck: there is a cycle among the nodes that are left
            let on_cycle = |start: usize| -> bool {
                let mut seen = vec![false; n];
                let mut st: Vec<usize> = deps[start].iter().copied().filter(|&d| !done[d]).collect();
                while let Some(x) = st.pop() {
                    if x == start {
                        return true;
                    }
                    if !seen[x] {
                        seen[x] = true;
                        st.extend(deps[x].iter().copied().filter(|&d| !done[d]));
                    }
                }
                false
            };
            let pick = left.iter().copied().find(|&i| kind(i) == "delay" && on_cycle(i)).or_else(|| left.iter().copied().find(|&i| on_cycle(i))).unwrap_or(left[0]);
            cyclic[pick] = true; // for a node that is not a delay this only forces the order
        }
        let steps = order
            .into_iter()
            .map(|i| Step {
                node: i as u32,
                ins: self.conns.iter().filter(|c| c.dst as usize == i && c.pidx < 0 && live[c.src as usize]).map(|c| (c.src, c.port)).collect(),
                pins: self.conns.iter().filter(|c| c.dst as usize == i && c.pidx >= 0 && live[c.src as usize]).map(|c| (c.pidx as u8, c.src, c.port)).collect(),
                cyclic: cyclic[i] && kind(i) == "delay",
            })
            .collect();
        Plan { steps }
    }

    /// Meter values for the control surface.
    pub fn meters_json(&self) -> Value {
        let an: Vec<Value> = self
            .info
            .iter()
            .enumerate()
            .filter_map(|(slot, i)| match i {
                Some(i) if i.kind == "an" || i.kind == "limiter" => Some(json!([i.id, peak_take(&self.meters.an[slot])])),
                _ => None,
            })
            .collect();
        json!({
            "t": "m", "an": an,
            "in": self.meters.inp.iter().map(peak_take).collect::<Vec<f32>>(),
            "out": self.meters.out.iter().map(peak_take).collect::<Vec<f32>>(),
            "load": self.meters.load.swap(0, Ordering::Relaxed) as f64 / 1000.0,
            "xr": self.meters.xruns.load(Ordering::Relaxed),
            "slips": self.meters.aux_slips.load(Ordering::Relaxed),
            "faults": self.meters.faults.load(Ordering::Relaxed),
            "auxMs": self.meters.aux_fill.iter().take(NOUT + NIN).map(|a| a.load(Ordering::Relaxed) as f64 / 1000.0).collect::<Vec<f64>>(),
            "lost": self.meters.dropped.load(Ordering::Relaxed),
            "fr": self.meters.frames.load(Ordering::Relaxed),
            "nodes": self.ids.len(),
            // 12.4: decoded sound held for the control surface (two channels of f32 per frame)
            "tracks": self.tracks.len(),
            "trackMb": self.tracks.values().map(|t| t.frames as f64 * 8.0).sum::<f64>() / 1048576.0,
            "analysed": self.analysed,
        })
    }
}
