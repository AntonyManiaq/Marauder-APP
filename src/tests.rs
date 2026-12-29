//! Host-side tests of the platform-independent part: the graph, parameters, players and the planner.
use super::engine::{new_engine, Control};
use super::graph::{Renderer, NIN, NOUT, Q};
use super::track;
use serde_json::{json, Value};

struct Rig {
    c: Control,
    r: Renderer,
}
impl Rig {
    fn new(sr: f32) -> Rig {
        let (c, r) = new_engine(sr);
        Rig { c, r }
    }
    fn ops(&mut self, v: Value) {
        self.c.batch(v.as_array().unwrap());
    }
    /// Renders n frames with `inp` on input bus 0; returns out bus 0 (L, R) and out bus 1 (L).
    fn run_io(&mut self, n: usize, block: usize, inp: &[f32]) -> (Vec<f32>, Vec<f32>, Vec<f32>) {
        let (mut l, mut r, mut l2) = (Vec::new(), Vec::new(), Vec::new());
        let mut done = 0;
        while done < n {
            let m = block.min(n - done);
            let z = vec![0.0f32; m];
            let i0: Vec<f32> = (0..m).map(|i| inp.get(done + i).copied().unwrap_or(0.0)).collect();
            let ins: [[&[f32]; 2]; NIN] = [[&i0, &i0], [&z, &z], [&z, &z]];
            let (mut a, mut b, mut c, mut d) = (vec![0.0; m], vec![0.0; m], vec![0.0; m], vec![0.0; m]);
            {
                let mut outs: [[&mut [f32]; 2]; NOUT] = [[&mut a, &mut b], [&mut c, &mut d]];
                self.r.render(&ins, &mut outs, m);
            }
            l.extend(a);
            r.extend(b);
            l2.extend(c);
            done += m;
        }
        (l, r, l2)
    }
    fn run(&mut self, n: usize) -> (Vec<f32>, Vec<f32>) {
        let (l, r, _) = self.run_io(n, Q * 4, &[]);
        (l, r)
    }
}
fn rms(x: &[f32]) -> f32 {
    (x.iter().map(|v| (*v as f64) * (*v as f64)).sum::<f64>() / x.len().max(1) as f64).sqrt() as f32
}
fn peak(x: &[f32]) -> f32 {
    x.iter().fold(0.0f32, |a, v| a.max(v.abs()))
}

