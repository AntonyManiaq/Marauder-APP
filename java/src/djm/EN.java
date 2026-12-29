package djm;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;

/**
 * Link to the sound engine (DJM800.exe). The sound is not made in this program: every node of the audio graph
 * (gain, filter, delay, panner, oscillator, wave shaper, deck source, analyser, limiter) is created here as a small
 * handle, and each operation on it goes over a local WebSocket to the engine, which renders the same graph inside
 * the callback of the audio driver. All methods must be called on the Swing event thread.
 */
final class EN {
    private EN() {}

    static int port = 8800;
    static volatile boolean open;
    static boolean everOpen, dead;
    static Map<String, Object> hello, stats;
    static double sampleRate = 48000;
    /** latest peak of every analyser / gain reduction of the limiter, by node id */
    static final Map<Integer, Double> an = new HashMap<>();

    private static final List<Object> q = new ArrayList<>();
    private static boolean flushing;
    private static final LinkedBlockingQueue<String> out = new LinkedBlockingQueue<>();
    private static final Map<String, List<Consumer<Map<String, Object>>>> handlers = new HashMap<>();
    private static final Map<Integer, Consumer<Buf>> waits = new HashMap<>();
    private static final AtomicReference<Map<String, Object>> pendingM = new AtomicReference<>();
    private static int nextId = 1, nextRid = 1;
    private static OutputStream sockOut;
    private static final SecureRandom rnd = new SecureRandom();

    static double now() { return System.nanoTime() / 1e9; }
    static double nowMs() { return System.nanoTime() / 1e6; }

    /** run once on the event thread after ms */
    static Timer later(int ms, Runnable r) {
        Timer t = new Timer(Math.max(0, ms), e -> r.run());
        t.setRepeats(false);
        t.start();
        return t;
    }

    /* ---------------------------------------------------------------- messages */
    static void op(Object... o) {
        q.add(Arrays.asList(o));
        if (!flushing) { flushing = true; SwingUtilities.invokeLater(EN::flush); }
    }
    static void flush() {
        flushing = false;
        if (q.isEmpty()) return;
        String s = Json.str(q);
        q.clear();
        put(s);
    }
    static void send(Object... kv) { flush(); put(Json.str(Json.o(kv))); }
    static void sendObj(Map<String, Object> m) { flush(); put(Json.str(m)); }
    /** a text that the engine passes on as it is (">ID ..." = to a remote) */
    static void raw(String s) { flush(); put(s); }
    private static void put(String s) { if (open || !everOpen) out.add(s); }

    static void on(String t, Consumer<Map<String, Object>> fn) { handlers.computeIfAbsent(t, k -> new ArrayList<>()).add(fn); }
    private static void emit(String t, Map<String, Object> m) {
        List<Consumer<Map<String, Object>>> l = handlers.get(t);
        if (l == null) return;
        for (Consumer<Map<String, Object>> fn : new ArrayList<>(l)) {
            try { fn.accept(m); } catch (RuntimeException e) { App.log("(!) " + t + ": " + e); }
        }
    }
    private static void dispatch(Map<String, Object> m) {
        String t = Json.str(m.get("t"), "");
        if (t.equals("m")) {
            for (Object e : Json.arr(m.get("an"))) {
                List<Object> p = Json.arr(e);
                if (p.size() >= 2) an.put(Json.integer(p.get(0), 0), Json.num(p.get(1), 0));
            }
            stats = m;
            emit("m", m);
            return;
        }
        if (t.equals("hello")) hello = m;
        if (t.equals("hello") || t.equals("state")) {
            double sr = Json.num(Json.get(m, "state", "sr"), 0);
            if (sr > 0) sampleRate = sr;
        }
        if (t.equals("track")) {
            Consumer<Buf> w = waits.remove(Json.integer(m.get("rid"), -1));
            if (w != null) w.accept(track(Json.obj(m.get("track"))));
        }
        if (t.equals("bye")) dead = true;
        emit(t, m);
    }

