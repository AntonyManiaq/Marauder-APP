package djm;

import djm.EN.N;
import djm.EN.P;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * The rig itself: audio graph (built in the engine), two CDJ decks, the DJM-800 mixer, Sound Color FX, Beat FX,
 * the track library. No Swing here except the event-thread timers; the screen (Rig) reads this state when it paints.
 */
final class App {
    private App() {}
    static final String VERSION = "15.3.0-browser-alpha.1";
    /** macOS (property djm.os: the tests set it to see the macOS texts and folders on another system) */
    static final boolean MAC = System.getProperty("djm.os", System.getProperty("os.name", "")).toLowerCase().contains("mac");
    static final boolean WIN = System.getProperty("djm.os", System.getProperty("os.name", "")).toLowerCase().contains("win");

    /* ================= utils ================= */
    static final List<String> logLines = new ArrayList<>();
    static Consumer<String> logSink;
    static void log(String m) {
        logLines.add(m);
        while (logLines.size() > 400) logLines.remove(0);
        if (logSink != null) logSink.accept(m);
    }
    static double clamp(double v, double a, double b) { return Math.max(a, Math.min(b, v)); }
    static double clamp01(double v) { return clamp(v, 0, 1); }
    static String fmt(double s) {
        if (!Double.isFinite(s) || s < 0) s = 0;
        return String.format("%02d:%02d", (int) (s / 60), (int) (s % 60));
    }
    static String f1(double v) { return String.format(java.util.Locale.ROOT, "%.1f", v); }
    static String f2(double v) { return String.format(java.util.Locale.ROOT, "%.2f", v); }
    static void safe(Runnable fn, String tag) {
        try { fn.run(); } catch (RuntimeException e) { log("(!) " + tag + ": " + e); }
    }
    static void smooth(P p, double v) { p.target(v, 0.012); }
    static void smooth(P p, double v, double tc) { p.target(v, tc); }

    /* ================= controls registry ================= */
    /** a knob or a fader: value 0..1 */
    static final class Ctl {
        final String key; final double def; final DoubleConsumer fn;
        double v;
        Ctl(String key, double def, DoubleConsumer fn) { this.key = key; this.def = def; this.fn = fn; this.v = def; }
        void set(double x) { set(x, false); }
        void set(double x, boolean silent) { v = clamp01(x); if (fn != null && !silent) safe(() -> fn.accept(v), key); }
    }
    /** a switch or a rotary selector: position 0..n-1 */
    static final class Sw {
        final String key; final int n, def; final IntConsumer fn;
        int v;
        Sw(String key, int n, int def, IntConsumer fn) { this.key = key; this.n = n; this.def = def; this.fn = fn; this.v = def; }
        void set(int x) { set(x, false); }
        void set(int x, boolean silent) { v = (int) clamp(x, 0, n - 1); if (fn != null && !silent) safe(() -> fn.accept(v), key); }
    }
    /** everything that a MIDI message or a key can drive: type a = knob / fader, b = button, h = hold button, s = selector, j = jog */
    static final class Target {
        String key; char type; Object el;
        DoubleSupplier get; DoubleConsumer set; double def;
        Runnable fire, down, up;
        IntSupplier n; boolean dynN; String[] labels;
        DoubleConsumer turn;
    }
    static final Map<String, Ctl> ctl = new LinkedHashMap<>();
    static final Map<String, Sw> sws = new LinkedHashMap<>();
    static final Map<String, Runnable> acts = new LinkedHashMap<>();
    static final Map<String, Target> MT = new LinkedHashMap<>();
    static final List<Runnable> inits = new ArrayList<>();

    static Target regAbs(String key, Object el, DoubleSupplier get, DoubleConsumer set, double def) {
        Target t = new Target(); t.key = key; t.type = 'a'; t.el = el; t.get = get; t.set = set; t.def = def; MT.put(key, t); return t;
    }
    static Target regBtn(String key, Object el, Runnable fire) {
        Target t = new Target(); t.key = key; t.type = 'b'; t.el = el; t.fire = fire; MT.put(key, t); return t;
    }
    static Target regHold(String key, Object el, Runnable down, Runnable up) {
        Target t = new Target(); t.key = key; t.type = 'h'; t.el = el; t.down = down; t.up = up; MT.put(key, t); return t;
    }
    static Target regSel(String key, Object el, IntSupplier n, boolean dynN, String[] labels, DoubleSupplier get, DoubleConsumer set) {
        Target t = new Target(); t.key = key; t.type = 's'; t.el = el; t.n = n; t.dynN = dynN; t.labels = labels; t.get = get; t.set = set; MT.put(key, t); return t;
    }
    static Target regJog(String key, Object el, DoubleConsumer turn) {
        Target t = new Target(); t.key = key; t.type = 'j'; t.el = el; t.turn = turn; MT.put(key, t); return t;
    }

    /* ================= audio graph ================= */
    static final class FxPoint { N inp, out, dry, send, ret; }
    static FxPoint fxPoint() {
        FxPoint p = new FxPoint();
        p.inp = EN.gain(1); p.out = EN.gain(1); p.dry = EN.gain(1); p.send = EN.gain(0); p.ret = EN.gain(0);
        p.inp.connect(p.dry); p.dry.connect(p.out); p.inp.connect(p.send); p.ret.connect(p.out);
        return p;
    }
    static N deckBus, sum, master, bal, lim, split, anL, anR, rec, recMaster, recMic, cueBus, masterCue, hpCue, hpMaster, hpLevel, micIn, micLo, micHi, micSw, micAn;
    static FxPoint mfx, micFx;
    static Deck A, B;
    static Strip X3, X4;
    static Strip[] STRIPS;
    static Deck[] DECKS;

