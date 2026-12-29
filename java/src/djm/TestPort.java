package djm;

import djm.App.Deck;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;

/**
 * Remote control for the automated checks (option --test-port N, 127.0.0.1 only, off in normal use).
 * One JSON object per line in, one JSON object per line out. Every command runs on the event thread.
 */
final class TestPort {
    private TestPort() {}

    static void start(int port) {
        Thread t = new Thread(() -> {
            try (ServerSocket ss = new ServerSocket(port, 4, InetAddress.getLoopbackAddress())) {
                while (true) {
                    Socket s = ss.accept();
                    Thread c = new Thread(() -> serve(s), "test-client");
                    c.setDaemon(true); c.start();
                }
            } catch (Exception e) {
                System.err.println("test port: " + e);
            }
        }, "test-port");
        t.setDaemon(true); t.start();
    }
    private static void serve(Socket s) {
        try (s; BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)); OutputStream out = s.getOutputStream()) {
            String line;
            while ((line = in.readLine()) != null) {
                final Map<String, Object> cmd = Json.obj(Json.tryParse(line));
                final Object[] res = new Object[1];
                if (cmd == null) res[0] = Json.o("err", "bad json");
                else {
                    try { SwingUtilities.invokeAndWait(() -> { try { res[0] = run(cmd); } catch (Throwable e) { res[0] = Json.o("err", String.valueOf(e)); } }); }
                    catch (Exception e) { res[0] = Json.o("err", String.valueOf(e)); }
                }
                out.write((Json.str(res[0]) + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (Exception e) { /* client went away */ }
    }
    private static Map<String, Object> deck(Deck d) {
        return Json.o("has", d.buffer != null, "playing", d.playing, "pos", d.pos, "cue", d.cue, "bpm", d.bpm, "name", d.name, "dur", d.buffer == null ? 0 : d.buffer.duration,
            "loopOn", d.loopOn, "reverse", d.reverse, "vinyl", d.vinyl, "tempoV", d.tempoV, "tempoRange", d.tempoRange, "rate", App.rateFactor(d), "hot", Json.a(d.hot[0], d.hot[1], d.hot[2]), "mem", d.mem.size(), "bend", d.bend, "pending", d.pending == null ? "" : d.pending.name, "jogSens", d.jogSens, "jogAcc", d.jogAcc);
    }
    private static void mouse(java.awt.Component c, int id, Point p, int clicks) {
        c.dispatchEvent(new MouseEvent(c, id, System.currentTimeMillis(), id == MouseEvent.MOUSE_RELEASED ? 0 : MouseEvent.BUTTON1_DOWN_MASK, p.x, p.y, p.x, p.y, clicks, false, MouseEvent.BUTTON1));
    }
    static Object run(Map<String, Object> m) throws Exception {
        String c = Json.str(m.get("c"), ""), key = Json.str(m.get("key"), "");
        switch (c) {
            case "state" -> {
                List<Object> log = new ArrayList<>(App.logLines.subList(Math.max(0, App.logLines.size() - Json.integer(m.get("log"), 12)), App.logLines.size()));
                Map<String, Object> r = Json.o("ready", Main.ready, "open", EN.open, "running", Dev.running(), "starting", Dev.starting, "err", Dev.err, "status", Dev.statusText, "stats", Dev.statsText,
                    "targets", App.MT.size(), "maps", Midi.maps.size(), "lib", App.library.size(), "recOn", Dev.recOn, "recName", Dev.recName, "recDir", Dev.recDir, "recFiles", Dev.recFiles,
                    "limOn", App.limOn, "limDb", App.limDb, "limGr", App.limGr, "learn", Midi.learnTarget, "learnArg", Midi.learnArg, "monitor", Midi.monitor, "log", log, "devs", Dev.devs.size(),
                    "api", Dev.api, "dev", Dev.dev, "engine", EN.stats, "warn", new ArrayList<Object>(Dev.warn), "micStream", Dev.micStream, "settings", String.valueOf(Store.file));
                if (Main.ready) {
                    r.put("A", deck(App.A)); r.put("B", deck(App.B));
                    r.put("meters", Json.a(App.meters[0].k, App.meters[1].k, App.meters[2].k, App.meters[3].k, App.mL.k, App.mR.k));
                    r.put("fx", Json.o("on", App.fxOn, "type", App.fxType, "ch", App.fxCh, "beat", App.fxBeat, "bpm", App.fxBpmNow(), "ms", App.fxTimeSec() * 1000, "auto", App.fxAuto));
                    r.put("duck", App.deckBus.gain.v);
                    r.put("mix", Json.o("cue", Json.a(App.cueOn[0], App.cueOn[1], App.cueOn[2], App.cueOn[3]), "color", App.colorMode, "mic", App.micMode, "mcue", App.mcue, "scale", Main.rig.scale));
                    r.put("pk", Json.a(Dev.pk[0], Dev.pk[1], Dev.pk[2], Dev.pk[3], Dev.pk[4]));
                }
                return r;
            }
            case "get" -> {
                if (App.ctl.containsKey(key)) return Json.o("v", App.ctl.get(key).v);
                if (App.sws.containsKey(key)) return Json.o("v", App.sws.get(key).v);
                return Json.o("err", "no control " + key);
            }
            case "ctl" -> { App.ctl.get(key).set(Json.num(m.get("v"), 0)); return Json.o("v", App.ctl.get(key).v); }
            case "sw" -> { App.sws.get(key).set(Json.integer(m.get("v"), 0)); return Json.o("v", App.sws.get(key).v); }
            case "act" -> { App.acts.get(key).run(); return Json.o("ok", true); }
            case "fire" -> { App.Target t = App.MT.get(key); if (t.fire != null) t.fire.run(); else if (Json.bool(m.get("up"))) t.up.run(); else t.down.run(); return Json.o("ok", true); }
            case "targets" -> { return Json.o("keys", new ArrayList<Object>(App.MT.keySet())); }
            case "click", "press", "release", "drag", "move" -> {                    // real mouse events on the painted rig
                Point p = Main.rig.centreOf(key);
                if (p == null) return Json.o("err", "no widget " + key);
                p.translate(Json.integer(m.get("dx"), 0), Json.integer(m.get("dy"), 0));
                if (c.equals("click") || c.equals("press")) mouse(Main.rig, MouseEvent.MOUSE_PRESSED, p, Json.integer(m.get("n"), 1));
                if (c.equals("drag")) {
                    Point q = Main.rig.centreOf(key);
                    mouse(Main.rig, MouseEvent.MOUSE_PRESSED, q, 1);
                    for (int i = 1; i <= 8; i++) mouse(Main.rig, MouseEvent.MOUSE_DRAGGED, new Point(q.x + (p.x - q.x) * i / 8, q.y + (p.y - q.y) * i / 8), 0);
                    mouse(Main.rig, MouseEvent.MOUSE_RELEASED, p, 1);
                }
                if (c.equals("move")) mouse(Main.rig, MouseEvent.MOUSE_DRAGGED, p, 0);
                if (c.equals("click") || c.equals("release")) mouse(Main.rig, MouseEvent.MOUSE_RELEASED, p, 1);
                return Json.o("ok", true, "x", p.x, "y", p.y);
            }
            case "midi" -> { List<Object> d = Json.arr(m.get("d")); int[] b = new int[d.size()]; for (int i = 0; i < b.length; i++) b[i] = Json.integer(d.get(i), 0); Midi.handleMidi("test", b); return Json.o("monitor", Midi.monitor); }
            case "key" -> {
                String code = Json.str(m.get("code"), ""), mods = Json.str(m.get("mods"), "");
                boolean used = Json.bool(m.get("up")) ? Midi.keyUp(code) : Midi.keyDown(code, mods, false);
                return Json.o("used", used, "monitor", Midi.monitor);
            }
            case "vk" -> {                                                    // a real key event through the window's key handler
                int code = Json.integer(m.get("code"), 0), mod = Json.integer(m.get("mod"), 0);
                java.awt.event.KeyEvent e = new java.awt.event.KeyEvent(Main.frame, Json.bool(m.get("up")) ? java.awt.event.KeyEvent.KEY_RELEASED : java.awt.event.KeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(), mod, code, java.awt.event.KeyEvent.CHAR_UNDEFINED);
                return Json.o("used", Midi.onKey(e), "monitor", Midi.monitor);
            }
            case "learn" -> { if (m.containsKey("mode")) Main.setLearn(Json.bool(m.get("mode"))); if (!key.isEmpty()) Midi.learnStart(key, Json.bool(m.get("add"))); return Json.o("target", Midi.learnTarget); }
            case "maps" -> { List<Object> l = new ArrayList<>(); for (Midi.M x : Midi.maps) l.add(Midi.cleanMap(x)); return Json.o("maps", l, "opt", Midi.optJson()); }
            case "mapsClear" -> { Midi.clearAll(); return Json.o("ok", true); }
            case "mapsImport" -> { return Json.o("n", Midi.importText(Json.str(m.get("text"), ""))); }
            case "mapsExport" -> { return Json.o("text", Json.str(Midi.exportObj())); }
            case "demo" -> { App.loadDemos(); return Json.o("ok", true); }
            case "add" -> { List<File> f = new ArrayList<>(); for (Object o : Json.arr(m.get("files"))) f.add(new File(String.valueOf(o))); App.addFiles(f, "A".equals(m.get("deck")) ? App.A : "B".equals(m.get("deck")) ? App.B : null); return Json.o("ok", true); }
            case "load" -> { App.loadTrack("B".equals(m.get("deck")) ? App.B : App.A, App.library.get(Json.integer(m.get("i"), 0))); return Json.o("ok", true); }
            /* 15.3: the browser. Sets (all optional): "click" = a click on the head of that column; "sort" + "desc";
               "q", "genre", "key", "status", "bpmLo", "bpmHi" = search and filters; "show" / "hide" = one column;
               "cols" = the shown columns in order. Answers what the table shows: the columns, the first "rows" rows
               (default 50), the numbers of tracks, and how long one new pass through the collection takes. */
            case "browse" -> {
                if (m.containsKey("click")) Main.libSortBy(Json.str(m.get("click"), ""));
                if (m.containsKey("sort")) Main.libSortSet(Json.str(m.get("sort"), ""), Json.bool(m.get("desc")));
                if (m.containsKey("q") || m.containsKey("genre") || m.containsKey("key") || m.containsKey("status") || m.containsKey("bpmLo") || m.containsKey("bpmHi"))
                    Main.libFilter(m.containsKey("q") ? Json.str(m.get("q"), "") : null, m.containsKey("genre") ? Json.str(m.get("genre"), "") : null, m.containsKey("key") ? Json.str(m.get("key"), "") : null,
                        m.containsKey("status") ? Json.str(m.get("status"), "") : null, m.containsKey("bpmLo") ? Json.num(m.get("bpmLo"), 0) : -1, m.containsKey("bpmHi") ? Json.num(m.get("bpmHi"), 0) : -1);
                if (m.containsKey("show")) Main.colShow(Json.str(m.get("show"), ""), true);
                if (m.containsKey("hide")) Main.colShow(Json.str(m.get("hide"), ""), false);
                if (m.containsKey("cols")) { List<String> ids = new ArrayList<>(); for (Object o : Json.arr(m.get("cols"))) ids.add(String.valueOf(o)); Main.colsSet(ids, null); Main.colsSave(); Main.libTable.getTableHeader().repaint(); }
                javax.swing.JTable tb = Main.libTable;
                List<Object> cols = new ArrayList<>(), heads = new ArrayList<>(), widths = new ArrayList<>(), rows = new ArrayList<>(), names = new ArrayList<>(), sel = new ArrayList<>();
                for (int ci = 0; ci < tb.getColumnCount(); ci++) {
                    cols.add(String.valueOf(tb.getColumnModel().getColumn(ci).getIdentifier())); widths.add(tb.getColumnModel().getColumn(ci).getWidth());
                    java.awt.Component hc = tb.getTableHeader().getDefaultRenderer().getTableCellRendererComponent(tb, tb.getColumnModel().getColumn(ci).getHeaderValue(), false, false, -1, ci);
                    heads.add(hc instanceof javax.swing.JLabel jl ? jl.getText() : "");
                }
                long t0 = System.nanoTime();
                Lib.rev++;
                List<App.Track> list = App.libList();
                double ms = (System.nanoTime() - t0) / 1e6;
                int lim = Math.min(list.size(), Json.integer(m.get("rows"), 50));
                for (int r = 0; r < lim; r++) { List<Object> row = new ArrayList<>(); for (int ci = 0; ci < tb.getColumnCount(); ci++) row.add(String.valueOf(tb.getValueAt(r, ci))); rows.add(row); names.add(list.get(r).name); }
                for (int r : tb.getSelectedRows()) if (sel.size() < 200) sel.add(r);
                List<Object> genres = new ArrayList<>();
                javax.swing.JComboBox<?> gc = Main.filterBox("genre");
                for (int i = 0; gc != null && i < gc.getItemCount(); i++) genres.add(String.valueOf(gc.getItemAt(i) instanceof UI.Opt o ? o.t() : gc.getItemAt(i)));
                return Json.o("cols", cols, "heads", heads, "widths", widths, "sort", App.libSort, "desc", App.libDesc, "n", list.size(), "total", Lib.base().size(), "library", App.library.size(),
                    "rows", rows, "names", names, "sel", sel, "cursor", App.libSel, "q", App.libQuery, "genre", App.fGenre, "key", App.fKey, "status", App.fStatus, "bpmLo", App.fBpmLo, "bpmHi", App.fBpmHi,
                    "genres", genres, "count", Main.libCountText(), "upEnabled", Main.libBtn.get("up").isEnabled(), "ms", ms, "saving", Lib.saving(), "writes", Lib.writes, "saveErr", String.valueOf(Lib.saveError()),
                    "heapMb", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0);
            }
            /* 15.3: the waveform of track i as the library gives it to a deck (thousandths) */
            case "wave" -> {
                int i = Json.integer(m.get("i"), 0);
                if (i < 0 || i >= App.library.size()) return Json.o("err", "no track " + i);
                List<Object> v = new ArrayList<>();
                for (float x : Lib.peaks(App.library.get(i))) v.add((double) Math.round(x * 1000));
                return Json.o("peaks", v, "slot", App.library.get(i).wave);
            }
            case "lib" -> {
                if (Json.bool(m.get("brief"))) return Json.o("n", App.library.size(), "playlists", Lib.playlists.size(), "sel", App.libSel, "file", String.valueOf(Lib.file), "lacking", Lib.lacking().size());
                List<Object> l = new ArrayList<>();
                for (App.Track t : App.library) l.add(Json.o("name", t.name, "bpm", t.bpm, "dur", t.buffer.duration, "live", t.buffer.id != 0, "id", t.buffer.id, "missing", t.missing, "stale", t.stale,
                    "key", t.buffer.key, "cam", t.buffer.camelot, "keyConf", t.buffer.keyConf, "lufs", Double.isNaN(t.buffer.lufs) ? null : (Object) t.buffer.lufs, "peakDb", Double.isNaN(t.buffer.peakDb) ? null : (Object) t.buffer.peakDb,
                    "tags", t.buffer.tags, "an", t.buffer.an, "keyText", t.keyText(), "loudText", t.loudText(), "bpmText", t.bpmText(), "tip", String.valueOf(t.tip()),
                    "path", t.file == null ? "" : t.file.getPath(), "peaks", Lib.peaks(t).length, "uid", (double) t.id, "wave", t.wave, "cue", t.buffer.cue, "mb", Lib.bytes(t) / 1048576.0));
                List<Object> cols = new ArrayList<>(), row0 = new ArrayList<>();
                if (Main.libTable != null) for (int ci = 0; ci < Main.libTable.getColumnCount(); ci++) { cols.add(Main.libTable.getColumnName(ci)); row0.add(Main.libTable.getRowCount() > 0 ? String.valueOf(Main.libTable.getValueAt(0, ci)) : ""); }
                return Json.o("cols", cols, "row0", row0, "filling", Lib.filling, "lacking", Lib.lacking().size(), "anBtn", Main.libBtn.get("an").isVisible() ? Main.libBtn.get("an").getText() : "", "lib", l, "sel", App.libSel, "liveMb", Lib.liveBytes() / 1048576.0, "budgetMb", Lib.budget / 1048576.0, "file", String.valueOf(Lib.file));
            }
            /* 12.4: playlists. "do": show / create / rename / delete / add / remove / move through the library itself;
               "press": a button of the library panel (the same listeners as the mouse); "rows": select rows of the track table */
            case "pl" -> {
                String a = Json.str(m.get("do"), ""), name = Json.str(m.get("name"), "");
                Lib.Playlist pl = Lib.byName(name);
                List<App.Track> ts = new ArrayList<>();
                for (Object o : Json.arr(m.get("tracks"))) { int i = Json.integer(o, -1); if (i >= 0 && i < App.library.size()) ts.add(App.library.get(i)); }
                if (m.containsKey("list")) Main.plList.setSelectedIndex(Json.integer(m.get("list"), 0));
                if (m.containsKey("rows")) { List<Integer> rows = new ArrayList<>(); for (Object o : Json.arr(m.get("rows"))) rows.add(Json.integer(o, -1)); Main.libSelect(rows); }
                if (m.containsKey("ask")) Main.askName = Json.str(m.get("ask"), "");
                switch (a) {
                    case "show" -> Lib.show(pl);
                    case "create" -> Lib.create(name);
                    case "rename" -> Lib.rename(pl, Json.str(m.get("to"), ""));
                    case "delete" -> Lib.delete(pl);
                    case "add" -> Lib.add(pl, ts);
                    case "remove" -> Lib.remove(pl, ts);
                    case "move" -> { if (!ts.isEmpty()) Lib.move(pl, ts.get(0), Json.integer(m.get("dir"), 1)); }
                    default -> { }
                }
                List<String> menu = m.containsKey("menu") ? Main.plMenuTest(Json.str(m.get("menu"), "")) : List.of();
                String press = Json.str(m.get("press"), "");
                if (!press.isEmpty()) { javax.swing.JButton b = Main.libBtn.get(press); if (b == null) return Json.o("err", "no button " + press); b.doClick(0); }
                List<Object> lists = new ArrayList<>();
                for (Lib.Playlist p : Lib.playlists) { List<Object> n = new ArrayList<>(); for (App.Track t : p.tracks) n.add(t.name); lists.add(Json.o("name", p.name, "tracks", n)); }
                List<Object> shown = new ArrayList<>(), sel = new ArrayList<>(), rowsNow = new ArrayList<>();
                for (App.Track t : App.libList()) shown.add(t.name);
                for (App.Track t : Main.selTracks()) sel.add(t.name);
                for (int i = 0; i < Main.plList.getModel().getSize(); i++) rowsNow.add(Main.plList.getModel().getElementAt(i));
                return Json.o("view", Lib.view == null ? "" : Lib.view.name, "lists", lists, "shown", shown, "selected", sel, "ui", rowsNow, "uiSel", Main.plList.getSelectedIndex(),
                    "del", Main.libBtn.get("del").getText(), "upEnabled", Main.libBtn.get("up").isEnabled(), "menu", new ArrayList<Object>(menu));
            }
            case "eng" -> { Map<String, Object> e = EN.stats; return e == null ? Json.o("tracks", -1.0) : Json.o("tracks", e.get("tracks"), "trackMb", e.get("trackMb"), "analysed", e.get("analysed"), "faults", e.get("faults"), "xr", e.get("xr")); }
            case "budget" -> { Lib.setBudget((long) (Json.num(m.get("mb"), 1024) * 1048576)); return Json.o("budgetMb", Lib.budget / 1048576.0, "liveMb", Lib.liveBytes() / 1048576.0); }
            case "query" -> { App.libQuery = Json.str(m.get("q"), ""); App.libSel = 0; App.libChanged.run(); return Json.o("ok", true); }
            case "seek" -> { Deck d = "B".equals(m.get("deck")) ? App.B : App.A; App.seek(d, Json.num(m.get("t"), 0)); return Json.o("pos", d.pos); }
            case "dev" -> {
                Map<String, Object> s = Json.obj(m.get("set"));
                if (s != null) {
                    if (s.containsKey("api")) Dev.api = Json.str(s.get("api"), ""); if (s.containsKey("dev")) Dev.dev = Json.str(s.get("dev"), ""); if (s.containsKey("dev2")) Dev.dev2 = Json.str(s.get("dev2"), "");
                    if (s.containsKey("rate")) Dev.rate = Json.integer(s.get("rate"), 0); if (s.containsKey("buf")) Dev.buf = Json.integer(s.get("buf"), 0); if (s.containsKey("target")) Dev.target = Json.integer(s.get("target"), 30);
                    if (s.containsKey("in3")) Dev.in3 = Json.str(s.get("in3"), ""); if (s.containsKey("in4")) Dev.in4 = Json.str(s.get("in4"), ""); if (s.containsKey("mic")) Dev.mic = Json.str(s.get("mic"), "");
                    if (s.containsKey("bits")) Dev.bits = Json.integer(s.get("bits"), 16); if (s.containsKey("auto")) Dev.auto = Json.bool(s.get("auto"));
                    Dev.o1.read(Json.obj(s.get("o1"))); Dev.o2.read(Json.obj(s.get("o2")));
                    if (s.containsKey("mode")) Dev.setMode(Json.str(s.get("mode"), ""));
                    if (s.containsKey("dly1")) Dev.setDly(1, Json.integer(s.get("dly1"), 0));
                    if (s.containsKey("dly2")) Dev.setDly(2, Json.integer(s.get("dly2"), 0));
                    if (s.containsKey("lvl2")) Dev.setLvl(2, Json.integer(s.get("lvl2"), 100));
                    if (s.containsKey("defaults")) Dev.defaults();
                    if (s.containsKey("o2off")) Dev.o2.src = "";
                    if (s.containsKey("lim")) App.setLimiter(Json.bool(s.get("lim")));
                    if (s.containsKey("limDb")) App.setLimCeil(Json.num(s.get("limDb"), -0.3));
                    Dev.save(); Dev.route(); Dev.devUi();
                }
                String a = Json.str(m.get("do"), "");
                if (a.equals("start")) Dev.start(); else if (a.equals("stop")) Dev.stop(); else if (a.equals("test")) Dev.test(Json.integer(m.get("k"), 1)); else if (a.equals("rescan")) EN.send("t", "devs", "rescan", true);
                List<Object> names = new ArrayList<>();
                for (Object d : Dev.devs) names.add(Dev.S(d, "api") + "::" + Dev.S(d, "name") + " " + Dev.I(d, "outs") + "/" + Dev.I(d, "ins"));
                return Json.o("settings", Dev.json(), "devs", names, "mode", Dev.modeOf(), "state", Dev.state);
            }
            case "diag" -> { return Dev.diag(); }
            case "devui" -> { return Dev.uiDump(); }
            case "panel" -> { Object dm = Dev.devMain(); if (dm != null) EN.send("t", "panel", "dev", Dev.I(dm, "i")); return Json.o("ok", dm != null); }
            case "rec" -> { if (m.containsKey("src")) Dev.recSource = Json.str(m.get("src"), "master"); Dev.toggleRec(); return Json.o("ok", true); }
            case "recdel" -> { EN.send("t", "recdel", "name", Json.str(m.get("name"), "")); return Json.o("ok", true); }
            case "tone" -> { App.testTone(Json.num(m.get("f"), 880)); return Json.o("ok", true); }
            case "tab" -> { Main.tabs.setSelectedIndex(Json.integer(m.get("i"), 0)); return Json.o("ok", true); }
            case "size" -> { Main.frame.setExtendedState(0); Main.frame.setSize(Json.integer(m.get("w"), 1500), Json.integer(m.get("h"), 900)); Main.frame.validate(); return Json.o("ok", true); }
            case "splash" -> {                                   // 12.5.1: the start animation
                if (Json.bool(m.get("click"))) Splash.click();
                if (m.get("path") != null) return Json.o("shot", Splash.shot(Json.str(m.get("path"), "/tmp/splash.png")));
                if (m.get("screen") != null) {                   // what is really on the screen (not what the window would paint)
                    java.awt.Rectangle all = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration().getBounds();
                    java.awt.Robot rb = new java.awt.Robot();
                    for (int k = 0; k < 40; k++) {                   // a capture during which the frame did not change
                        Object f0 = Splash.state().get("frame");
                        BufferedImage cap = rb.createScreenCapture(all);
                        if (!f0.equals(Splash.state().get("frame"))) continue;
                        ImageIO.write(cap, "png", new File(Json.str(m.get("screen"), "/tmp/screen.png")));
                        return Json.o("frame", f0, "w", all.width, "h", all.height);
                    }
                    return Json.o("frame", -1);
                }
                java.util.List<Object> ic = new java.util.ArrayList<>();
                for (java.awt.Image im : Main.frame.getIconImages()) {
                    BufferedImage b = (BufferedImage) im;
                    ic.add(Json.o("w", b.getWidth(), "h", b.getHeight(), "mid", b.getRGB(b.getWidth() / 2, b.getHeight() / 2) & 0xffffff, "top", b.getRGB(b.getWidth() / 2, b.getHeight() / 8) & 0xffffff, "corner", b.getRGB(0, 0) >>> 24));
                }
                Map<String, Object> r = Splash.state();
                r.put("icons", ic);
                return r;
            }
            case "shot" -> {
                java.awt.Container cp = Main.frame.getContentPane();
                double k = Json.num(m.get("scale"), 1);
                BufferedImage im = new BufferedImage((int) Math.round(cp.getWidth() * k), (int) Math.round(cp.getHeight() * k), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = im.createGraphics();
                g.scale(k, k);
                cp.paint(g);
                g.dispose();
                ImageIO.write(im, "png", new File(Json.str(m.get("path"), "/tmp/shot.png")));
                return Json.o("w", im.getWidth(), "h", im.getHeight());
            }
            case "bench" -> {                                                 // time of one repaint of the rig (software rendering)
                BufferedImage im = new BufferedImage(Main.rig.getWidth(), Main.rig.getHeight(), BufferedImage.TYPE_INT_RGB);
                Graphics2D g = im.createGraphics();
                int n = Json.integer(m.get("n"), 60);
                Main.rig.paint(g);
                long t0 = System.nanoTime();
                for (int i = 0; i < n; i++) Main.rig.paint(g);
                double ms = (System.nanoTime() - t0) / 1e6 / n;
                g.dispose();
                return Json.o("ms", ms, "w", im.getWidth(), "h", im.getHeight());
            }
            case "freeze" -> { Main.rig.frozen = Json.bool(m.get("on")); if (!Main.rig.frozen) Main.rig.all = true; return Json.o("frozen", Main.rig.frozen); }
            case "perf" -> {                                                  // painting load since the last call
                Rig r = Main.rig;
                Object o = Json.o("ticks", (double) r.perfN, "tickMs", r.perfN == 0 ? 0 : r.perfNs / 1e6 / r.perfN, "tickMaxMs", r.perfMax / 1e6, "fullMs", r.fullNs / 1e6, "lagMaxMs", Main.lagMax / 1e6);
                r.perfN = 0; r.perfNs = 0; r.perfMax = 0; Main.lagMax = 0;
                return o;
            }
            case "where" -> {                                                 // a control in face units (the remote works in them)
                for (int i = 0; i < 3; i++) for (Rig.W x : Main.rig.faces[i].ws) if (key.equals(x.key)) return Json.o("f", i, "x", x.x + x.w / 2, "y", x.y + x.h / 2, "w", x.w, "h", x.h);
                return Json.o("err", "no control " + key);
            }
            case "net" -> { if (m.containsKey("set")) Remote.set(Json.obj(m.get("set"))); return Remote.dump(); }
            case "flush" -> { Store.flush(); boolean ok = Lib.flushWait(60000); return Json.o("ok", ok, "writes", Lib.writes, "saveErr", String.valueOf(Lib.saveError())); }
            case "quit" -> { EN.later(50, Main::quit); return Json.o("ok", true); }
            default -> { return Json.o("err", "unknown command " + c); }
        }
    }
}