    /* ---------------------------------------------------------------- connection (plain WebSocket, RFC 6455) */
    static void connect() {
        Thread th = new Thread(EN::run, "engine-link");
        th.setDaemon(true);
        th.start();
    }
    private static void run() {
        Socket s = null;
        String err = "";
        for (int attempt = 0; attempt < 40 && s == null; attempt++) {
            try {
                Socket c = new Socket();
                c.connect(new InetSocketAddress("127.0.0.1", port), 1500);
                c.setTcpNoDelay(true);
                s = c;
            } catch (IOException e) {
                err = e.getMessage();
                try { Thread.sleep(250); } catch (InterruptedException x) { return; }
            }
        }
        if (s == null) {
            final String why = err;
            SwingUtilities.invokeLater(() -> emit("fail", Json.o("why", "звуковой движок не отвечает на 127.0.0.1:" + port + " (" + why + ")")));
            return;
        }
        try (Socket sock = s) {
            OutputStream os = sock.getOutputStream();
            DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(sock.getInputStream(), 1 << 16));
            byte[] key = new byte[16];
            rnd.nextBytes(key);
            os.write(("GET /ws HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: "
                    + Base64.getEncoder().encodeToString(key) + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            os.flush();
            StringBuilder head = new StringBuilder();
            while (head.length() < 8192 && head.indexOf("\r\n\r\n") < 0) head.append((char) in.readUnsignedByte());
            if (!head.toString().startsWith("HTTP/1.1 101")) throw new IOException("движок отказал в соединении: " + head.toString().split("\r\n")[0]);
            synchronized (EN.class) { sockOut = os; }
            open = true;
            Thread w = new Thread(() -> {
                try {
                    while (true) frame(1, out.take().getBytes(StandardCharsets.UTF_8));
                } catch (InterruptedException | IOException e) { /* the reader reports the loss */ }
            }, "engine-send");
            w.setDaemon(true);
            w.start();
            SwingUtilities.invokeLater(() -> { everOpen = true; emit("open", Json.o()); });
            try { read(in); } finally { w.interrupt(); }
        } catch (IOException e) {
            err = String.valueOf(e.getMessage());
        }
        open = false;
        final String why = err;
        SwingUtilities.invokeLater(() -> emit("close", Json.o("why", why)));
    }
    private static void frame(int opcode, byte[] p) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(p.length + 14);
        b.write(0x80 | opcode);
        if (p.length < 126) b.write(0x80 | p.length);
        else if (p.length < 65536) { b.write(0x80 | 126); b.write(p.length >> 8); b.write(p.length); }
        else { b.write(0x80 | 127); for (int i = 7; i >= 0; i--) b.write((int) (((long) p.length >> (8 * i)) & 255)); }
        byte[] mask = new byte[4];
        rnd.nextBytes(mask);
        b.write(mask);
        for (int i = 0; i < p.length; i++) b.write(p[i] ^ mask[i & 3]);
        synchronized (EN.class) {
            if (sockOut == null) throw new IOException("closed");
            sockOut.write(b.toByteArray());
            sockOut.flush();
        }
    }
    @SuppressWarnings("unchecked")
    private static void read(DataInputStream in) throws IOException {
        ByteArrayOutputStream msg = new ByteArrayOutputStream();
        while (true) {
            int b0 = in.readUnsignedByte(), b1 = in.readUnsignedByte(), opc = b0 & 15;
            long len = b1 & 127;
            if (len == 126) len = in.readUnsignedShort(); else if (len == 127) len = in.readLong();
            if (len < 0 || len > (64L << 20)) throw new IOException("слишком длинное сообщение");
            byte[] mask = null;
            if ((b1 & 0x80) != 0) { mask = new byte[4]; in.readFully(mask); }
            byte[] p = new byte[(int) len];
            in.readFully(p);
            if (mask != null) for (int i = 0; i < p.length; i++) p[i] ^= mask[i & 3];
            if (opc == 8) return;
            if (opc == 9) { frame(10, p); continue; }
            if (opc == 10) continue;
            msg.write(p);
            if ((b0 & 0x80) == 0) continue;
            String text = msg.toString(StandardCharsets.UTF_8);
            msg.reset();
            Object v = Json.tryParse(text);
            if (!(v instanceof Map)) continue;
            Map<String, Object> m = (Map<String, Object>) v;
            if ("m".equals(m.get("t"))) {
                // meter messages come 50 times a second: never let them pile up behind a busy event thread
                if (pendingM.getAndSet(m) == null) SwingUtilities.invokeLater(() -> { Map<String, Object> x = pendingM.getAndSet(null); if (x != null) dispatch(x); });
            } else SwingUtilities.invokeLater(() -> dispatch(m));
        }
    }