    /** channel strip of the mixer: input -> trim -> EQ -> color -> beat-fx point -> fader -> crossfader assign -> mix, CUE tap */
    static class Strip {
        final String id;
        double detune;
        boolean crushOn;
        N line, trim, eqLow, eqMid, eqHigh, color, crush, fader, xf, an, cueTap;
        FxPoint fx;
        Strip(String id, double fader0) {
            this.id = id;
            line = EN.gain(1); trim = EN.gain(1); line.connect(trim);
            eqLow = EN.biquad("lowshelf", 180); eqMid = EN.biquad("peaking", 1000); eqMid.q.set(.8); eqHigh = EN.biquad("highshelf", 5000);
            color = EN.biquad("allpass", 1000); crush = EN.shaper(); fx = fxPoint(); fader = EN.gain(fader0); xf = EN.gain(1); an = EN.analyser(); cueTap = EN.gain(0);
            trim.connect(eqLow); eqLow.connect(eqMid); eqMid.connect(eqHigh); eqHigh.connect(color); color.connect(crush); crush.connect(fx.inp);
            fx.out.connect(fader); fader.connect(xf); xf.connect(deckBus); fx.out.connect(an); fx.out.connect(cueTap); cueTap.connect(cueBus);
        }
    }
    static final class Track {
        String name; EN.Buf buffer; double bpm; int demo;
        /* 12.4: buffer.id == 0 = the sound is not in the engine now (it is decoded again from `file` when a deck needs it) */
        java.io.File file; long size, mtime, used; boolean stale, missing;
        /* 15.3: id = the name of the track inside the library files (playlists point at it); wave = the place of its
           waveform in the waveform file (-1 = none); added = when it came into the library; line / hay = what is written
           to the library file for this track and the text that the search looks through (both made when needed) */
        long id, added; int wave = -1; String line, hay;
        String tagOf(String k) { return buffer == null ? "" : buffer.tag(k); }
        /** the title of the tags, else the name of the track (the file name) */
        String title() { String v = tagOf("title"); return v.isEmpty() ? name : v; }
        String artist() { return tagOf("artist"); }
        String album() { return tagOf("album"); }
        String genre() { return tagOf("genre"); }
        String ext() { if (file == null) return ""; String n = file.getName(); int i = n.lastIndexOf('.'); return i < 0 ? "" : n.substring(i + 1).toUpperCase(java.util.Locale.ROOT); }
        /** kilobits per second of the file as a whole (size / length) */
        int kbps() { return file == null || buffer == null || buffer.duration <= 0 || size <= 0 ? 0 : (int) Math.round(size * 8 / buffer.duration / 1000); }
        /** "MP3 · 320 kbps" */
        String fmt() {
            if (file == null) return buffer == null ? "" : "демо";
            int k = kbps();
            return k > 0 ? ext() + " · " + k + " kbps" : ext();
        }
        /** "MP3 · 44.1 kHz · stereo · 320 kbps · 9.4 MB" */
        String fmtLong() {
            if (file == null) return "";
            StringBuilder b = new StringBuilder(ext());
            if (buffer != null && buffer.sampleRate > 0) b.append(" · ").append(App.trim(Math.round(buffer.sampleRate / 100) / 10.0)).append(" kHz");
            if (buffer != null && buffer.channels > 0) b.append(" · ").append(buffer.channels == 1 ? "моно" : buffer.channels == 2 ? "стерео" : buffer.channels + " кан.");
            int k = kbps();
            if (k > 0) b.append(" · ").append(k).append(" kbps");
            if (size > 0) b.append(" · ").append(App.trim(Math.round(size / 104857.6) / 10.0)).append(" МБ");
            return b.toString();
        }
        String folder() { if (file == null) return ""; String d = file.getParent(); return d == null ? "" : d; }
        /** 0 ready, 1 the analysis of an older version (no key / loudness), 2 the file changed since the analysis, 3 the file is not found, 4 no file (demo) */
        int statusRank() { return file == null ? 4 : missing ? 3 : stale ? 2 : buffer != null && buffer.an < 2 ? 1 : 0; }
        static final String[] STATUS = {"готов", "нужен анализ", "файл изменён", "файл не найден", "демо"};
        String status() { return STATUS[statusRank()]; }
        /** lower-case text for the search: name, tags, file name, format */
        String hay() {
            if (hay == null) {
                StringBuilder b = new StringBuilder(name == null ? "" : name);
                for (String k : new String[] {"title", "artist", "album", "genre", "year"}) { String v = tagOf(k); if (!v.isEmpty()) b.append('\n').append(v); }
                if (file != null) b.append('\n').append(file.getName());
                hay = b.toString().toLowerCase(java.util.Locale.ROOT);
            }
            return hay;
        }
        /** 12.5: the name from the tags of the file ("Artist — Title") when it has them, else the file name */
        static String nameOf(java.io.File f, EN.Buf b) {
            String title = b.tag("title"), artist = b.tag("artist");
            if (!title.isEmpty()) return artist.isEmpty() ? title : artist + " — " + title;
            return f.getName().replaceFirst("\\.[^.]+$", "");
        }
        /** "8A · Am"; "?" = the analysis is not sure; the key of the tag in brackets when it says something else */
        String keyText() {
            if (buffer == null) return "";
            String tk = buffer.tag("camelot"), s = buffer.camelot.isEmpty() ? "" : buffer.camelot + " · " + buffer.key + (buffer.keyConf < 0.05 ? " ?" : "");
            if (s.isEmpty()) return tk.isEmpty() ? (buffer.an >= 2 || file == null ? "—" : "") : tk + " · " + buffer.tag("key") + " (тег)";
            return tk.isEmpty() || tk.equals(buffer.camelot) ? s : s + "  (тег " + tk + ")";
        }
        String loudText() { return buffer == null || Double.isNaN(buffer.lufs) ? (buffer != null && (buffer.an >= 2 || file == null) ? "—" : "") : String.format(java.util.Locale.ROOT, "%.1f", buffer.lufs).replace('-', '−'); }
        String bpmText() {
            if (buffer == null) return "";
            double tb = buffer.tagBpm();
            String s = bpm > 0 ? App.trim(bpm) : "—";
            return tb > 0 && bpm > 0 && Math.abs(tb - bpm) > 1 ? s + "  (тег " + App.trim(tb) + ")" : s;
        }
        String tip() {
            if (buffer == null) return null;
            StringBuilder s = new StringBuilder("<html>");
            for (String[] kv : new String[][] {{"title", "Название"}, {"artist", "Исполнитель"}, {"album", "Альбом"}, {"genre", "Жанр"}, {"year", "Год"}, {"bpm", "BPM в теге"}, {"keyRaw", "Тональность в теге"}}) {
                String v = buffer.tag(kv[0]);
                if (!v.isEmpty()) s.append(kv[1]).append(": ").append(v.replace("&", "&amp;").replace("<", "&lt;")).append("<br>");
            }
            if (file != null) s.append("Файл: ").append(file.getPath().replace("&", "&amp;").replace("<", "&lt;")).append("<br>");
            if (file != null) s.append("Формат: ").append(fmtLong()).append("<br>");
            if (!Double.isNaN(buffer.lufs)) s.append(String.format(java.util.Locale.ROOT, "Громкость: %.1f LUFS, пик %.1f dBFS<br>", buffer.lufs, buffer.peakDb));
            if (!buffer.camelot.isEmpty()) s.append("Тональность по анализу: ").append(buffer.key).append(" (").append(buffer.camelot).append(")").append(buffer.keyConf < 0.05 ? ", неуверенно" : "");
            return s.length() <= 6 ? null : s.toString();
        }
    }
    static final class Deck extends Strip {
        EN.Buf buffer; Track track, pending; N source; int srcDir = 1;      // pending: the track that is being decoded for this deck
        boolean playing, loopOn, tempoReset, masterTempo, reverse, vinyl = true, cueHold, timeRemain, textMode, recMode, touch, scratchOn;
        double pos, cue, bpm, tempoV, env, brake, startT, scan, bend, bendLast, jogSens = jogSensOf(.5), jogAcc = jogAccOf(1 / 3.0), scratchVel, scratchLast, jogAngle, lastRate = -1;
        double loopIn = Double.NaN, loopOut = Double.NaN;
        final double[] hot = {Double.NaN, Double.NaN, Double.NaN};
        final List<Double> mem = new ArrayList<>();
        int tempoRange = 10, trackNo;
        String name = "";
        float[] peaks; BufferedImage waveImg;
        Deck(String id) { super(id, .8); }
        boolean has() { return buffer != null; }
    }

