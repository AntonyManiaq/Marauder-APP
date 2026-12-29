package djm;

import djm.App.Deck;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.Timer;

/**
 * Remote control and network MIDI.
 *
 * Remote: a phone or a tablet opens the page that the engine serves on the local network (net.rs) and shows the same
 * console as this window. The window paints the three faces of the rig for every remote at the size the remote asked
 * for and sends only the pieces whose picture changed (the same signatures that the window uses for its own screen);
 * the remote sends touches in face units, which go to the control under the finger exactly like the mouse does.
 * Several fingers work at once: every finger holds its own control. The sound stays in the engine on this computer.
 * A remote confirms every frame; while two frames are unconfirmed nothing new is painted for it, so a slow link gets
 * fewer pictures instead of a growing delay.
 *
 * RTP-MIDI: messages that the engine received from network MIDI sessions arrive as "midi" and go the same way as the
 * messages of a USB controller (MIDI learn, mapping table).
 */
final class Remote {
    private Remote() {}

    static final class Client {
        final int id; final String addr;
        double scale = 1; int mask; boolean ready, full;
        int sent, acked; double nextAt, since = EN.nowMs();
        final BufferedImage[] img = new BufferedImage[3], bg = new BufferedImage[3];
        final Map<Object, Long> sigs = new IdentityHashMap<>(), ring = new IdentityHashMap<>();
        final Map<Object, Double> bigAt = new IdentityHashMap<>();
        final Map<Integer, Object[]> caps = new LinkedHashMap<>();        // finger -> {face index, control}
        long libSig = Long.MIN_VALUE, bytes, frames, touches;
        Client(int id, String addr) { this.id = id; this.addr = addr; }
    }
    static final Map<Integer, Client> clients = new LinkedHashMap<>();
    static Map<String, Object> status = new LinkedHashMap<>();
    private static ImageWriter jpeg; private static ImageWriteParam jpegParam;
    private static boolean started;
    static long paintNs, paintN;

    /* ---------------------------------------------------------------- settings */
    static boolean remoteOn, rtpOn;
    static int remotePort = 8850, rtpPort = 5004;
    static String pin = "", rtpName = "";

    static String newPin() { return String.format("%06d", new java.security.SecureRandom().nextInt(1_000_000)); }
    static void load() {
        Map<String, Object> m = Json.obj(Store.get("net"));
        if (m == null) m = new LinkedHashMap<>();
        remoteOn = Json.bool(m.get("remote"));
        rtpOn = Json.bool(m.get("rtp"));
        remotePort = (int) App.clamp(Json.integer(m.get("port"), 8850), 1024, 65535);
        rtpPort = (int) App.clamp(Json.integer(m.get("rtpPort"), 5004), 1024, 65534);
        pin = Json.str(m.get("pin"), "").replaceAll("[^0-9A-Za-z]", "");
        rtpName = Json.str(m.get("rtpName"), "").trim();
        if (pin.length() < 4) pin = newPin();
    }
    static void save() { Store.set("net", Json.o("remote", remoteOn, "port", remotePort, "pin", pin, "rtp", rtpOn, "rtpPort", rtpPort, "rtpName", rtpName)); }
    /** tells the engine what to open on the network */
    static void apply() {
        EN.send("t", "net", "remote", Json.o("on", remoteOn, "port", remotePort, "pin", pin), "rtp", Json.o("on", rtpOn, "port", rtpPort, "name", rtpName));
    }