    /* ---------------------------------------------------------------- parameters and nodes */
    static final class P {
        final N n; final int i; double v;
        P(N n, int i, double v) { this.n = n; this.i = i; this.v = v; }
        void set(double x) { v = x; op("p", n.id, i, 0, x, 0); }
        /** exponential approach with time constant tc (seconds) */
        void target(double x, double tc) { v = x; op("p", n.id, i, 1, x, tc); }
        /** jump to x after dt seconds */
        void at(double x, double dt) { v = x; op("p", n.id, i, 2, x, Math.max(0, dt)); }
        /** linear ramp that reaches x after dt seconds */
        void lin(double x, double dt) { v = x; op("p", n.id, i, 3, x, Math.max(0, dt)); }
    }

    static final class N {
        final int id; final String kind;
        String type = "";
        P gain, freq, q, detune, time, pan, rate, on, ceil;
        private boolean hold, gone;
        N(String kind, Object arg) {
            id = nextId++;
            this.kind = kind;
            if (arg == null) op("n", id, kind); else op("n", id, kind, arg);
        }
        N connect(N dst) { op("c", id, dst.id, -1, 0); return dst; }
        void connect(N dst, int outPort) { op("c", id, dst.id, -1, outPort); }
        void connect(P p) { op("c", id, p.n.id, p.i, 0); }
        void disconnect() { if (!hold && !gone) op("x", id); }
        void disconnect(N dst) { if (!hold && !gone) op("x", id, dst.id); }
        /** the node keeps running for ms (a fade-out, the tail of a tone) and is then removed from the engine */
        void kill(int ms) {
            if (hold || gone) return;
            hold = true;
            later(ms, () -> { gone = true; op("d", id); an.remove(id); });
        }
        void setType(String t) { if (!t.equals(type)) { type = t; op("t", id, "type", t); } }
        void setCurve(float[] c) { op("t", id, "curve", c); }
        void setBuffer(Buf b, boolean rev) { op("t", id, "buf", b == null ? null : b.id, rev); }
        void setLoop(boolean lp, double ls, double le) { op("t", id, "loop", lp, ls, le); }
        void start(double off) { op("t", id, "start", 0, off); }
        /** oscillator: stop after dt seconds; deck source: stop now */
        void stop(double dt) {
            if (hold || gone) return;
            op("t", id, "stop", dt);
            kill((int) (dt * 1000) + (kind.equals("osc") ? 150 : 60));
        }
        double peak() { Double v = an.get(id); return v == null ? 0 : v; }
    }

    static N gain(double v) { N n = new N("gain", null); n.gain = new P(n, 0, 1); n.gain.set(v); return n; }
    static N biquad(String type, double f) {
        N n = new N("biquad", null);
        n.freq = new P(n, 0, 350); n.q = new P(n, 1, 1); n.gain = new P(n, 2, 0); n.detune = new P(n, 3, 0);
        n.type = "lowpass";
        n.setType(type);
        n.freq.set(f);
        return n;
    }
    static N delay(double max) { N n = new N("delay", max); n.time = new P(n, 0, 0); return n; }
    static N pan() { N n = new N("pan", null); n.pan = new P(n, 0, 0); return n; }
    static N shaper() { return new N("shaper", null); }
    static N split() { return new N("split", null); }
    static N analyser() { return new N("an", null); }
    static N osc(String shape, double f) {
        N n = new N("osc", null);
        n.freq = new P(n, 0, 440); n.detune = new P(n, 1, 0);
        n.type = "sine";
        n.setType(shape);
        n.freq.set(f);
        return n;
    }
    static N src() { N n = new N("src", null); n.rate = new P(n, 0, 1); n.detune = new P(n, 1, 0); return n; }
    static N node(String kind, Object arg) { return new N(kind, arg); }
    static N reverb(double sec) { N n = new N("reverb", null); op("t", n.id, "len", sec); return n; }
    /** look-ahead peak limiter of the engine: on = 0 / 1, ceil = linear ceiling; peak() = gain reduction 0..1 */
    static N limiter() { N n = new N("limiter", null); n.on = new P(n, 0, 1); n.ceil = new P(n, 1, 0.966); return n; }