    static void build() {
        deckBus = EN.gain(1); sum = EN.gain(1); mfx = fxPoint(); master = EN.gain(0.85);
        bal = EN.pan(); lim = EN.limiter();
        split = EN.split(); anL = EN.analyser(); anR = EN.analyser();
        rec = EN.node("rec", null); recMaster = EN.gain(1); recMic = EN.gain(0); recMaster.connect(rec); recMic.connect(rec);
        cueBus = EN.gain(1); masterCue = EN.gain(0); hpCue = EN.gain(.7); hpMaster = EN.gain(.7); hpLevel = EN.gain(.7);
        micIn = EN.gain(.7); micLo = EN.biquad("lowshelf", 200); micHi = EN.biquad("highshelf", 4000); micFx = fxPoint(); micSw = EN.gain(0); micAn = EN.analyser();
        deckBus.connect(sum); sum.connect(mfx.inp); mfx.out.connect(master); master.connect(bal);
        // v12: the master limiter sits after MASTER LEVEL and BALANCE; everything that leaves the mixer as "master"
        // (output, recording, master meters, master in the headphones) is taken after it
        bal.connect(lim);
        lim.connect(recMaster); lim.connect(split); split.connect(anL, 0); split.connect(anR, 1);
        lim.connect(masterCue); masterCue.connect(cueBus); cueBus.connect(hpCue); lim.connect(hpMaster); hpCue.connect(hpLevel); hpMaster.connect(hpLevel);
        micIn.connect(micLo); micLo.connect(micHi); micHi.connect(micFx.inp); micFx.out.connect(micSw); micSw.connect(sum); micFx.out.connect(micAn); micFx.out.connect(recMic);
        A = new Deck("A"); B = new Deck("B");
        X3 = new Strip("CH3", 0); X4 = new Strip("CH4", 0);
        STRIPS = new Strip[] {A, B, X3, X4};
        DECKS = new Deck[] {A, B};
    }

    /* ================= master limiter ================= */
    static boolean limOn = true;
    static double limDb = -0.3, limGr;     // ceiling in dBFS; gain reduction shown on the screen, dB
    static void setLimiter(boolean on) { limOn = on; lim.on.set(on ? 1 : 0); }
    static void setLimCeil(double db) { limDb = clamp(db, -12, 0); lim.ceil.set(Math.pow(10, limDb / 20)); }

    /* ================= deck engine ================= */
    static double effPitch(Deck d) { return d.tempoReset ? 0 : d.tempoV * d.tempoRange; }
    static double rateFactor(Deck d) { return (1 + effPitch(d) / 100) * Math.pow(2, d.detune / 1200); }
    static void killSrc(Deck d) {
        if (d.source != null) { d.source.stop(0); d.source = null; d.lastRate = -1; }
    }
    static void ensureSrc(Deck d, int dir) {
        if (d.source != null && d.srcDir == dir) return;
        killSrc(d);
        double dur = d.buffer.duration;
        N src = EN.src();
        src.setBuffer(d.buffer, dir < 0);
        if (d.loopOn) {
            d.pos = clamp(d.pos, d.loopIn, d.loopOut - 0.002);
            if (dir > 0) src.setLoop(true, d.loopIn, d.loopOut); else src.setLoop(true, dur - d.loopOut, dur - d.loopIn);
        }
        double off = clamp(dir > 0 ? d.pos : dur - d.pos, 0, Math.max(0, dur - 0.002));
        src.rate.set(0);
        src.connect(d.line);
        src.start(off);
        d.source = src; d.srcDir = dir; d.lastRate = 0;
    }
    static double signedRate(Deck d) {
        if (d.scratchOn) return d.scratchVel;
        if (d.scan != 0) return d.scan * 6;
        return rateFactor(d) * (d.reverse ? -1 : 1) * d.env + (d.playing ? d.bend : 0);
    }
    /* ---- jog wheel, pitch bend (12.3): two settings per deck, the knobs JOG SENS and JOG ACCEL -------------------
     * vel is the speed of the wheel, 1 = 33 1/3 turns per minute (one turn in 1.8 s).
     *   bend = jogSens * vel * (1 + jogAcc * |vel|), at most +-60 % of the speed of the track
     * jogSens: how much a slow movement changes the speed (1 % ... 40 % per unit of wheel speed).
     * jogAcc:  how much faster than the wheel the bend grows (0 = in proportion ... 3): a low sensitivity for fine
     *          corrections still gives a strong push when the wheel is spun fast.
     * Up to 12.2 there was one knob (JOG ADJUST) and bend = 0.38 * vel: SENS fully right with ACCEL fully left is that. */
    static double jogSensOf(double knob) { return 0.01 * Math.pow(40, clamp01(knob)); }
    static double jogAccOf(double knob) { return 3 * clamp01(knob); }
    static double jogCurve(Deck d, double vel) { double a = Math.abs(vel); return clamp(Math.signum(vel) * d.jogSens * a * (1 + d.jogAcc * a), -0.6, 0.6); }
    /** one movement of the wheel while the deck plays; movements that follow each other closely are averaged, so the
     *  speed of the track does not jump with the uneven timing of mouse and MIDI events */
    static void jogBend(Deck d, double vel) {
        double now = EN.nowMs(), t = jogCurve(d, vel);
        d.bend = now - d.bendLast < 90 ? d.bend * 0.5 + t * 0.5 : t;
        d.bendLast = now;
    }
    /* the two jog settings are kept between starts (settings file, key "jog"); every other knob starts at its default as before */
    static boolean jogReady;
    static final String[] JOG_KEYS = {"jogAdjA", "jogAccA", "jogAdjB", "jogAccB"};
    static void jogSave() {
        if (!jogReady) return;
        Map<String, Object> m = new LinkedHashMap<>();
        for (String k : JOG_KEYS) m.put(k, ctl.get(k).v);
        Store.set("jog", m);
    }
    static void jogLoad() {
        Map<String, Object> m = Json.obj(Store.get("jog"));
        if (m != null) for (String k : JOG_KEYS) if (m.get(k) instanceof Number) ctl.get(k).set(clamp01(Json.num(m.get(k), 0)));
        jogReady = true;
    }
    static void stopDeck(Deck d) { d.playing = false; d.env = 0; d.cueHold = false; killSrc(d); }
    private static void setRate(Deck d, double r) { if (Math.abs(r - d.lastRate) > 1e-9) { d.lastRate = r; d.source.rate.set(r); } }
    static void tickDeck(Deck d, double dt) {
        if (d.buffer == null) return;
        double target = d.playing ? 1 : 0;
        if (d.env < target) { double ts = d.vinyl ? d.startT : 0; d.env = ts < 0.03 ? 1 : Math.min(1, d.env + dt / ts); }
        else if (d.env > target) { double tb = d.vinyl ? d.brake : 0; d.env = tb < 0.03 ? 0 : Math.max(0, d.env - dt / tb); }
        double now = EN.nowMs();
        if (d.scratchOn && now - d.scratchLast > 70) d.scratchVel *= 0.55;
        if (d.bend != 0 && now - d.bendLast > 90) { d.bend *= 0.7; if (Math.abs(d.bend) < 0.003) d.bend = 0; }
        double R = clamp(signedRate(d), -8, 8), dur = d.buffer.duration;
        if (Math.abs(R) < 0.004) {
            if (d.source != null) { if (d.scratchOn || d.playing) setRate(d, 0); else killSrc(d); }
            return;
        }
        int dir = R > 0 ? 1 : -1;
        ensureSrc(d, dir);
        setRate(d, Math.abs(R));
        d.pos += R * dt;
        if (d.loopOn) {
            double L = d.loopOut - d.loopIn;
            if (L > 0.004) { if (dir > 0) while (d.pos >= d.loopOut) d.pos -= L; else while (d.pos < d.loopIn) d.pos += L; }
        }
        if (d.pos >= dur) { d.pos = dur; if (dir > 0 && !d.scratchOn) { stopDeck(d); d.scan = 0; } }
        if (d.pos <= 0) { d.pos = 0; if (dir < 0 && !d.scratchOn) { stopDeck(d); d.scan = 0; } }
    }
    static void resync(Deck d) { killSrc(d); tickDeck(d, 0); }
    static void play(Deck d) {
        if (d.buffer == null) { log("Deck " + d.id + ": нет трека — Library → " + d.id); return; }
        if (d.pos >= d.buffer.duration - 0.01 && !d.reverse) d.pos = d.cue;
        d.playing = true;
        if (!(d.vinyl && d.startT > 0.03)) d.env = 1;
    }
    static void pause(Deck d) { d.playing = false; if (!(d.vinyl && d.brake > 0.03)) { d.env = 0; killSrc(d); } }
    static void toggle(Deck d) { if (d.playing) pause(d); else play(d); }
    static void seek(Deck d, double t) {
        if (d.buffer == null) return;
        d.pos = clamp(t, 0, d.buffer.duration);
        if (d.loopOn && (d.pos < d.loopIn || d.pos >= d.loopOut)) d.loopOn = false;
        resync(d);
    }
    static void cueDown(Deck d) {
        if (d.buffer == null) return;
        if (d.playing && !d.cueHold) { d.playing = false; d.env = 0; seek(d, d.cue); }
        else if (Math.abs(d.pos - d.cue) > 0.02) { d.cue = d.pos; log("Deck " + d.id + " CUE = " + f2(d.pos) + "s"); }
        else { d.cueHold = true; d.playing = true; d.env = 1; }
    }
    static void cueUp(Deck d) { if (d.cueHold) { d.cueHold = false; d.playing = false; d.env = 0; seek(d, d.cue); } }
    static void loopInSet(Deck d) { if (d.buffer == null) return; d.loopOn = false; d.loopIn = d.pos; d.loopOut = Double.NaN; d.cue = d.pos; resync(d); }
    static void loopOutSet(Deck d) {
        if (d.buffer == null || Double.isNaN(d.loopIn)) return;
        if (d.pos - d.loopIn < 0.03) return;
        d.loopOut = d.pos; d.loopOn = true; d.pos = d.loopIn; resync(d);
    }
    static void reloop(Deck d) {
        if (d.buffer == null) return;
        if (d.loopOn) { d.loopOn = false; resync(d); }
        else if (!Double.isNaN(d.loopIn) && !Double.isNaN(d.loopOut)) { d.loopOn = true; d.pos = d.loopIn; if (!d.playing) play(d); resync(d); }
    }
    static void autoLoop(Deck d, double beats) {
        if (d.buffer == null) return;
        if (d.loopOn) { d.loopOn = false; resync(d); return; }
        double bpm = d.bpm > 0 ? d.bpm : 120;
        d.loopIn = d.pos; d.loopOut = Math.min(d.buffer.duration, d.pos + beats * 60 / bpm);
        if (d.loopOut - d.loopIn < 0.03) return;
        d.loopOn = true; resync(d);
    }
    static void sync(Deck d) {
        Deck o = d == A ? B : A;
        if (o.bpm <= 0 || d.bpm <= 0) { log("SYNC: нужен BPM на обеих деках"); return; }
        double p = (o.bpm * rateFactor(o) / d.bpm - 1) * 100;
        int R = 100;
        for (int r : new int[] {6, 10, 16, 100}) if (Math.abs(p) <= r) { R = r; break; }
        d.tempoRange = Math.max(d.tempoRange, R); d.tempoReset = false;
        ctl.get("tempo" + d.id).set(.5 + clamp(p / d.tempoRange, -1, 1) / 2);
        log("SYNC " + d.id + " → " + f1(o.bpm * rateFactor(o)) + " BPM (" + (p >= 0 ? "+" : "") + f2(p) + "%)");
    }
    static void memCall(Deck d, int k) {
        if (d.buffer == null || d.mem.isEmpty()) { log("CALL: нет memory cue (кнопка MEMORY)"); return; }
        Double t = null;
        if (k > 0) { for (double x : d.mem) if (x > d.pos + 0.03) { t = x; break; } }
        else { for (int i = d.mem.size() - 1; i >= 0; i--) if (d.mem.get(i) < d.pos - 0.03) { t = d.mem.get(i); break; } }
        if (t == null) t = k > 0 ? d.mem.get(0) : d.mem.get(d.mem.size() - 1);
        d.playing = false; d.env = 0; d.cue = t; seek(d, t);
    }