#[test]
fn osc_gain_out() {
    let mut g = Rig::new(48000.0);
    g.ops(json!([["n", 1, "osc"], ["n", 2, "gain"], ["n", 3, "out", 0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["p", 1, 0, 0, 1000.0, 0], ["p", 2, 0, 0, 0.5, 0], ["t", 1, "start", 0, 0]]));
    let (l, r) = g.run(4800);
    assert!((peak(&l) - 0.5).abs() < 0.01, "peak {}", peak(&l));
    assert!((rms(&l) - 0.5 / 2f32.sqrt()).abs() < 0.01);
    assert_eq!(l, r);
    // 1 kHz: 100 zero crossings (rising) in 0.1 s
    let cross = l.windows(2).filter(|w| w[0] <= 0.0 && w[1] > 0.0).count();
    assert!((cross as i32 - 100).abs() <= 1, "crossings {}", cross);
}

#[test]
fn unconnected_nodes_are_silent_and_skipped() {
    let mut g = Rig::new(48000.0);
    g.ops(json!([["n", 1, "osc"], ["n", 2, "gain"], ["n", 3, "out", 0], ["c", 1, 2, -1, 0], ["t", 1, "start", 0, 0]]));
    let (l, _) = g.run(1024);
    assert_eq!(peak(&l), 0.0);
    g.ops(json!([["c", 2, 3, -1, 0]]));
    let (l, _) = g.run(1024);
    assert!(peak(&l) > 0.9);
    g.ops(json!([["x", 2]]));
    let (l, _) = g.run(1024);
    assert_eq!(peak(&l[Q * 4..]), 0.0);
}

#[test]
fn param_automation() {
    let mut g = Rig::new(48000.0);
    // constant 1.0 source: an oscillator at 0 Hz with phase 0.25 is not available, so use DC through a shaper curve
    g.ops(json!([["n", 1, "gain"], ["n", 2, "shaper"], ["n", 3, "gain"], ["n", 4, "out", 0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["c", 3, 4, -1, 0], ["t", 2, "curve", [1.0, 1.0]]]));
    let (l, _) = g.run(Q * 4);
    assert!((l[100] - 1.0).abs() < 1e-6);
    // setValueAtTime(0, now) ; linearRamp(1, now + 0.1 s) ; then setTarget
    g.ops(json!([["p", 3, 0, 2, 0.0, 0.0], ["p", 3, 0, 3, 1.0, 0.1]]));
    let (l, _) = g.run(9600);
    assert!(l[0].abs() < 0.01);
    assert!((l[2400] - 0.5).abs() < 0.02, "mid ramp {}", l[2400]);
    assert!((l[4800] - 1.0).abs() < 0.01 && (l[9000] - 1.0).abs() < 1e-6);
    g.ops(json!([["p", 3, 0, 1, 0.0, 0.01]]));
    let (l, _) = g.run(9600);
    let at_tc = l[480]; // one time constant: 1/e
    assert!((at_tc - 0.3679).abs() < 0.02, "target curve {}", at_tc);
    assert!(l[9599].abs() < 1e-4);
    // a gate that closes exactly 1000 frames from now
    g.ops(json!([["p", 3, 0, 0, 1.0, 0], ["p", 3, 0, 2, 0.0, 1000.0 / 48000.0]]));
    let (l, _) = g.run(Q * 32);
    assert_eq!(l[999], 1.0);
    assert_eq!(l[1000], 0.0);
}

#[test]
fn feedback_echo_and_cycle_plan() {
    let sr = 48000.0;
    let mut g = Rig::new(sr);
    // in -> delay(0.01 s) -> out ; delay -> fb(0.5) -> delay   (the same graph as the ECHO effect)
    g.ops(json!([["n", 1, "in", 0], ["n", 2, "delay", 4], ["n", 3, "gain"], ["n", 4, "out", 0], ["p", 2, 0, 0, 0.01, 0], ["p", 3, 0, 0, 0.5, 0],
        ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["c", 3, 2, -1, 0], ["c", 2, 4, -1, 0]]));
    let mut inp = vec![0.0f32; 4800];
    inp[10] = 1.0;
    let (l, _, _) = g.run_io(4800, 256, &inp);
    for (k, want) in [(1usize, 1.0f32), (2, 0.5), (3, 0.25), (4, 0.125)] {
        let i = 10 + k * 480;
        assert!((l[i] - want).abs() < 1e-4, "echo {} = {} (want {})", k, l[i], want);
    }
    assert!(l[10 + 480 + 7].abs() < 1e-6);
    // delay that is not in a loop may be shorter than a quantum
    let mut g = Rig::new(sr);
    g.ops(json!([["n", 1, "in", 0], ["n", 2, "delay", 1], ["n", 4, "out", 0], ["p", 2, 0, 0, 5.0 / 48000.0, 0], ["c", 1, 2, -1, 0], ["c", 2, 4, -1, 0]]));
    let (l, _, _) = g.run_io(1024, 256, &inp);
    assert!((l[15] - 1.0).abs() < 1e-4, "short delay {:?}", &l[8..20]);
}

#[test]
fn block_sizes_do_not_change_the_signal() {
    let sr = 44100.0;
    let build = |g: &mut Rig| g.ops(json!([["n", 1, "in", 0], ["n", 2, "biquad"], ["n", 3, "out", 0], ["t", 2, "type", "lowshelf"], ["p", 2, 0, 0, 180.0, 0], ["p", 2, 2, 0, 6.0, 0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0]]));
    let inp: Vec<f32> = (0..8000).map(|i| ((i as f32) * 0.05).sin() * 0.5 + ((i * 7 % 13) as f32 - 6.0) * 0.01).collect();
    let mut a = Rig::new(sr);
    build(&mut a);
    let (la, _, _) = a.run_io(8000, 256, &inp);
    for block in [64usize, 100, 441, 480, 1000] {
        let mut b = Rig::new(sr);
        build(&mut b);
        let (lb, _, _) = b.run_io(8000, block, &inp);
        let shift = if block % Q == 0 { 0 } else { Q - 1 };
        let err = (0..7000).map(|i| (la[i] - lb[i + shift]).abs()).fold(0.0f32, f32::max);
        assert!(err < 1e-5, "block {} differs by {}", block, err);
    }
}

#[test]
fn eq_matches_web_audio_formulas() {
    let sr = 48000.0f32;
    // steady state gain of filters at given frequencies
    let gain_at = |ftype: &str, f0: f32, q: f32, gdb: f32, f: f32| -> f32 {
        let mut g = Rig::new(sr);
        g.ops(json!([["n", 1, "osc"], ["n", 2, "biquad"], ["n", 3, "out", 0], ["t", 2, "type", ftype], ["p", 2, 0, 0, f0, 0], ["p", 2, 1, 0, q, 0], ["p", 2, 2, 0, gdb, 0], ["p", 1, 0, 0, f, 0],
            ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["t", 1, "start", 0, 0]]));
        let (l, _) = g.run(48000);
        20.0 * (rms(&l[24000..]) * 2f32.sqrt()).log10()
    };
    assert!((gain_at("lowshelf", 180.0, 1.0, 6.0, 30.0) - 6.0).abs() < 0.3);
    assert!((gain_at("lowshelf", 180.0, 1.0, -26.0, 30.0) + 26.0).abs() < 0.8);
    assert!(gain_at("lowshelf", 180.0, 1.0, 6.0, 5000.0).abs() < 0.1);
    assert!((gain_at("peaking", 1000.0, 0.8, 6.0, 1000.0) - 6.0).abs() < 0.1);
    assert!((gain_at("highshelf", 5000.0, 1.0, -26.0, 15000.0) + 26.0).abs() < 0.8);
    assert!(gain_at("lowpass", 1000.0, 0.0, 0.0, 1000.0).abs() < 0.2); // Q of a lowpass is in dB: the gain at the cutoff
    assert!((gain_at("lowpass", 1000.0, 8.0, 0.0, 1000.0) - 8.0).abs() < 0.3);
    assert!(gain_at("lowpass", 1000.0, 0.0, 0.0, 8000.0) < -34.0);
    assert!(gain_at("highpass", 1000.0, 0.0, 0.0, 100.0) < -35.0);
    assert!(gain_at("allpass", 1000.0, 0.7, 0.0, 300.0).abs() < 0.05);
}

#[test]
fn deck_source_plays_track_forward_reverse_and_loops() {
    let sr = 44100.0;
    let mut g = Rig::new(sr);
    let t = g.c.add_track(track::demo(124.0, 55.0, 0, "demo", 8));
    let id = t.id;
    g.ops(json!([["n", 1, "src"], ["n", 2, "out", 0], ["c", 1, 2, -1, 0], ["t", 1, "buf", id, false], ["p", 1, 0, 0, 1.0, 0], ["t", 1, "start", 0, 0.5]]));
    let (l, r) = g.run(8192);
    let off = (0.5 * 44100.0) as usize;
    // after the fade-in and the rate ramp the output follows the file sample by sample (with a tiny constant lag)
    let best = (0..40).map(|lag| (lag, (2000..8000).map(|i| (l[i] - t.ch[0][off + i - lag]).abs()).fold(0.0f32, f32::max))).min_by(|a, b| a.1.partial_cmp(&b.1).unwrap()).unwrap();
    assert!(best.1 < 2e-3, "forward play differs {:?}", best);
    assert!(rms(&r) > 0.01);
    // stop: fades out and goes silent
    g.ops(json!([["t", 1, "stop", 0]]));
    let (l, _) = g.run(1024);
    assert_eq!(peak(&l[512..]), 0.0);
    // reversed buffer: position 0 is the end of the file
    let mut g = Rig::new(sr);
    let t = g.c.add_track(track::demo(124.0, 55.0, 0, "demo", 8));
    g.ops(json!([["n", 1, "src"], ["n", 2, "out", 0], ["c", 1, 2, -1, 0], ["t", 1, "buf", t.id, true], ["p", 1, 0, 0, 1.0, 0], ["t", 1, "start", 0, 1.0]]));
    let (l, _) = g.run(8192);
    let n = t.frames;
    let best = (0..40).map(|lag| (lag, (2000..8000).map(|i| (l[i] - t.ch[0][n - 1 - 44100 - (i - lag)]).abs()).fold(0.0f32, f32::max))).min_by(|a, b| a.1.partial_cmp(&b.1).unwrap()).unwrap();
    assert!(best.1 < 2e-3, "reverse play differs {:?}", best);
    // loop of 0.25 s: the signal repeats with that period
    let mut g = Rig::new(sr);
    let t = g.c.add_track(track::demo(124.0, 55.0, 0, "demo", 8));
    g.ops(json!([["n", 1, "src"], ["n", 2, "out", 0], ["c", 1, 2, -1, 0], ["t", 1, "buf", t.id, false], ["t", 1, "loop", true, 1.0, 1.25], ["p", 1, 0, 0, 1.0, 0], ["t", 1, "start", 0, 1.0]]));
    let (l, _) = g.run(44100);
    let p = 11025;
    let err = (12000..30000).map(|i| (l[i] - l[i + p]).abs()).fold(0.0f32, f32::max);
    assert!(err < 1e-4, "loop is not periodic: {}", err);
    // pitch: +8 % plays 8 % more of the file
    let mut g = Rig::new(sr);
    let t = g.c.add_track(track::demo(124.0, 55.0, 0, "demo", 8));
    g.ops(json!([["n", 1, "src"], ["n", 2, "out", 0], ["n", 3, "an"], ["c", 1, 2, -1, 0], ["c", 1, 3, -1, 0], ["t", 1, "buf", t.id, false], ["p", 1, 0, 0, 1.08, 0], ["t", 1, "start", 0, 0.0]]));
    let (l, _) = g.run(44100);
    // kick drum period at 124 BPM is 21339 samples; at +8 % it is 19758
    let env: Vec<f32> = l.chunks(64).map(|c| peak(c)).collect();
    let k1 = (0..200).max_by(|a, b| env[*a].partial_cmp(&env[*b]).unwrap()).unwrap();
    let k2 = (250..450).max_by(|a, b| env[*a].partial_cmp(&env[*b]).unwrap()).unwrap();
    let period = (k2 - k1) as f32 * 64.0;
    assert!((period - 19758.0).abs() < 400.0, "kick period {}", period);
    let m = g.c.meters_json();
    assert!(m["an"][0][1].as_f64().unwrap() > 0.3, "analyser meter {}", m);
}

#[test]
fn splitter_shaper_pan_and_lfo_modulation() {
    let sr = 48000.0;
    let mut g = Rig::new(sr);
    // DC 1.0 -> panner fully left: right channel silent; splitter port 1 -> out 1
    g.ops(json!([["n", 1, "gain"], ["n", 2, "shaper"], ["t", 2, "curve", [1.0, 1.0]], ["n", 3, "pan"], ["n", 4, "out", 0], ["n", 5, "split"], ["n", 6, "out", 1],
        ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["c", 3, 4, -1, 0], ["c", 3, 5, -1, 0], ["c", 5, 6, -1, 1], ["p", 3, 0, 0, -1.0, 0]]));
    let (l, r, l2) = g.run_io(1024, 256, &[]);
    assert!((l[900] - 2.0).abs() < 1e-4 && r[900].abs() < 1e-4, "pan left {} {}", l[900], r[900]);
    assert!(l2[900].abs() < 1e-4);
    // TRANS effect: square LFO 10 Hz * 0.5 on a gain of 0.5 -> gate between 0 and 1
    let mut g = Rig::new(sr);
    g.ops(json!([["n", 1, "gain"], ["n", 2, "shaper"], ["t", 2, "curve", [1.0, 1.0]], ["n", 3, "gain"], ["n", 4, "out", 0], ["n", 5, "osc"], ["n", 6, "gain"],
        ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["c", 3, 4, -1, 0], ["t", 5, "type", "square"], ["p", 5, 0, 0, 10.0, 0], ["p", 6, 0, 0, 0.5, 0], ["p", 3, 0, 0, 0.5, 0],
        ["c", 5, 6, -1, 0], ["c", 6, 3, 0, 0], ["t", 5, "start", 0, 0]]));
    let (l, _) = g.run(9600);
    assert!((l[1200] - 1.0).abs() < 1e-4 && l[3600].abs() < 1e-4, "gate {} {}", l[1200], l[3600]);
    // crush curve (2 bits): output takes only the quantised values
    let mut g = Rig::new(sr);
    let steps = 4.0f32;
    let curve: Vec<f32> = (0..2048).map(|i| ((i as f32 / 2047.0 * 2.0 - 1.0) * steps / 2.0).round() / (steps / 2.0)).collect();
    g.ops(json!([["n", 1, "osc"], ["n", 2, "shaper"], ["n", 3, "out", 0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["p", 1, 0, 0, 100.0, 0], ["t", 1, "start", 0, 0], ["t", 2, "curve", curve]]));
    let (l, _) = g.run(4800);
    let off_grid = l.iter().filter(|v| ((**v * 2.0) - (**v * 2.0).round()).abs() > 0.02).count();
    assert!(off_grid < 60, "values between the steps: {}", off_grid);
}

#[test]
fn reverb_level_and_decay() {
    let sr = 44100.0;
    let mut g = Rig::new(sr);
    g.ops(json!([["n", 1, "in", 0], ["n", 2, "reverb"], ["n", 3, "out", 0], ["t", 2, "len", 2.0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0]]));
    let mut seed = 12345u32;
    let n = 44100 * 6;
    let noise: Vec<f32> = (0..n).map(|i| if i < 44100 * 3 { seed = seed.wrapping_mul(1664525).wrapping_add(1013904223); (seed >> 8) as f32 / 8388608.0 - 1.0 } else { 0.0 }).collect();
    let (l, r, _) = g.run_io(n, 256, &noise);
    let g_in = rms(&noise[44100..44100 * 3]);
    let g_out = rms(&l[44100 * 2..44100 * 3]);
    let want = 0.00125 * (2.0f32 * 44100.0).sqrt(); // normalised ConvolverNode with a 2 s noise impulse
    let db = 20.0 * (g_out / g_in / want).log10();
    assert!(db.abs() < 3.0, "reverb level is {:.1} dB away from the convolver", db);
    // tail: after 2 s it is at least 50 dB down
    let tail = rms(&l[44100 * 5..44100 * 5 + 8000]);
    assert!(20.0 * (tail / g_out).log10() < -50.0, "tail {:.1} dB", 20.0 * (tail / g_out).log10());
    assert!(l[60000] != r[60000]);
}

#[test]
fn sample_rate_change_and_reset() {
    let mut g = Rig::new(48000.0);
    g.ops(json!([["n", 1, "osc"], ["n", 2, "out", 0], ["c", 1, 2, -1, 0], ["p", 1, 0, 0, 1000.0, 0], ["t", 1, "start", 0, 0]]));
    g.run(960);
    g.r.graph.set_sr(96000.0);
    let (l, _) = g.run(9600);
    let cross = l.windows(2).filter(|w| w[0] <= 0.0 && w[1] > 0.0).count();
    assert!((cross as i32 - 100).abs() <= 1, "1 kHz at 96 kHz: {} cycles in 0.1 s", cross);
    g.c.reset();
    let (l, _) = g.run(1024);
    assert_eq!(peak(&l[256..]), 0.0);
    // ids can be reused after a reset
    g.ops(json!([["n", 1, "osc"], ["n", 2, "out", 0], ["c", 1, 2, -1, 0], ["t", 1, "start", 0, 0]]));
    let (l, _) = g.run(1024);
    assert!(peak(&l) > 0.9);
}

#[test]
fn bpm_and_cue_of_demo_tracks() {
    for bpm in [124.0, 128.0] {
        let t = track::demo(bpm, 55.0, 1, "d", 64);
        let got = track::detect_bpm(&t);
        assert!((got - bpm).abs() < 0.6, "bpm {} detected as {}", bpm, got);
        assert!(track::first_sound(&t) < 0.05);
        assert_eq!(track::peaks(&t, 560).len(), 560);
    }
}

#[test]
fn wav_roundtrip_through_decoder() {
    let dir = std::env::temp_dir().join("djm800-test");
    let _ = std::fs::create_dir_all(&dir);
    let p = dir.join("t.wav");
    let sr = 44100u32;
    let data: Vec<f32> = (0..sr as usize * 2).map(|i| if i % 2 == 0 { ((i / 2) as f32 * 0.05).sin() * 0.5 } else { ((i / 2) as f32 * 0.021).sin() * 0.25 }).collect();
    let mut w = super::rec::WavWriter::create(&p, 2, sr, 24).unwrap();
    w.write(&data).unwrap();
    w.finish().unwrap();
    let bytes = std::fs::read(&p).unwrap();
    assert_eq!(bytes.len(), 44 + data.len() * 3);
    let t = track::decode(bytes, "t.wav", 7).unwrap();
    assert_eq!(t.frames, sr as usize);
    assert_eq!(t.sr, 44100.0);
    assert!((t.ch[0][1000] - data[2000]).abs() < 1e-5 && (t.ch[1][1000] - data[2001]).abs() < 1e-5);
    assert_eq!(t.name, "t");
    assert!(track::decode(vec![1, 2, 3, 4, 5, 6, 7, 8], "x.mp3", 1).is_err());
}

#[test]
fn master_limiter_holds_the_ceiling_without_touching_quiet_sound() {
    let mut r = Rig::new(48000.0);
    // 220 Hz sine at amplitude 2.0 (+6 dB over full scale) -> limiter -> output 1
    r.ops(json!([["n", 1, "osc", 0], ["n", 2, "gain", 0], ["n", 3, "limiter", 0], ["n", 4, "out", 0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["c", 3, 4, -1, 0],
        ["p", 1, 0, 0, 220.0, 0], ["p", 2, 0, 0, 2.0, 0], ["t", 1, "start", 0]]));
    let (l, _) = r.run(48000);
    let c = 0.966f32;
    assert!(peak(&l) <= c + 1e-6, "peak {} over the ceiling", peak(&l));
    assert!(peak(&l[24000..]) > c * 0.97, "limited signal should sit just under the ceiling: {}", peak(&l[24000..]));
    // the result is a scaled sine, not a clipped one: almost no samples sit on the ceiling itself
    // (a hard clipper would hold about 16000 of these 24000 samples at the ceiling; a clean sine top has 1 to 3 per peak)
    let flat = l[24000..].iter().filter(|x| x.abs() > c - 1e-4).count();
    assert!(flat < 800, "{} samples clipped at the ceiling", flat);
    // quiet signal: unchanged apart from the 1.5 ms look-ahead delay (72 frames at 48 kHz)
    r.ops(json!([["p", 2, 0, 0, 0.5, 0]]));
    let _ = r.run(48000); // let the gain release
    let (q, _) = r.run(9600);
    assert!((peak(&q) - 0.5).abs() < 0.003, "quiet peak {}", peak(&q));
    // off: straight through, the overload passes
    r.ops(json!([["p", 3, 0, 0, 0.0, 0], ["p", 2, 0, 0, 2.0, 0]]));
    let _ = r.run(4800);
    let (o, _) = r.run(9600);
    assert!(peak(&o) > 1.95, "bypassed peak {}", peak(&o));
    // a lower ceiling is respected as well
    r.ops(json!([["p", 3, 0, 0, 1.0, 0], ["p", 3, 1, 0, 0.5, 0]]));
    let _ = r.run(4800);
    let (h, _) = r.run(9600);
    assert!(peak(&h) <= 0.5 + 1e-6 && peak(&h) > 0.48, "ceiling 0.5 -> {}", peak(&h));
}

#[test]
fn master_limiter_delays_by_its_look_ahead_only() {
    // the same quiet 100 Hz sine through the limiter switched on and switched off: "on" is "off" delayed by 72 frames (1.5 ms)
    let mk = |on: f64| {
        let mut r = Rig::new(48000.0);
        r.ops(json!([["n", 1, "osc", 0], ["n", 2, "gain", 0], ["n", 3, "limiter", 0], ["n", 4, "out", 0], ["c", 1, 2, -1, 0], ["c", 2, 3, -1, 0], ["c", 3, 4, -1, 0],
            ["p", 1, 0, 0, 100.0, 0], ["p", 2, 0, 0, 0.5, 0], ["p", 3, 0, 0, on, 0], ["t", 1, "start", 0]]));
        r.run(9600).0
    };
    let (a, b) = (mk(1.0), mk(0.0));
    let err = |k: usize| (2000..8000).map(|i| (a[i + k] - b[i]).abs()).fold(0.0f32, f32::max);
    assert!(err(72) < 1e-4, "difference at a delay of 72 frames: {}", err(72));
    assert!(err(71) > 1e-3 && err(73) > 1e-3, "the delay is not exactly 72 frames: {} / {}", err(71), err(73));
}

/* ------------------------------------------------------------------ network MIDI and mDNS (net.rs) */

#[test]
fn rtp_midi_command_section() {
    use super::net::parse_midi_section as p;
    // one note-on, short header, no delta time
    assert_eq!(p(&[0x03, 0x90, 60, 100]), vec![vec![0x90, 60, 100]]);
    // Z flag: the first command has a delta time too; second command with running status after a two-byte delta time
    assert_eq!(p(&[0x20 | 9, 0x00, 0xB0, 7, 100, 0x81, 0x10, 8, 50, 0xFF]), vec![vec![0xB0, 7, 100], vec![0xB0, 8, 50]]);
    // long header (B flag, 12-bit length), journal after the list is not read
    assert_eq!(p(&[0x80 | 0x40, 7, 0x90, 1, 2, 0x00, 0x80, 1, 0, 0xAA, 0xBB]), vec![vec![0x90, 1, 2], vec![0x80, 1, 0]]);
    // real-time byte between two commands keeps the running status; program change has one data byte
    assert_eq!(p(&[0x0B, 0x90, 1, 2, 0x00, 0xF8, 0x00, 3, 4, 0x00, 0xC1, 9]), vec![vec![0x90, 1, 2], vec![0xF8], vec![0x90, 3, 4], vec![0xC1, 9]]);
    // SysEx is skipped, the command after it is read; pitch bend
    assert_eq!(p(&[0x0A, 0xF0, 1, 2, 3, 0xF7, 0x00, 0xE2, 0x00, 0x40, 0x00]), vec![vec![0xE2, 0x00, 0x40]]);
    // broken input never panics and yields what was complete
    assert_eq!(p(&[0x0F, 0x90, 60]), Vec::<Vec<u8>>::new());
    assert_eq!(p(&[0x03, 60, 100, 1]), Vec::<Vec<u8>>::new());
    assert_eq!(p(&[]), Vec::<Vec<u8>>::new());
    assert_eq!(p(&[0x85]), Vec::<Vec<u8>>::new());
    for n in 0..=255u8 {
        let _ = p(&[n, n, n ^ 0x55, n.wrapping_mul(7), 0x90, n, n]);
    }
}

#[test]
fn mdns_question_and_answer() {
    use super::net::{dns_read_name, mdns_answer, mdns_wanted};
    let q = |name: &[&str]| {
        let mut b = vec![0x12, 0x34, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0];
        for l in name {
            b.push(l.len() as u8);
            b.extend_from_slice(l.as_bytes());
        }
        b.extend_from_slice(&[0, 0, 12, 0, 1]);
        b
    };
    assert_eq!(mdns_wanted(&q(&["_apple-midi", "_udp", "local"]), "DJM800 Studio", "djm800-abc"), Some(false));
    assert_eq!(mdns_wanted(&q(&["_Apple-MIDI", "_UDP", "LOCAL"]), "DJM800 Studio", "djm800-abc"), Some(false));
    assert_eq!(mdns_wanted(&q(&["djm800 studio", "_apple-midi", "_udp", "local"]), "DJM800 Studio", "djm800-abc"), Some(false));
    assert_eq!(mdns_wanted(&q(&["djm800-abc", "local"]), "DJM800 Studio", "djm800-abc"), Some(false));
    assert_eq!(mdns_wanted(&q(&["_services", "_dns-sd", "_udp", "local"]), "DJM800 Studio", "djm800-abc"), Some(true));
    assert_eq!(mdns_wanted(&q(&["_http", "_tcp", "local"]), "DJM800 Studio", "djm800-abc"), None);
    let mut resp = q(&["_apple-midi", "_udp", "local"]);
    resp[2] = 0x84; // a response is not a question
    assert_eq!(mdns_wanted(&resp, "x", "y"), None);
    // a question whose name is a compression pointer to an earlier name
    let mut two = q(&["_apple-midi", "_udp", "local"]);
    two[5] = 2;
    two.extend_from_slice(&[0xC0, 12, 0, 33, 0, 1]);
    assert_eq!(dns_read_name(&two, two.len() - 6), Some(("_apple-midi._udp.local".to_string(), two.len() - 4)));
    // a pointer loop ends
    assert_eq!(dns_read_name(&[0xC0, 0], 0), None);
    let a = mdns_answer(7, "DJM800 Studio", "djm800-abc", 5004, std::net::Ipv4Addr::new(192, 168, 1, 20), 4500, false);
    assert_eq!(&a[..8], &[0, 7, 0x84, 0, 0, 0, 0, 5]);
    // walk the five records: names, types, and the port in the SRV record
    let mut pos = 12;
    let mut seen = Vec::new();
    for _ in 0..5 {
        let (name, p) = dns_read_name(&a, pos).unwrap();
        let ty = u16::from_be_bytes([a[p], a[p + 1]]);
        let len = u16::from_be_bytes([a[p + 8], a[p + 9]]) as usize;
        let data = &a[p + 10..p + 10 + len];
        if ty == 33 {
            assert_eq!(u16::from_be_bytes([data[4], data[5]]), 5004);
            assert_eq!(dns_read_name(data, 6).unwrap().0, "djm800-abc.local");
        }
        if ty == 1 {
            assert_eq!(data, &[192, 168, 1, 20]);
        }
        seen.push((name, ty));
        pos = p + 10 + len;
    }
    assert_eq!(pos, a.len());
    assert_eq!(seen[1], ("_apple-midi._udp.local".to_string(), 12));
    assert_eq!(seen[2], ("djm800 studio._apple-midi._udp.local".to_string(), 33));
    assert_eq!(seen[4], ("djm800-abc.local".to_string(), 1));
    assert_eq!(mdns_answer(0, "a", "b", 1, std::net::Ipv4Addr::LOCALHOST, 4500, true)[7], 1);
}