    /* ---------------------------------------------------------------- tracks (decoded and kept by the engine) */
    static final class Buf {
        int id, channels;
        double duration, sampleRate, bpm, cue;
        float[] peaks = new float[0];
        /* 12.5: key ("Am" + Camelot "8A", keyConf 0..1), loudness (LUFS, NaN = none), highest sample (dBFS), tags of the file;
           an = version of the analysis (2 = with key and loudness) */
        String key = "", camelot = "";
        double keyConf, lufs = Double.NaN, peakDb = Double.NaN;
        Map<String, Object> tags = new java.util.LinkedHashMap<>();
        int an;
        String tag(String k) { Object v = tags.get(k); return v == null ? "" : String.valueOf(v); }
        double tagBpm() { return Json.num(tags.get("bpm"), 0); }
    }
    static Buf track(Map<String, Object> m) {
        Buf b = new Buf();
        if (m == null) return b;
        b.id = Json.integer(m.get("id"), 0);
        b.duration = Json.num(m.get("duration"), 0);
        b.sampleRate = Json.num(m.get("sampleRate"), 0);
        b.channels = Json.integer(m.get("channels"), 2);
        b.bpm = Json.num(m.get("bpm"), 0);
        b.cue = Json.num(m.get("cue"), 0);
        List<Object> pk = Json.arr(m.get("peaks"));
        b.peaks = new float[pk.size()];
        for (int i = 0; i < b.peaks.length; i++) b.peaks[i] = (float) Json.num(pk.get(i), 0);
        b.key = Json.str(m.get("key"), ""); b.camelot = Json.str(m.get("camelot"), ""); b.keyConf = Json.num(m.get("keyConf"), 0);
        b.lufs = Json.num(m.get("lufs"), Double.NaN); b.peakDb = Json.num(m.get("peakDb"), Double.NaN);
        Map<String, Object> tg = Json.obj(m.get("tags"));
        if (tg != null) b.tags.putAll(tg);
        b.an = Json.integer(m.get("an"), 0);
        return b;
    }
    /** sends a sound file to the engine for decoding (in the background); the answer comes on the event thread */
    static void upload(File f, Consumer<Buf> ok, Consumer<String> fail) { upload(f, true, ok, fail); }
    /** analyse = false: decode only (12.4: the library knows the BPM and the waveform of the file already) */
    static void upload(File f, boolean analyse, Consumer<Buf> ok, Consumer<String> fail) { upload(f, analyse ? "" : "&meta=0", ok, fail); }
    /** 12.5: the analysis alone - the engine does not keep the decoded sound (the answer has id 0) */
    static void analyse(File f, Consumer<Buf> ok, Consumer<String> fail) { upload(f, "&only=1", ok, fail); }
    private static void upload(File f, String mode, Consumer<Buf> ok, Consumer<String> fail) {
        Thread th = new Thread(() -> {
            String err;
            try {
                long len = Files.size(f.toPath());
                HttpURLConnection c = (HttpURLConnection) URI.create("http://127.0.0.1:" + port + "/track?name=" + URLEncoder.encode(f.getName(), StandardCharsets.UTF_8).replace("+", "%20") + mode).toURL().openConnection();
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setConnectTimeout(4000);
                c.setReadTimeout(300000);
                c.setFixedLengthStreamingMode(len);
                c.setRequestProperty("Content-Type", "application/octet-stream");
                try (OutputStream os = c.getOutputStream(); InputStream is = Files.newInputStream(f.toPath())) { is.transferTo(os); }
                String body;
                try (InputStream is = c.getInputStream()) { body = new String(is.readAllBytes(), StandardCharsets.UTF_8); }
                Map<String, Object> j = Json.obj(Json.tryParse(body));
                if (j != null && Json.bool(j.get("ok"))) {
                    Buf b = track(Json.obj(j.get("track")));
                    SwingUtilities.invokeLater(() -> ok.accept(b));
                    return;
                }
                err = j == null ? "движок не ответил" : Json.str(j.get("err"), "ошибка декодирования");
            } catch (IOException | RuntimeException e) {
                err = String.valueOf(e.getMessage());
            }
            final String why = err;
            SwingUtilities.invokeLater(() -> fail.accept(why));
        }, "upload");
        th.setDaemon(true);
        th.start();
    }
    static void demo(double bpm, double root, String name, Consumer<Buf> ok, Consumer<String> fail) {
        int rid = nextRid++;
        waits.put(rid, ok);
        send("t", "demo", "bpm", bpm, "root", root, "name", name, "rid", rid);
        later(15000, () -> { if (waits.remove(rid) != null) fail.accept("движок не ответил"); });
    }
    static void free(Buf b) { if (b != null && b.id != 0) send("t", "free", "id", b.id); }
}