    /* ================= library ================= */
    static final List<Track> library = new ArrayList<>();
    static int libSel;
    static String libQuery = "";
    static Runnable libView = () -> {};                     // 15.3: the window shows the library again (set by Main)
    static final Runnable libChanged = () -> { Lib.rev++; libView.run(); };
    /* 15.3: the list of the browser = the chosen playlist (or all tracks), narrowed by the search and by the filters,
       in the order of the chosen column. It is worked out once per change (Lib.rev), not for every cell of the table:
       with 50 000 tracks one pass takes some tens of milliseconds. */
    static String libSort = "";                 // id of the column the list is ordered by; "" = the order of the list itself
    static boolean libDesc;
    static String fGenre = "", fKey = "", fStatus = "";      // filters: genre of the tag, Camelot code, status name; "" = any
    static double fBpmLo, fBpmHi;                           // 0 = no limit
    private static List<Track> viewList = List.of();
    private static List<Track> viewBase;
    private static long viewRev = -1;
    private static int viewSize = -1;
    private static String viewKey = null;
    private static java.util.IdentityHashMap<Track, Integer> posMap;
    private static long posRev = -1;
    private static List<Track> posBase;
    static boolean libNarrowed() { return !libQuery.trim().isEmpty() || !fGenre.isEmpty() || !fKey.isEmpty() || !fStatus.isEmpty() || fBpmLo > 0 || fBpmHi > 0; }
    static boolean libOrdered() { return !libSort.isEmpty(); }
    /** the tracks shown in the library; do not change the list that comes back */
    static List<Track> libList() {
        List<Track> base = Lib.base();
        String key = libQuery + "\u0001" + libSort + "\u0001" + libDesc + "\u0001" + fGenre + "\u0001" + fKey + "\u0001" + fStatus + "\u0001" + fBpmLo + "\u0001" + fBpmHi;
        if (viewBase == base && viewRev == Lib.rev && viewSize == base.size() && key.equals(viewKey)) return viewList;
        String[] words = words(libQuery);
        String g = fGenre.toLowerCase(java.util.Locale.ROOT);
        ArrayList<Track> l = new ArrayList<>();
        for (Track t : base) {
            if (!g.isEmpty() && !t.genre().toLowerCase(java.util.Locale.ROOT).equals(g)) continue;
            if (!fKey.isEmpty() && (t.buffer == null || !t.buffer.camelot.equalsIgnoreCase(fKey))) continue;
            if (!fStatus.isEmpty() && !t.status().equals(fStatus)) continue;
            if ((fBpmLo > 0 && !(t.bpm >= fBpmLo)) || (fBpmHi > 0 && !(t.bpm > 0 && t.bpm <= fBpmHi))) continue;
            boolean ok = true;
            // every word must be found: in the name, the tags or the file name - or be the key itself ("8a", "am")
            for (String w : words) {
                if (t.hay().contains(w) || (t.buffer != null && (t.buffer.camelot.toLowerCase(java.util.Locale.ROOT).equals(w) || t.buffer.key.toLowerCase(java.util.Locale.ROOT).equals(w)))) continue;
                ok = false; break;
            }
            if (ok) l.add(t);
        }
        if (!libSort.isEmpty() && l.size() > 1) sortBy(l, libSort, libDesc);
        viewList = java.util.Collections.unmodifiableList(l);
        viewBase = base; viewRev = Lib.rev; viewSize = base.size(); viewKey = key;
        return viewList;
    }
    /** the words of a search, in small letters; several words between double quotes are one piece ("deep house") */
    static String[] words(String q) {
        ArrayList<String> l = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean quote = false;
        for (char c : q.toLowerCase(java.util.Locale.ROOT).toCharArray()) {
            if (c == '"') { quote = !quote; continue; }
            if (Character.isWhitespace(c) && !quote) { if (b.length() > 0) { l.add(b.toString()); b.setLength(0); } }
            else b.append(c);
        }
        String last = b.toString().trim();
        if (!last.isEmpty()) l.add(last);
        return l.toArray(new String[0]);
    }
    /** the place (from 0) of a track in the list that is shown now (the playlist or all tracks) before search, filters and order; -1 = not in it */
    static int libPos(Track t) {
        List<Track> base = Lib.base();
        if (posMap == null || posBase != base || posRev != Lib.rev || posMap.size() != base.size()) {
            posMap = new java.util.IdentityHashMap<>(base.size() * 2);
            for (int i = 0; i < base.size(); i++) posMap.put(base.get(i), i);
            posBase = base; posRev = Lib.rev;
        }
        Integer i = posMap.get(t);
        return i == null ? -1 : i;
    }
    /** orders the list by one column. Text: without regard to case; numbers: by value. Tracks without a value come last
     *  in both directions; tracks with the same value keep the order they had. */
    private static void sortBy(ArrayList<Track> l, String col, boolean desc) {
        int n = l.size();
        final String[] sk = new String[n]; final double[] nk = new double[n]; final boolean[] none = new boolean[n];
        boolean text = switch (col) { case "title", "artist", "album", "genre", "fmt", "path" -> true; default -> false; };
        for (int i = 0; i < n; i++) {
            Track t = l.get(i); EN.Buf b = t.buffer;
            if (text) {
                String v = switch (col) { case "title" -> t.title(); case "artist" -> t.artist(); case "album" -> t.album(); case "genre" -> t.genre(); case "fmt" -> t.ext(); default -> t.file == null ? "" : t.file.getPath(); };
                sk[i] = v == null ? "" : v.toLowerCase(java.util.Locale.ROOT); none[i] = sk[i].isEmpty();
                if (col.equals("fmt")) nk[i] = t.kbps();
            } else {
                double v = switch (col) {
                    case "bpm" -> t.bpm > 0 ? t.bpm : Double.NaN;
                    case "lufs" -> b == null ? Double.NaN : b.lufs;
                    case "dur" -> b == null || b.duration <= 0 ? Double.NaN : b.duration;
                    case "key" -> camelotOrder(b == null ? "" : b.camelot.isEmpty() ? b.tag("camelot") : b.camelot);
                    case "status" -> t.statusRank();
                    case "deck" -> (A != null && (A.track == t || A.pending == t)) ? 0 : (B != null && (B.track == t || B.pending == t)) ? 1 : Double.NaN;
                    default -> i;
                };
                nk[i] = v; none[i] = Double.isNaN(v);
            }
        }
        Integer[] ix = new Integer[n];
        for (int i = 0; i < n; i++) ix[i] = i;
        final int dir = desc ? -1 : 1;
        java.util.Arrays.sort(ix, (x, y) -> {
            if (none[x] != none[y]) return none[x] ? 1 : -1;
            int c = text ? sk[x].compareTo(sk[y]) : Double.compare(nk[x], nk[y]);
            if (c == 0 && text) c = Double.compare(nk[x], nk[y]);
            return c != 0 ? c * dir : Integer.compare(x, y);
        });
        ArrayList<Track> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) out.add(l.get(ix[i]));
        l.clear(); l.addAll(out);
    }
    /** "8A" -> 16, "8B" -> 17 (the order of the Camelot wheel); NaN = no key */
    static double camelotOrder(String c) {
        if (c == null || c.length() < 2) return Double.NaN;
        try { int n = Integer.parseInt(c.substring(0, c.length() - 1)); char m = Character.toUpperCase(c.charAt(c.length() - 1)); return n >= 1 && n <= 12 && (m == 'A' || m == 'B') ? n * 2 + (m == 'B' ? 1 : 0) : Double.NaN; }
        catch (NumberFormatException e) { return Double.NaN; }
    }
    static void libSetSel(int i) { List<Track> L = libList(); if (L.isEmpty()) return; libSel = (int) clamp(i, 0, L.size() - 1); libChanged.run(); }
    static void libLoad(Deck d) {
        List<Track> L = libList();
        if (L.isEmpty()) { log("Library пуста — добавьте MP3/WAV или Demo"); return; }
        loadTrack(d, L.get((int) clamp(libSel, 0, L.size() - 1)));
    }
    static Track addTrack(String name, EN.Buf buffer, double bpm) {
        Track t = new Track();
        t.name = name; t.buffer = buffer; t.bpm = bpm > 0 ? bpm : buffer.bpm;
        t.id = Lib.nextId++; t.added = System.currentTimeMillis();
        if (buffer.id != 0) { Lib.live.add(t); Lib.touch(t); }
        library.add(t);
        Lib.rev++;
        libChanged.run();
        return t;
    }
    static void loadTrack(Deck d, Track t) { loadTrack(d, t, false); }
    /** 12.4: the sound of a track is in the engine only while it is needed. When it is not there, the file is decoded
     *  first (the deck goes on with what it plays) and the track is loaded when the sound has arrived. */
    static void loadTrack(Deck d, Track t, boolean thenPlay) {
        if (t.buffer != null && t.buffer.id != 0) { d.pending = null; Lib.touch(t); loadNow(d, t); if (thenPlay) play(d); return; }
        d.pending = t;
        log("Загрузка → Deck " + d.id + ": " + t.name + " …");
        libChanged.run();
        Lib.need(t, () -> {
            if (d.pending != t) { Lib.trim(); return; }             // another track was asked for in the meantime
            d.pending = null; loadNow(d, t); if (thenPlay) play(d); libChanged.run();
        }, err -> {
            if (d.pending == t) d.pending = null;
            log("Не удалось загрузить в Deck " + d.id + " «" + t.name + "»: " + err);
            libChanged.run();
        });
    }
    private static void loadNow(Deck d, Track t) {
        stopDeck(d);
        Track old = d.track;
        d.track = t; d.buffer = t.buffer; d.name = t.name; d.bpm = t.bpm; d.trackNo = library.indexOf(t) + 1;
        d.hot[0] = d.hot[1] = d.hot[2] = Double.NaN; d.mem.clear(); d.loopIn = d.loopOut = Double.NaN; d.loopOn = false; d.scan = 0; d.bend = 0;
        d.cue = t.buffer.cue; d.pos = d.cue;
        d.peaks = Lib.peaks(t); d.waveImg = null;                   // 15.3: the waveform is read from the library when a deck needs it
        log("Loaded → Deck " + d.id + ": " + t.name + (d.bpm > 0 ? " (" + trim(d.bpm) + " BPM)" : ""));
        if (old != null && old != t && !library.contains(old) && !Lib.busy(old)) Lib.release(old);   // it was removed from the library while it was on the deck
        Lib.trim();                                                  // the track that left this deck may give its memory back
    }
    static String trim(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : f1(v); }
    static void unload(Deck d) {
        stopDeck(d);
        Track old = d.track;
        d.buffer = null; d.track = null; d.pending = null; d.name = ""; d.trackNo = 0; d.pos = 0; d.bpm = 0; d.peaks = null; d.waveImg = null; d.loopOn = false;
        log("Deck " + d.id + " EJECT");
        if (old != null && !library.contains(old) && !Lib.busy(old)) Lib.release(old);     // removed from the library while it was on the deck
        Lib.trim();
    }
    /** k: -1 / +1 = neighbour track, Integer.MIN_VALUE = first, Integer.MAX_VALUE = last */
    static void stepTrack(Deck d, int k) {
        if (library.isEmpty()) { log("Library пуста — добавьте MP3/WAV или Demo"); return; }
        boolean was = d.playing;
        Track cur = d.pending != null ? d.pending : d.track;
        List<Track> L = Lib.base();                                  // 12.4: inside the playlist that is shown, when the track of the deck is in it
        if (L.isEmpty() || (cur != null && !L.contains(cur))) L = library;
        int i = L.indexOf(cur), n = L.size();
        i = k == Integer.MIN_VALUE ? 0 : k == Integer.MAX_VALUE ? n - 1 : ((i < 0 ? (k > 0 ? -1 : 0) : i) + k + n) % n;
        loadTrack(d, L.get(i), was);
    }
    static void removeTrack(Track t) { removeTracks(List.of(t)); }
    /** 15.3: many tracks at once = one pass through the collection, one save, one new picture of the list */
    static void removeTracks(List<Track> ts) {
        java.util.Set<Track> set = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        set.addAll(ts);
        if (!library.removeIf(set::contains)) return;
        Lib.forget(set);
        libChanged.run();
    }
    static void addFiles(List<java.io.File> files) { addFiles(files, null); }
    /** decodes the files one after another (the engine does the decoding); toDeck: load the first good one into that deck */
    static void addFiles(List<java.io.File> files, Deck toDeck) { addFiles(files, toDeck, Lib.view); }
    /** 12.4: a file that the library knows (same path, size and date) is not sent to the engine again; a folder stands
     *  for the sound files in it; the files also go into the playlist `into` (the one that was shown when they were added) */
    static void addFiles(List<java.io.File> files, Deck toDeck, Lib.Playlist into) {
        if (files.isEmpty()) return;
        if (files.stream().anyMatch(java.io.File::isDirectory)) { addFiles(Lib.expand(files), toDeck, into); return; }
        java.io.File f = new java.io.File(Lib.key(files.get(0)));
        List<java.io.File> rest = new ArrayList<>(files.subList(1, files.size()));
        Track known = Lib.find(f);
        if (known != null && !known.stale && !Lib.changed(known) && f.isFile()) {
            known.missing = false;
            log("Уже в библиотеке (анализ не нужен): " + f.getName());
            Lib.add(into, List.of(known));
            Deck next = toDeck;
            if (toDeck != null) { loadTrack(toDeck, known); next = null; }
            else if (A.buffer == null && A.pending == null) loadTrack(A, known);
            else if (B.buffer == null && B.pending == null && A.track != known && A.pending != known) loadTrack(B, known);
            libChanged.run();
            addFiles(rest, next, into);
            return;
        }
        log("Декодирование: " + f.getName() + " …");
        EN.upload(f, buf -> {
            Track t;
            if (known != null) {                                     // the file was replaced: new analysis, the sound that the engine held is the old one
                t = known;
                if (!Lib.busy(t)) { Lib.release(t); Lib.analysed(t, buf); t.name = Track.nameOf(f, buf); Lib.dirty(t); t.buffer.id = buf.id; Lib.live.add(t); }
                else { EN.free(buf); t.stale = true; }               // it plays now: analysed again the next time it is loaded
                libChanged.run();
            } else {
                t = addTrack(Track.nameOf(f, buf), buf, buf.bpm > 0 ? 0 : buf.tagBpm());   // 12.5: no tempo found in the sound -> the BPM of the tag
                t.file = f; Lib.filed(t); Lib.live.add(t);
            }
            Lib.touch(t);
            Lib.add(into, List.of(t));
            Lib.save();
            log("Added " + f.getName() + " — " + (t.bpm > 0 ? trim(t.bpm) : "?") + " BPM");
            Deck next = toDeck;
            if (toDeck != null) { loadTrack(toDeck, t); next = null; }
            else if (A.buffer == null && A.pending == null) loadTrack(A, t);
            else if (B.buffer == null && B.pending == null) loadTrack(B, t);
            Lib.trim();
            addFiles(rest, next, into);
        }, err -> {
            log("Не удалось декодировать " + f.getName() + ": " + err);
            addFiles(rest, toDeck, into);
        });
    }
    private static boolean demoBusy;
    static void loadDemos() {
        if (demoBusy) return;
        demoBusy = true;
        Track[] t = new Track[2];
        for (Track x : library) { if (x.demo == 124) t[0] = x; if (x.demo == 128) t[1] = x; }
        Runnable done = () -> {
            demoBusy = false;
            libChanged.run(); loadTrack(A, t[0]); loadTrack(B, t[1]);
            log("Demo: Deck A = 124 BPM, Deck B = 128 BPM. Нажмите PLAY/PAUSE на CDJ.");
        };
        Consumer<String> fail = e -> { demoBusy = false; log("(!) demo: " + e); };
        Runnable second = () -> {
            if (t[1] != null) { done.run(); return; }
            EN.demo(128, 49, "Demo Tech 128 BPM", b -> { t[1] = addTrack("Demo Tech 128 BPM", b, 128); t[1].demo = 128; done.run(); }, fail);
        };
        if (t[0] != null) second.run();
        else EN.demo(124, 55, "Demo House 124 BPM", b -> { t[0] = addTrack("Demo House 124 BPM", b, 124); t[0].demo = 124; second.run(); }, fail);
    }

    /* ================= DJM-800 ================= */
    static final int[] assign = {0, 2, 1, 1};
    static int chCurve = 1, xfCurve = 1, micMode;
    static final boolean[] fs = new boolean[4], cueOn = new boolean[4], colorActive = new boolean[4];
    static String colorMode = "filter";
    static final double[] fprev = {.8, .8, 0, 0};
    static boolean mcue, fxCue;
    static final class Meter { double n; int k; }
    static final Meter[] meters = {new Meter(), new Meter(), new Meter(), new Meter()};
    static final Meter mL = new Meter(), mR = new Meter();
    static final double[] TH = {-24, -15, -10, -7, -5, -3, -2, -1, 0, 1, 2, 4, 7, 10, 13};
    static double peakDb(N an) { double p = an.peak(); return p > 1e-5 ? 20 * Math.log10(p) + 5 : -99; }
    static void mset(Meter m, double db) { int n = 0; while (n < 15 && TH[n] <= db) n++; m.n = Math.max(n, m.n - 0.35); m.k = (int) Math.round(m.n); }

    static double eqDb(double v) { return v >= .5 ? (v - .5) * 12 : -(.5 - v) * 52; }
    static Strip chStrip(int i) { return i >= 0 && i < 4 ? STRIPS[i] : null; }
    static float[] crushCurve(double a) {
        double steps = Math.pow(2, 8 - 7 * a);
        int n = 2048;
        float[] c = new float[n];
        for (int i = 0; i < n; i++) { double x = i / (double) (n - 1) * 2 - 1; c[i] = (float) (Math.round(x * steps / 2) / (steps / 2)); }
        return c;
    }
    static void applyColor(Strip d, double v) {
        double x = (v - .5) * 2, a = Math.abs(x);
        String m = colorMode;
        int i = java.util.Arrays.asList(STRIPS).indexOf(d);
        boolean active = m != null && a > 0.03;
        if (i >= 0) colorActive[i] = active;
        d.detune = 0;
        if (!active || !"crush".equals(m)) { if (d.crushOn) { d.crush.setCurve(null); d.crushOn = false; } }
        if (!active || "crush".equals(m) || "harmonic".equals(m)) d.color.setType("allpass");
        if (!active) return;
        switch (m) {
            case "filter" -> { d.color.setType(x < 0 ? "lowpass" : "highpass"); smooth(d.color.freq, x < 0 ? 20000 * Math.pow(0.004, a) : 20 * Math.pow(500, a)); smooth(d.color.q, 1 + a * 7); }
            case "sweep" -> { d.color.setType(x < 0 ? "notch" : "bandpass"); smooth(d.color.freq, x < 0 ? 8000 * Math.pow(0.02, a) : 300 * Math.pow(20, a)); smooth(d.color.q, x < 0 ? 1.2 : 0.4 + a * 5); }
            case "crush" -> { d.crush.setCurve(crushCurve(a)); d.crushOn = true; }
            case "harmonic" -> d.detune = x * 100;
            default -> { }
        }
    }
    static void reColor() { for (int i = 0; i < 4; i++) { Ctl c = ctl.get("color" + (i + 1)); if (c != null) applyColor(STRIPS[i], c.v); } }
    static void setColorMode(String m) { colorMode = m.equals(colorMode) ? null : m; reColor(); log("Sound Color FX: " + (colorMode == null ? "OFF" : colorMode.toUpperCase())); }
    static void setFader(int i, double v) {
        Strip d = chStrip(i);
        if (d == null) return;
        smooth(d.fader.gain, Math.pow(v, new double[] {3, 1.8, 1}[chCurve]));
        double pv = fprev[i];
        fprev[i] = v;
        if (fs[i] && d instanceof Deck k && k.buffer != null) {
            if (pv <= 0.02 && v > 0.02) play(k);
            else if (pv > 0.02 && v <= 0.02) { k.playing = false; k.env = 0; seek(k, k.cue); }
        }
    }
    static void updateXf() {
        Ctl c = ctl.get("xf");
        double v = c != null ? c.v : .5, gA, gB;
        if (xfCurve == 0) { gA = v < 0.95 ? 1 : (1 - v) / 0.05; gB = v > 0.05 ? 1 : v / 0.05; }
        else if (xfCurve == 1) { gA = Math.min(1, 2 * (1 - v)); gB = Math.min(1, 2 * v); }
        else { gA = Math.cos(v * Math.PI / 2); gB = Math.sin(v * Math.PI / 2); }
        for (int i = 0; i < 4; i++) smooth(STRIPS[i].xf.gain, assign[i] == 0 ? gA : assign[i] == 2 ? gB : 1, 0.006);
    }
    static void setCue(int i, boolean on) { cueOn[i] = on; Strip d = chStrip(i); if (d != null) smooth(d.cueTap.gain, on ? 1 : 0); }
    static void setMic(int mode) {
        micMode = mode;
        if (mode > 0 && !Dev.micStream) Dev.micEnable();
        smooth(micSw.gain, mode > 0 ? 1 : 0);
        if (mode != 2) smooth(deckBus.gain, 1, 0.1);
    }

    /* ================= Beat FX ================= */
    static final String[][] FX_LIST = {{"DELAY", "delay"}, {"ECHO", "echo"}, {"REV DLY", "revdly"}, {"PAN", "pan"}, {"TRANS", "trans"}, {"FILTER", "filter"}, {"FLANGER", "flanger"},
        {"PHASER", "phaser"}, {"REVERB", "reverb"}, {"ROBOT", "robot"}, {"CHORUS", "chorus"}, {"ROLL", "roll"}, {"REV ROLL", "revroll"}, {"SND/RTN", "sndrtn"}};
    static final String[] FX_CH = {"1", "2", "3", "4", "MIC", "CF.A", "CF.B", "MASTER"};
    static final double[] BEATS = {1 / 8.0, 1 / 4.0, 1 / 2.0, 3 / 4.0, 1, 2, 4};
    static final String[] BEAT_L = {"1/8", "1/4", "1/2", "3/4", "1/1", "2/1", "4/1"};
    static int fxType, fxCh, fxBeat = 4;
    static boolean fxOn, fxAuto = true;
    static double fxBpm = 120, fxDepthV = .6, fxTimeMul = 1, fxLastT;
    static FxUnit fxUnit;
    static FxPoint fxPointNow;
    static final List<Double> fxTaps = new ArrayList<>();

    static final class FxUnit {
        N I = EN.gain(1), O = EN.gain(1);
        boolean insert, rebuild;
        DoubleConsumer setTime = x -> { };
        final List<N> nodes = new ArrayList<>(), oscs = new ArrayList<>();
        N add(N n) { nodes.add(n); return n; }
        N lfo(double f, String shape) { N o = EN.osc(shape, f); o.start(0); oscs.add(o); return o; }
        void dispose() {
            for (N o : oscs) o.stop(0);
            I.disconnect(); O.disconnect();
            for (N n : nodes) n.kill(150);
            I.kill(150); O.kill(150);
        }
    }
    static FxPoint fxPointFor(int i) {
        String n = FX_CH[i];
        switch (n) {
            case "1": return A.fx;
            case "2": return B.fx;
            case "3": return X3.fx;
            case "4": return X4.fx;
            case "MIC": return micFx;
            case "MASTER": return mfx;
            default: { int want = n.equals("CF.A") ? 0 : 2; for (int k = 0; k < 4; k++) if (assign[k] == want) return STRIPS[k].fx; return null; }
        }
    }
    static Deck fxDeck() {
        String n = FX_CH[fxCh];
        if (n.equals("1")) return A;
        if (n.equals("2")) return B;
        if (n.equals("CF.A")) return assign[1] == 0 ? B : A;
        if (n.equals("CF.B")) return assign[0] == 2 ? A : B;
        return A.playing || !B.playing ? A : B;
    }
    static double fxBpmNow() { if (!fxAuto) return fxBpm; Deck d = fxDeck(); return d != null && d.bpm > 0 ? d.bpm * rateFactor(d) : fxBpm; }
    static double fxTimeSec() { return clamp(BEATS[fxBeat] * 60 / fxBpmNow() * fxTimeMul, 0.005, 3.9); }
    static FxUnit buildFxUnit(String type, double t) {
        FxUnit u = new FxUnit();
        N I = u.I, O = u.O;
        switch (type) {
            case "delay", "revdly" -> { N dl = u.add(EN.delay(4)); dl.time.set(t); I.connect(dl); dl.connect(O); u.setTime = x -> smooth(dl.time, x, 0.05); }
            case "echo" -> {
                N dl = u.add(EN.delay(4)), fb = u.add(EN.gain(.62)), lp = u.add(EN.biquad("lowpass", 6000));
                dl.time.set(t); I.connect(dl); dl.connect(lp); lp.connect(fb); fb.connect(dl); dl.connect(O); u.setTime = x -> smooth(dl.time, x, 0.05);
            }
            case "pan" -> { u.insert = true; N p = u.add(EN.pan()), o = u.lfo(1 / t, "sine"); o.connect(p.pan); I.connect(p); p.connect(O); u.setTime = x -> smooth(o.freq, 1 / x); }
            case "trans" -> { u.insert = true; N g = u.add(EN.gain(.5)), o = u.lfo(1 / t, "square"), og = u.add(EN.gain(.5)); o.connect(og); og.connect(g.gain); I.connect(g); g.connect(O); u.setTime = x -> smooth(o.freq, 1 / x); }
            case "filter" -> {
                u.insert = true;
                N f = u.add(EN.biquad("lowpass", 1100)); f.q.set(7);
                N o = u.lfo(1 / t, "sine"), og = u.add(EN.gain(3300)); o.connect(og); og.connect(f.detune); I.connect(f); f.connect(O); u.setTime = x -> smooth(o.freq, 1 / x);
            }
            case "flanger" -> {
                u.insert = true;
                N dl = u.add(EN.delay(.05)), fb = u.add(EN.gain(.65)), o = u.lfo(1 / t, "sine"), og = u.add(EN.gain(.0022)), dry = u.add(EN.gain(.75)), wet = u.add(EN.gain(.75));
                dl.time.set(.0035); o.connect(og); og.connect(dl.time); I.connect(dry); dry.connect(O); I.connect(dl); dl.connect(fb); fb.connect(dl); dl.connect(wet); wet.connect(O);
                u.setTime = x -> smooth(o.freq, 1 / x);
            }
            case "phaser" -> {
                u.insert = true;
                N o = u.lfo(1 / t, "sine"), og = u.add(EN.gain(2400)); o.connect(og);
                N prev = I;
                for (int i = 0; i < 4; i++) { N ap = u.add(EN.biquad("allpass", 900)); ap.q.set(.7); og.connect(ap.detune); prev.connect(ap); prev = ap; }
                N dry = u.add(EN.gain(.7)), wet = u.add(EN.gain(.7)); I.connect(dry); dry.connect(O); prev.connect(wet); wet.connect(O); u.setTime = x -> smooth(o.freq, 1 / x);
            }
            case "reverb" -> { N c = u.add(EN.reverb(clamp(0.6 + t * 2, 0.6, 4))); I.connect(c); c.connect(O); }
            case "robot" -> { u.insert = true; N g = u.add(EN.gain(0)), o = u.lfo(clamp(110 / t, 30, 1500), "sine"); o.connect(g.gain); I.connect(g); g.connect(O); u.setTime = x -> smooth(o.freq, clamp(110 / x, 30, 1500)); }
            case "chorus" -> {
                N dl = u.add(EN.delay(.1)), o = u.lfo(clamp(1 / t, 0.05, 8), "sine"), og = u.add(EN.gain(.004));
                dl.time.set(.022); o.connect(og); og.connect(dl.time); I.connect(dl); dl.connect(O); u.setTime = x -> smooth(o.freq, clamp(1 / x, 0.05, 8));
            }
            case "roll", "revroll" -> {
                u.insert = true; u.rebuild = true;
                double tt = type.equals("revroll") ? t / 2 : t;
                N gate = u.add(EN.gain(1)), dl = u.add(EN.delay(4)), fb = u.add(EN.gain(1));
                dl.time.set(tt); gate.gain.at(1, 0); gate.gain.at(0, tt); I.connect(gate); gate.connect(O); gate.connect(dl); dl.connect(fb); fb.connect(dl); dl.connect(O);
            }
            default -> { }
        }
        return u;
    }
    static void applyFx() {
        if (fxPointNow != null) { FxPoint p = fxPointNow; p.send.disconnect(); smooth(p.dry.gain, 1); smooth(p.send.gain, 0); smooth(p.ret.gain, 0); fxPointNow = null; }
        if (fxUnit != null) { FxUnit u = fxUnit; fxUnit = null; EN.later(80, u::dispose); }
        if (fxOn) {
            FxPoint p = fxPointFor(fxCh);
            String type = FX_LIST[fxType][1];
            if (p != null && !type.equals("sndrtn")) {
                fxLastT = fxTimeSec();
                FxUnit u = buildFxUnit(type, fxLastT);
                p.send.connect(u.I); u.O.connect(p.ret);
                fxPointNow = p; fxUnit = u;
                fxDepth();
            }
        }
    }
    static void fxDepth() {
        FxPoint p = fxPointNow; FxUnit u = fxUnit;
        if (p == null || u == null) return;
        double d = fxDepthV;
        smooth(p.send.gain, 1);
        if (u.insert) { smooth(p.dry.gain, Math.cos(d * Math.PI / 2)); smooth(p.ret.gain, Math.sin(d * Math.PI / 2)); }
        else { smooth(p.dry.gain, 1); smooth(p.ret.gain, d * 1.1); }
    }
    static void fxRetime() {
        double t = fxTimeSec();
        if (fxUnit != null && Math.abs(t - fxLastT) > 0.0005) { fxLastT = t; if (fxUnit.rebuild) applyFx(); else fxUnit.setTime.accept(t); }
    }
    static void fxBeatStep(int k) { fxBeat = (int) clamp(fxBeat + k, 0, BEATS.length - 1); fxRetime(); }
    static void fxTap() {
        double n = EN.nowMs();
        if (!fxTaps.isEmpty() && n - fxTaps.get(fxTaps.size() - 1) > 2000) fxTaps.clear();
        fxTaps.add(n);
        if (fxTaps.size() > 5) fxTaps.remove(0);
        if (fxTaps.size() >= 2) {
            double iv = (fxTaps.get(fxTaps.size() - 1) - fxTaps.get(0)) / (fxTaps.size() - 1);
            fxBpm = clamp(Math.round(600000 / iv) / 10.0, 40, 300); fxAuto = false; fxRetime();
        }
    }

    /* ================= test tone ================= */
    static void testTone(double f) {
        N o = EN.osc("sine", f), g = EN.gain(0);
        g.gain.at(0, 0); g.gain.lin(0.25, 0.02); g.gain.lin(0, 0.45);
        o.connect(g); g.connect(bal); o.start(0); o.stop(0.5); g.kill(700);
        if (!Dev.running()) log("(!) Вывод звука не запущен — Devices → Старт");
    }

    /* ================= frame (about 60 times a second, event thread) ================= */
    private static double lastT = EN.now();
    private static int frameN, frameErr;
    static void frame() {
        try {
            double now = EN.now(), dt = Math.max(0, Math.min(0.25, now - lastT));
            lastT = now; frameN++;
            for (Deck d : DECKS) tickDeck(d, dt);
            mset(meters[0], peakDb(A.an)); mset(meters[1], peakDb(B.an)); mset(meters[2], peakDb(X3.an)); mset(meters[3], peakDb(X4.an)); mset(mL, peakDb(anL)); mset(mR, peakDb(anR));
            double red = lim.peak(), gr = limOn && red > 1e-4 ? -20 * Math.log10(Math.max(1e-3, 1 - red)) : 0;
            limGr = Math.max(gr, limGr - 0.25);
            if (Dev.micStream) { double db = peakDb(micAn); if (micMode == 2) smooth(deckBus.gain, db > -12 ? 0.25 : 1, db > -12 ? 0.04 : 0.5); }
            if (frameN % 12 == 0) fxRetime();
        } catch (RuntimeException e) {
            if (frameErr++ < 3) log("frame: " + e);
        }
    }
}