    /** addresses of this computer in the local networks */
    static List<String> addresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) out.add(a.getHostAddress());
            }
        } catch (Exception e) { /* no list: the address reported by the engine is shown */ }
        String ip = Json.str(status.get("ip"), "");
        if (out.isEmpty() && !ip.isEmpty()) out.add(ip);
        return out;
    }

    /* ---------------------------------------------------------------- start */
    static void start() {
        if (started) return;
        started = true;
        load();
        EN.on("net", m -> { status = m; refresh(); });
        EN.on("hello", m -> { Map<String, Object> n = Json.obj(m.get("net")); if (n != null) { status = n; refresh(); } });
        EN.on("rj", m -> {
            Client c = new Client(Json.integer(m.get("id"), 0), Json.str(m.get("addr"), "?"));
            clients.put(c.id, c);
            App.log("Пульт подключён: " + c.addr);
            to(c, Json.str(Json.o("t", "hi", "fw", Rig.FW, "fh", Rig.FH, "gap", Rig.GAP, "version", App.VERSION, "faces", Json.a("DECK A", "MIXER", "DECK B"))));
            refresh();
        });
        EN.on("rl", m -> {
            Client c = clients.remove(Json.integer(m.get("id"), 0));
            if (c == null) return;
            for (Integer f : new ArrayList<>(c.caps.keySet())) pointer(c, "c", f, 0, 0, 0);       // nothing stays held down
            App.log("Пульт отключён: " + c.addr);
            refresh();
        });
        EN.on("rc", m -> {
            Client c = clients.get(Json.integer(m.get("id"), 0));
            Map<String, Object> x = Json.obj(m.get("m"));
            if (c != null && x != null) App.safe(() -> handle(c, x), "remote");
        });
        EN.on("midi", m -> {
            String src = Json.str(m.get("src"), "RTP-MIDI");
            for (Object o : Json.arr(m.get("l"))) {
                List<Object> d = Json.arr(o);
                int[] b = new int[d.size()];
                for (int i = 0; i < b.length; i++) b[i] = Json.integer(d.get(i), 0);
                Midi.handleMidi(src, b);
            }
        });
        EN.on("close", m -> { clients.clear(); refresh(); });
        Map<String, Object> hn = EN.hello == null ? null : Json.obj(EN.hello.get("net"));
        if (hn != null) status = hn;
        if (remoteOn || rtpOn) apply();
        new Timer(40, e -> tick()).start();
        refresh();
    }

    private static void to(Client c, String json) { EN.raw(">" + c.id + " " + json); c.bytes += json.length(); }

    /* ---------------------------------------------------------------- messages of a remote */
    private static void handle(Client c, Map<String, Object> m) {
        if (m.containsKey("v")) {
            Map<String, Object> v = Json.obj(m.get("v"));
            if (v == null) return;
            double sc = App.clamp(Json.num(v.get("sc"), 1), 0.3, 2.0);
            int mask = Json.integer(v.get("mask"), 7) & 7;
            if (sc != c.scale) { for (int i = 0; i < 3; i++) { c.img[i] = null; c.bg[i] = null; } c.sigs.clear(); c.ring.clear(); }
            else for (int i = 0; i < 3; i++) if ((mask & ~c.mask & (1 << i)) != 0) c.img[i] = null;       // a face that was hidden is sent whole
            c.scale = sc; c.mask = mask; c.ready = true; c.acked = c.sent; c.nextAt = 0;
            c.libSig = Long.MIN_VALUE;
        }
        if (m.containsKey("a")) c.acked = Math.max(c.acked, Math.min(c.sent, Json.integer(m.get("a"), 0)));
        if (m.containsKey("p")) {
            c.touches++;
            pointer(c, Json.str(m.get("p"), ""), Json.integer(m.get("i"), 0), Json.integer(m.get("f"), 0), Json.num(m.get("x"), 0), Json.num(m.get("y"), 0));
            Main.rig.tick();
        }
        if (m.containsKey("dbl")) { Rig.W w = find(Json.integer(m.get("f"), 0), Json.num(m.get("x"), 0), Json.num(m.get("y"), 0)); if (w != null) { w.dbl(); Main.rig.tick(); } }
        if (m.containsKey("wh")) {
            Rig.W w = find(Json.integer(m.get("f"), 0), Json.num(m.get("x"), 0), Json.num(m.get("y"), 0));
            int s = (int) Math.signum(Json.num(m.get("wh"), 0));
            if (w != null && s != 0) { w.wheel(s, null); Main.rig.tick(); }
        }
        if (m.containsKey("lib")) {
            String what = Json.str(m.get("lib"), "");
            int i = Json.integer(m.get("i"), -1);
            if (what.equals("load") && i >= 0 && i < App.library.size()) App.loadTrack("B".equals(m.get("deck")) ? App.B : App.A, App.library.get(i));
            if (what.equals("demo")) App.loadDemos();
            c.libSig = Long.MIN_VALUE;
        }
        if (m.containsKey("ping")) to(c, Json.str(Json.o("t", "pong", "ping", m.get("ping"))));
        if (m.containsKey("p") || m.containsKey("dbl") || m.containsKey("wh")) { c.nextAt = Math.min(c.nextAt, EN.nowMs() + 8); }
    }

    private static Rig.W find(int face, double x, double y) {
        if (!Main.ready || face < 0 || face > 2 || x < 0 || x > Rig.FW || y < 0 || y > Rig.FH) return null;
        List<Rig.W> ws = Main.rig.faces[face].ws;
        for (int i = ws.size() - 1; i >= 0; i--) if (ws.get(i).hit(x, y)) return ws.get(i);
        return null;
    }
    /** a finger: d = down, m = move, u = up, c = lost (released where it was) */
    private static void pointer(Client c, String kind, int finger, int face, double x, double y) {
        if (!Main.ready) return;
        if (kind.equals("d")) {
            Object[] old = c.caps.remove(finger);
            if (old != null) release((Rig.W) old[1], (double) old[2], (double) old[3]);
            Rig.W w = find(face, x, y);
            if (w == null || c.caps.size() >= 10) return;
            for (Client o : clients.values()) for (Object[] h : o.caps.values()) if (h[1] == w) return;       // already under another finger
            c.caps.put(finger, new Object[] {face, w, x, y});
            w.down = true;
            w.press(x, y, ev(MouseEvent.MOUSE_PRESSED, x, y));
            return;
        }
        Object[] h = c.caps.get(finger);
        if (h == null) return;
        Rig.W w = (Rig.W) h[1];
        if (kind.equals("m")) { h[2] = x; h[3] = y; w.drag(x, y, ev(MouseEvent.MOUSE_DRAGGED, x, y)); }
        else { c.caps.remove(finger); release(w, kind.equals("u") ? x : (double) h[2], kind.equals("u") ? y : (double) h[3]); }
    }
    private static void release(Rig.W w, double x, double y) { w.down = false; w.release(x, y, ev(MouseEvent.MOUSE_RELEASED, x, y)); }
    /** the controls read the screen position of the mouse for relative moves: one face unit = one pixel */
    private static MouseEvent ev(int id, double x, double y) {
        return new MouseEvent(Main.rig, id, System.currentTimeMillis(), 0, (int) Math.round(x), (int) Math.round(y), (int) Math.round(x), (int) Math.round(y), 1, false, MouseEvent.BUTTON1);
    }

    /* ---------------------------------------------------------------- pictures for the remotes */
    private static double tickNext;
    static void tick() {
        if (clients.isEmpty() || !Main.ready) return;
        double now = EN.nowMs();
        if (now < tickNext) return;
        long t0 = System.nanoTime();
        for (Client c : clients.values()) {
            if (!c.ready || c.sent - c.acked >= 2 || now < c.nextAt) continue;
            try { frame(c, now); } catch (RuntimeException e) { App.log("(!) пульт: " + e); c.nextAt = now + 1000; }
            library(c);
        }
        long dt = System.nanoTime() - t0;
        paintNs += dt; paintN++;
        tickNext = EN.nowMs() + Math.min(dt / 1e6 * 2, 250);          // at most a third of the time of the window goes to the remotes
    }

    private static void frame(Client c, double now) {
        Rig rig = Main.rig;
        double sc = c.scale;
        int W = (int) Math.ceil(Rig.FW * sc), H = (int) Math.ceil(Rig.FH * sc);
        StringBuilder sb = null;
        for (int i = 0; i < 3; i++) {
            if ((c.mask & (1 << i)) == 0) continue;
            Rig.Face f = rig.faces[i];
            List<Rectangle> dirty = new ArrayList<>();
            boolean whole = c.img[i] == null;
            if (whole) {
                c.img[i] = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
                if (c.bg[i] == null) {
                    c.bg[i] = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
                    Graphics2D b = c.bg[i].createGraphics();
                    Rig.hints(b); b.scale(sc, sc);
                    Rig.faceBase(b, f);
                    for (Consumer<Graphics2D> d : f.deco) d.accept(b);
                    b.dispose();
                }
                dirty.add(new Rectangle(0, 0, W, H));
            }
            for (Rig.Dyn d : f.dyn) {
                long v = d.sig.getAsLong();
                Long o = c.sigs.put(d, v);
                if (!whole && (o == null || o != v)) { if (hold(c, d, d.box, now)) c.sigs.put(d, o); else add(dirty, d.box, sc, W, H); }
            }
            for (Rig.W w : f.ws) {
                long v = w.sig();
                Long o = c.sigs.put(w, v);
                if (w instanceof Rig.Jog jg) {
                    long r = jg.ringSig();
                    Long ro = c.ring.put(w, r);
                    if (whole) continue;
                    if (ro == null || ro != r) { if (hold(c, w, w.box(), now)) { c.ring.put(w, ro); c.sigs.put(w, o); } else add(dirty, w.box(), sc, W, H); }
                    else if (o == null || o != v) add(dirty, jg.centre(), sc, W, H);
                    continue;
                }
                if (!whole && (o == null || o != v)) { double[] b = w.box(); if (hold(c, w, b, now)) c.sigs.put(w, o); else add(dirty, b, sc, W, H); }
            }
            if (dirty.isEmpty()) continue;
            merge(dirty);
            for (Rectangle r : dirty) {
                paint(c, i, f, r, sc);
                if (sb == null) sb = new StringBuilder(4096).append("{\"t\":\"f\",\"q\":").append(c.sent + 1).append(",\"r\":[");
                else sb.append(',');
                boolean jpg = r.width * r.height > 3000;
                sb.append('[').append(i).append(',').append(r.x).append(',').append(r.y).append(',').append(r.width).append(',').append(r.height).append(",\"").append(jpg ? 'j' : 'p').append("\",\"");
                sb.append(Base64.getEncoder().encodeToString(encode(c.img[i].getSubimage(r.x, r.y, r.width, r.height), jpg))).append("\"]");
            }
        }
        if (sb == null) return;
        sb.append("]}");
        c.sent++; c.frames++;
        to(c, sb.toString());
    }
    /** large pieces (jog ring, display) go out at most 12 times a second; small ones (lamps, meters) with every frame */
    private static boolean hold(Client c, Object key, double[] box, double now) {
        if (box[2] * box[3] < 12000) return false;
        Double last = c.bigAt.get(key);
        if (last != null && now - last < 80) return true;
        c.bigAt.put(key, now);
        return false;
    }
    private static void add(List<Rectangle> l, double[] b, double sc, int W, int H) {
        int x0 = Math.max(0, (int) Math.floor(b[0] * sc) - 1), y0 = Math.max(0, (int) Math.floor(b[1] * sc) - 1);
        int x1 = Math.min(W, (int) Math.ceil((b[0] + b[2]) * sc) + 1), y1 = Math.min(H, (int) Math.ceil((b[1] + b[3]) * sc) + 1);
        if (x1 > x0 && y1 > y0) l.add(new Rectangle(x0, y0, x1 - x0, y1 - y0));
    }
    /** rectangles that touch become one: every pixel is painted and sent once */
    private static void merge(List<Rectangle> l) {
        boolean again = true;
        while (again) {
            again = false;
            for (int a = 0; a < l.size() && !again; a++) for (int b = a + 1; b < l.size(); b++) {
                if (l.get(a).intersects(l.get(b))) { l.set(a, l.get(a).union(l.get(b))); l.remove(b); again = true; break; }
            }
        }
    }
    private static void paint(Client c, int i, Rig.Face f, Rectangle r, double sc) {
        Graphics2D q = c.img[i].createGraphics();
        q.setClip(r.x, r.y, r.width, r.height);
        q.drawImage(c.bg[i], 0, 0, null);
        Rig.hints(q);
        q.scale(sc, sc);
        Rectangle2D lc = new Rectangle2D.Double(r.x / sc - 1, r.y / sc - 1, r.width / sc + 2, r.height / sc + 2);
        for (Rig.Dyn d : f.dyn) if (lc.intersects(d.box[0], d.box[1], d.box[2], d.box[3])) d.p.accept(q);
        for (Rig.W w : f.ws) { double[] b = w.box(); if (lc.intersects(b[0], b[1], b[2], b[3])) w.paint(q); }
        q.dispose();
    }
    private static byte[] encode(BufferedImage im, boolean jpg) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(im.getWidth() * im.getHeight() / 6 + 512);
            if (!jpg) { ImageIO.write(im, "png", out); return out.toByteArray(); }
            if (jpeg == null) {
                jpeg = ImageIO.getImageWritersByFormatName("jpeg").next();
                jpegParam = jpeg.getDefaultWriteParam();
                jpegParam.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                jpegParam.setCompressionQuality(0.82f);
            }
            try (MemoryCacheImageOutputStream o = new MemoryCacheImageOutputStream(out)) {
                jpeg.setOutput(o);
                jpeg.write(null, new IIOImage(im, null, null), jpegParam);
            }
            return out.toByteArray();
        } catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    /** track list for the remote: sent when it changed */
    private static void library(Client c) {
        long s = App.library.size() * 31L + (App.A.track == null ? 0 : System.identityHashCode(App.A.track)) * 7L + (App.B.track == null ? 0 : System.identityHashCode(App.B.track));
        for (App.Track t : App.library) s = s * 31 + t.name.hashCode();
        if (s == c.libSig) return;
        c.libSig = s;
        List<Object> l = new ArrayList<>();
        for (App.Track t : App.library) l.add(Json.o("n", t.name, "bpm", t.bpm, "d", t.buffer == null ? 0 : t.buffer.duration));
        to(c, Json.str(Json.o("t", "lib", "l", l, "a", App.library.indexOf(App.A.track), "b", App.library.indexOf(App.B.track))));
    }

    /* ---------------------------------------------------------------- the "Remote" tab */
    private static JCheckBox cRemote, cRtp;
    private static JSpinner sPort, sRtpPort;
    private static JTextField tPin, tName;
    private static JLabel lRemote, lClients, lRtp, lPeers;
    private static boolean filling;

    static JComponent panel() {
        load();
        JPanel p = new UI.VPanel();
        p.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        cRemote = UI.check("Разрешить пульт в локальной сети");
        sPort = new JSpinner(new SpinnerNumberModel(remotePort, 1024, 65535, 1));
        sPort.setEditor(new JSpinner.NumberEditor(sPort, "#"));
        tPin = new JTextField(pin, 8);
        JButton bPin = UI.btn("Новый PIN", "");
        for (JComponent c : new JComponent[] {sPort, tPin}) { c.setPreferredSize(new Dimension(84, 24)); c.setMaximumSize(new Dimension(84, 24)); }
        lRemote = UI.label(""); lRemote.setFont(UI.monoFont(13f, Font.BOLD));
        lClients = UI.note("");
        p.add(UI.row(UI.head("ПУЛЬТ — ТЕЛЕФОН ИЛИ ПЛАНШЕТ")));
        p.add(UI.row(cRemote, Box.createHorizontalStrut(14), UI.label("Порт"), sPort, Box.createHorizontalStrut(10), UI.label("PIN"), tPin, bPin));
        p.add(UI.row(lRemote));
        p.add(UI.row(lClients));
        p.add(UI.row(UI.note("<html>Телефон или планшет в той же сети Wi-Fi показывает этот же пульт и управляет им; звук считает и выводит этот компьютер. "
            + "Откройте адрес в браузере телефона или в приложении DJM800 для Android («Пульт для компьютера» находит компьютер само), введите PIN. "
            + "На планшете виден весь пульт, на телефоне — по страницам: DECK A, MIXER, DECK B. Одновременно — до 4 пультов.<br>"
            + "Соединение не шифруется: включайте пульт только в своей сети. "
            + (App.WIN ? "При первом включении Windows спросит разрешение брандмауэра — отметьте «Частные сети»." : App.MAC ? "Если включён брандмауэр macOS, он спросит разрешение на входящие подключения — разрешите." : "")
            + "</html>")));
        cRtp = UI.check("Принимать RTP-MIDI (сетевой MIDI)");
        sRtpPort = new JSpinner(new SpinnerNumberModel(rtpPort, 1024, 65534, 2));
        sRtpPort.setEditor(new JSpinner.NumberEditor(sRtpPort, "#"));
        sRtpPort.setPreferredSize(new Dimension(84, 24)); sRtpPort.setMaximumSize(new Dimension(84, 24));
        tName = new JTextField(rtpName, 16);
        tName.setPreferredSize(new Dimension(200, 24)); tName.setMaximumSize(new Dimension(200, 24));
        lRtp = UI.label(""); lRtp.setFont(UI.monoFont(13f, Font.BOLD));
        lPeers = UI.note("");
        p.add(Box.createVerticalStrut(8));
        p.add(UI.row(UI.head("RTP-MIDI — MIDI ПО СЕТИ")));
        p.add(UI.row(cRtp, Box.createHorizontalStrut(14), UI.label("Порт"), sRtpPort, Box.createHorizontalStrut(10), UI.label("Имя сессии"), tName));
        p.add(UI.row(lRtp));
        p.add(UI.row(lPeers));
        p.add(UI.row(UI.note("<html>Программа отвечает на приглашения любых источников RTP-MIDI; их сообщения назначаются так же, как у USB-контроллера (MIDI / KEY LEARN). "
            + "<b>Mac</b>: Audio MIDI Setup → Окно → Показать MIDI-студию → значок сети: сессия появится в «Каталоге», нажмите «Подключить». "
            + "<b>iPad / iPhone</b>: в приложении-контроллере выберите эту сессию в списке сетевых MIDI. "
            + "<b>Windows</b>: программа rtpMIDI — сессия видна в Directory; если нет, добавьте вручную адрес и порт, показанные выше. "
            + "Занято два порта UDP: указанный и следующий. MIDI из программы наружу пока не отправляется.</html>")));
        p.add(Box.createVerticalGlue());
        Runnable changed = () -> {
            if (filling) return;
            remoteOn = cRemote.isSelected(); rtpOn = cRtp.isSelected();
            remotePort = (Integer) sPort.getValue(); rtpPort = (Integer) sRtpPort.getValue();
            String np = tPin.getText().replaceAll("[^0-9A-Za-z]", "");
            if (np.length() >= 4) pin = np.length() > 16 ? np.substring(0, 16) : np;
            rtpName = tName.getText().trim();
            save(); apply(); refresh();
        };
        cRemote.addActionListener(e -> changed.run()); cRtp.addActionListener(e -> changed.run());
        sPort.addChangeListener(e -> changed.run()); sRtpPort.addChangeListener(e -> changed.run());
        tPin.addActionListener(e -> changed.run()); tName.addActionListener(e -> changed.run());
        java.awt.event.FocusAdapter fa = new java.awt.event.FocusAdapter() { @Override public void focusLost(java.awt.event.FocusEvent e) { changed.run(); } };
        tPin.addFocusListener(fa); tName.addFocusListener(fa);
        bPin.addActionListener(e -> { tPin.setText(newPin()); changed.run(); });
        refresh();
        return UI.scroll(p);
    }
    /** settings from outside the tab (test port) */
    static void set(Map<String, Object> m) {
        if (m.containsKey("remote")) remoteOn = Json.bool(m.get("remote"));
        if (m.containsKey("rtp")) rtpOn = Json.bool(m.get("rtp"));
        if (m.containsKey("port")) remotePort = Json.integer(m.get("port"), remotePort);
        if (m.containsKey("rtpPort")) rtpPort = Json.integer(m.get("rtpPort"), rtpPort);
        if (m.containsKey("pin")) pin = Json.str(m.get("pin"), pin);
        if (m.containsKey("rtpName")) rtpName = Json.str(m.get("rtpName"), rtpName);
        save(); apply(); refresh();
    }
    static Map<String, Object> dump() {
        List<Object> cl = new ArrayList<>();
        for (Client c : clients.values()) cl.add(Json.o("id", c.id, "addr", c.addr, "scale", c.scale, "mask", c.mask, "frames", c.frames, "bytes", c.bytes, "touches", c.touches, "held", c.caps.size(), "wait", c.sent - c.acked));
        return Json.o("remote", remoteOn, "rtp", rtpOn, "port", remotePort, "rtpPort", rtpPort, "pin", pin, "rtpName", rtpName, "status", status, "clients", cl, "addresses", addresses(),
            "paintMs", paintN == 0 ? 0 : paintNs / 1e6 / paintN, "lRemote", lRemote == null ? "" : lRemote.getText(), "lClients", lClients == null ? "" : lClients.getText(),
            "lRtp", lRtp == null ? "" : lRtp.getText(), "lPeers", lPeers == null ? "" : lPeers.getText());
    }

    static void refresh() {
        if (cRemote == null) return;
        filling = true;
        try {
            cRemote.setSelected(remoteOn); cRtp.setSelected(rtpOn);
            if (!sPort.getValue().equals(remotePort)) sPort.setValue(remotePort);
            if (!sRtpPort.getValue().equals(rtpPort)) sRtpPort.setValue(rtpPort);
            if (!tPin.isFocusOwner() && !tPin.getText().equals(pin)) tPin.setText(pin);
            if (!tName.isFocusOwner() && !tName.getText().equals(rtpName)) tName.setText(rtpName);
        } finally { filling = false; }
        Map<String, Object> r = Json.obj(status.get("remote")), t = Json.obj(status.get("rtp"));
        Color ok = new Color(0x6be07a), warn = new Color(0xffb347), off = UI.MUTED;
        List<String> ips = addresses();
        String rerr = r == null ? "" : Json.str(r.get("err"), ""), terr = t == null ? "" : Json.str(t.get("err"), "");
        boolean ron = r != null && Json.bool(r.get("on")), ton = t != null && Json.bool(t.get("on"));
        if (!remoteOn) { lRemote.setText("выключен — в сети ничего не открыто"); lRemote.setForeground(off); }
        else if (!rerr.isEmpty()) { lRemote.setText("(!) " + rerr); lRemote.setForeground(warn); }
        else if (!ron) { lRemote.setText("включается…"); lRemote.setForeground(off); }
        else {
            StringBuilder b = new StringBuilder();
            for (String ip : ips) b.append(b.length() > 0 ? "   или   " : "").append("http://").append(ip).append(':').append(Json.integer(r.get("port"), remotePort));
            lRemote.setText(ips.isEmpty() ? "(!) у компьютера нет адреса в локальной сети" : b + "      PIN " + pin);
            lRemote.setForeground(ips.isEmpty() ? warn : ok);
        }
        StringBuilder cs = new StringBuilder();
        for (Client c : clients.values()) cs.append(cs.length() > 0 ? ", " : "").append(c.addr);
        lClients.setText(!remoteOn ? " " : clients.isEmpty() ? "Пульты не подключены." : "Подключено пультов: " + clients.size() + " (" + cs + ")");
        if (!rtpOn) { lRtp.setText("выключен"); lRtp.setForeground(off); }
        else if (!terr.isEmpty()) { lRtp.setText("(!) " + terr); lRtp.setForeground(warn); }
        else if (!ton) { lRtp.setText("включается…"); lRtp.setForeground(off); }
        else {
            int port = Json.integer(t.get("port"), rtpPort);
            lRtp.setText("сессия «" + Json.str(t.get("name"), "") + "»   " + (ips.isEmpty() ? "порт " : ips.get(0) + ":") + port
                + (Json.bool(t.get("mdns")) ? "   — объявлена в сети (Bonjour)" : "   — не объявлена (порт 5353 недоступен): добавьте по адресу"));
            lRtp.setForeground(ok);
        }
        StringBuilder ps = new StringBuilder();
        if (t != null) for (Object o : Json.arr(t.get("peers"))) { Map<String, Object> x = Json.obj(o); if (x != null) ps.append(ps.length() > 0 ? ", " : "").append(Json.str(x.get("name"), "?")).append(" (").append(Json.str(x.get("addr"), "")).append(")"); }
        lPeers.setText(!rtpOn ? " " : ps.length() == 0 ? "Никто не подключён." : "Подключены: " + ps);
    }
}
