package djm;

import djm.EN.N;
import djm.UI.Opt;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.Timer;

/**
 * Sound devices and recording. The engine opens the driver itself (ASIO / WASAPI / DirectSound / MME): two stereo
 * outputs with level and delay, inputs of the interface -> CH3 / CH4 / MIC of the on-screen mixer, master limiter.
 */
final class Dev {
    private Dev() {}

    /* ================= settings ================= */
    static final class Out {
        String src, ch; int lvl = 100, dly = 0;
        Out(String src, String ch) { this.src = src; this.ch = ch; }
        Map<String, Object> json() { return Json.o("src", src, "ch", ch, "lvl", lvl, "dly", dly); }
        void read(Map<String, Object> m) {
            if (m == null) return;
            src = Json.str(m.get("src"), src); ch = Json.str(m.get("ch"), ch);
            lvl = (int) App.clamp(Json.integer(m.get("lvl"), lvl), 0, 100); dly = (int) App.clamp(Json.integer(m.get("dly"), dly), 0, 1000);
        }
    }
    static String api = "", dev = "", dev2 = "", in3 = "", in4 = "", mic = "";
    static int rate, buf, target = 30, bits = 16;
    static boolean auto = true, first = true;
    static Out o1 = new Out("master", "0,1"), o2 = new Out("cue", "2,3");
    static Out out(int k) { return k == 1 ? o1 : o2; }

    static void defaults() {
        api = dev = dev2 = in3 = in4 = mic = "";
        rate = buf = 0; target = 30; bits = 16; auto = true;
        o1 = new Out("master", "0,1"); o2 = new Out("cue", "2,3");
        App.limOn = true; App.limDb = -0.3;
    }
    static void load() {
        Map<String, Object> s = Json.obj(Store.get("dev"));
        first = s == null;
        if (s == null) return;
        api = Json.str(s.get("api"), ""); dev = Json.str(s.get("dev"), ""); dev2 = Json.str(s.get("dev2"), "");
        in3 = Json.str(s.get("in3"), ""); in4 = Json.str(s.get("in4"), ""); mic = Json.str(s.get("mic"), "");
        rate = Json.integer(s.get("rate"), 0); buf = Json.integer(s.get("buf"), 0); target = Json.integer(s.get("target"), 30);
        bits = Json.integer(s.get("bits"), 16) == 24 ? 24 : 16;
        auto = !s.containsKey("auto") || Json.bool(s.get("auto"));
        o1.read(Json.obj(s.get("o1"))); o2.read(Json.obj(s.get("o2")));
        App.limOn = !s.containsKey("lim") || Json.bool(s.get("lim"));
        App.limDb = App.clamp(Json.num(s.get("limDb"), -0.3), -12, 0);
    }
    static Map<String, Object> json() {
        return Json.o("api", api, "dev", dev, "dev2", dev2, "rate", rate, "buf", buf, "target", target, "o1", o1.json(), "o2", o2.json(), "auto", auto,
            "in3", in3, "in4", in4, "mic", mic, "bits", bits, "lim", App.limOn, "limDb", App.limDb);
    }
    static void save() { Store.set("dev", json()); }

    /* ================= state reported by the engine ================= */
    static List<Object> devs = new ArrayList<>(), apis = new ArrayList<>(), liblog = new ArrayList<>();
    static Map<String, Object> state = Json.o("running", false);
    static boolean starting, got, autoDone, micStream;
    static String lib, libVersion = "", err = "", note = "", statusText = "", statsText = "—";
    static List<String> warn = new ArrayList<>();
    private static Timer restartTimer;
    static final double[] pk = new double[5];      // output 1, output 2, CH3 in, CH4 in, MIC in (0..1 bar positions)

    static boolean running() { return Json.bool(state.get("running")); }
    static String S(Object m, String k) { return Json.str(Json.get(m, k), ""); }
    static int I(Object m, String k) { return Json.integer(Json.get(m, k), 0); }

    static final String[] SRC = {"master", "cue", "deckA", "deckB"};
    static String srcTitle(String s) {
        return switch (s) { case "cue" -> "CUE/наушники"; case "deckA" -> "DECK A"; case "deckB" -> "DECK B"; default -> "MASTER"; };
    }
    static N srcNode(String s) {
        return switch (s) { case "master" -> App.lim; case "cue" -> App.hpLevel; case "deckA" -> App.A.line; case "deckB" -> App.B.line; default -> null; };
    }
    static final Map<String, String[]> MODES = new LinkedHashMap<>();
    static final Map<String, String> MODE_NOTE = new LinkedHashMap<>();
    static {
        MODES.put("mix", new String[] {"master", "cue"}); MODES.put("ext", new String[] {"deckA", "deckB"}); MODES.put("booth", new String[] {"master", "master"});
        MODE_NOTE.put("mix", "Выход 1 — на усилитель / колонки, выход 2 — в наушники (кнопки CUE и ручки HEADPHONES на экранном микшере).");
        MODE_NOTE.put("ext", "Каждая дека идёт на свой вход настоящего микшера: CDJ A → CH1, CDJ B → CH2. Экранные EQ, фейдеры, кроссфейдер, эффекты и лимитер на эти выходы не влияют.");
        MODE_NOTE.put("booth", "Один и тот же мастер-микс на двух выходах (зал + вторая зона или рекордер). Уровень и задержка каждого выхода — своими ползунками.");
        MODE_NOTE.put("custom", "Источник каждого выхода выбран вручную.");
    }
    static final int[] API_ORDER = {3, 5, 13, 1, 2, 11, -100};
    static final int API_ASIO = 3, API_CORE = 5, API_NULL = -100;       // 5 = Core Audio (macOS)
    static String apiLabel(String n) {
        return switch (n) { case "Windows WASAPI" -> "WASAPI"; case "Windows DirectSound" -> "DirectX (DirectSound)"; case "Windows WDM-KS" -> "WDM-KS"; default -> n; };
    }
    static double lvlDb(int v) { return (v - 100) * 0.4; }
    static double lvlGain(int v) { return v <= 0 ? 0 : Math.pow(10, lvlDb(v) / 20); }
    static String modeOf() {
        for (Map.Entry<String, String[]> e : MODES.entrySet()) if (e.getValue()[0].equals(o1.src) && e.getValue()[1].equals(o2.src)) return e.getKey();
        return "custom";
    }

    /* signal path of the two outputs: source tap -> delay -> level -> device output */
    static final class OutPath { N sel, dly, lvl, node; String cur; }
    static OutPath[] OUTS;
    static N[] INS;
    static void build() {
        OUTS = new OutPath[2];
        for (int k = 0; k < 2; k++) {
            OutPath o = new OutPath();
            o.sel = EN.gain(1); o.dly = EN.delay(1.05); o.lvl = EN.gain(1); o.node = EN.node("out", k);
            o.sel.connect(o.dly); o.dly.connect(o.lvl); o.lvl.connect(o.node);
            OUTS[k] = o;
        }
        INS = new N[] {EN.node("in", 0), EN.node("in", 1), EN.node("in", 2)};
        INS[0].connect(App.X3.line); INS[1].connect(App.X4.line); INS[2].connect(App.micIn);
        App.setLimiter(App.limOn); App.setLimCeil(App.limDb);
    }
    static void route() {
        for (int k = 0; k < 2; k++) {
            Out o = out(k + 1);
            OutPath O = OUTS[k];
            String want = srcNode(o.src) != null ? o.src : null;
            if (!java.util.Objects.equals(O.cur, want)) {
                if (O.cur != null) srcNode(O.cur).disconnect(O.sel);
                if (want != null) srcNode(want).connect(O.sel);
                O.cur = want;
            }
            App.smooth(O.lvl.gain, lvlGain(o.lvl), 0.02);
            App.smooth(O.dly.time, App.clamp(o.dly / 1000.0, 0, 1), 0.03);
        }
    }
    static Object devMain() {
        for (Object d : devs) if (S(d, "api").equals(api) && S(d, "name").equals(dev) && I(d, "outs") > 0) return d;
        return null;
    }
    static Object devByKey(String key, boolean out) {
        int i = key.indexOf("::");
        if (i < 0) return null;
        String a = key.substring(0, i), name = key.substring(i + 2);
        for (Object d : devs) if (S(d, "api").equals(a) && S(d, "name").equals(name) && (out ? I(d, "outs") > 0 : I(d, "ins") > 0)) return d;
        return null;
    }
    /** inputs and outputs of the device run in one driver callback: ASIO, Core Audio (and the test device) */
    static boolean isAsioLike(Object d) { return d != null && (I(d, "apiType") == API_ASIO || I(d, "apiType") == API_CORE || I(d, "apiType") == API_NULL); }
    /** API from which a second device (other output, separate inputs) is taken: the same API (Core Audio opens any number of
     *  devices at once), or WASAPI next to ASIO (an ASIO driver is one device) */
    static String auxApi() {
        Object m = devMain();
        if (m != null && I(m, "apiType") != API_ASIO && I(m, "apiType") != API_NULL) return S(m, "api");
        for (int t : new int[] {13, 1, 2}) {
            for (Object a : apis) {
                if (I(a, "type") != t) continue;
                for (Object d : devs) if (S(d, "api").equals(S(a, "name"))) return S(a, "name");
            }
        }
        return null;
    }
    static String nameAt(Object d, String list, int i) {
        List<Object> n = Json.arr(Json.get(d, list));
        return i < n.size() && n.get(i) != null && !String.valueOf(n.get(i)).isEmpty() ? " — " + n.get(i) : "";
    }
    static List<Opt> chPairs(Object d, String pre) {
        List<Opt> o = new ArrayList<>();
        int n = I(d, "outs");
        if (n == 1) o.add(new Opt("0,0", pre + " 1 (моно)"));
        for (int i = 0; i + 1 < n; i += 2) o.add(new Opt(i + "," + (i + 1), pre + " " + (i + 1) + "/" + (i + 2) + nameAt(d, "outNames", i)));
        return o;
    }
    static List<Opt> inOpts() {
        List<Opt> o = new ArrayList<>();
        o.add(new Opt("", "— выключен —"));
        Object m = devMain();
        if (isAsioLike(m) && I(m, "ins") > 0) {
            int n = I(m, "ins");
            for (int i = 0; i + 1 < n; i += 2) o.add(new Opt("@|" + i + "," + (i + 1), "IN " + (i + 1) + "/" + (i + 2) + " (стерео)" + nameAt(m, "inNames", i)));
            for (int i = 0; i < n; i++) o.add(new Opt("@|" + i + "," + i, "IN " + (i + 1) + " (моно)" + nameAt(m, "inNames", i)));
        }
        String a = auxApi();
        if (a != null) for (Object d : devs) if (S(d, "api").equals(a) && I(d, "ins") > 0 && !(d == m && isAsioLike(m)))   // the main device's own inputs are listed above
            o.add(new Opt(S(d, "api") + "::" + S(d, "name") + "|" + (I(d, "ins") >= 2 ? "0,1" : "0,0"), "[" + apiLabel(S(d, "api")) + "] " + S(d, "name") + (I(d, "ins") >= 2 ? " (стерео)" : " (моно)")));
        return o;
    }
    static int[] pair(String s) {
        String[] c = s.split(",");
        int a = 0, b;
        try { a = Integer.parseInt(c[0].trim()); } catch (RuntimeException e) { a = 0; }
        try { b = c.length > 1 ? Integer.parseInt(c[1].trim()) : a; } catch (RuntimeException e) { b = a; }
        return new int[] {a, b};
    }
    static Object inSel(String v) {
        if (v == null || v.isEmpty()) return null;
        int i = v.lastIndexOf('|');
        if (i < 0) return null;
        String key = v.substring(0, i);
        int[] ch = pair(v.substring(i + 1));
        Object d = key.equals("@") ? devMain() : devByKey(key, false);
        if (d == null || ch[0] < 0) return null;
        if (key.equals("@") && !isAsioLike(d)) return null;
        return Json.o("dev", I(d, "i"), "ch", Json.a(ch[0], ch[1]));
    }
    static final class StartMsg { Map<String, Object> msg; String note = "", err; }
    static StartMsg startMsg() {
        StartMsg r = new StartMsg();
        Object m = devMain();
        if (m == null) { r.err = "устройство выхода 1 не выбрано или отключено"; return r; }
        int[] c1 = pair(o1.ch);
        List<Object> outs = Json.a(Json.o("dev", I(m, "i"), "ch", Json.a(c1[0], c1[1])), null);
        if (!o2.src.isEmpty()) {
            Object d2 = dev2.isEmpty() ? m : devByKey(dev2, true);
            int[] c2 = pair(o2.ch);
            if (d2 == null) r.note = "выход 2: устройство не найдено";
            else if (d2 == m && c2[0] == c1[0] && c2[1] == c1[1]) r.note = "выход 2 выключен: выбраны те же каналы, что у выхода 1";
            else if (Math.max(c2[0], c2[1]) >= I(d2, "outs")) r.note = "выход 2 выключен: у «" + S(d2, "name") + "» только " + I(d2, "outs") + " вых. канала";
            else outs.set(1, Json.o("dev", I(d2, "i"), "ch", Json.a(c2[0], c2[1])));
        }
        r.msg = Json.o("t", "start", "rate", rate, "block", buf, "auxMs", target > 0 ? target : 30, "outs", outs, "ins", Json.a(inSel(in3), inSel(in4), inSel(mic)));
        return r;
    }
    static void start() {
        if (!EN.open) return;
        StartMsg r = startMsg();
        err = ""; warn = new ArrayList<>();
        if (r.err != null) { err = r.err; devState(); return; }
        note = r.note; starting = true;
        devState(); route();
        EN.sendObj(r.msg);
    }
    static void stop() { if (EN.open) { err = ""; EN.send("t", "stop"); } }
    static void restartSoon() {
        save(); devUi();
        if (running() || starting) {
            if (restartTimer != null) restartTimer.stop();
            restartTimer = EN.later(180, Dev::start);
        }
    }
    static void test(int k) {
        OutPath O = OUTS[k - 1];
        N o = EN.osc("sine", k == 1 ? 880 : 660), g = EN.gain(0);
        g.gain.at(0, 0); g.gain.lin(0.3, 0.02); g.gain.lin(0.3, 0.6); g.gain.lin(0, 0.7);
        o.connect(g); g.connect(O.lvl); o.start(0); o.stop(0.75); g.kill(900);
        App.log("Тест выхода " + k + (running() ? "" : " — вывод не запущен, звука не будет"));
    }
    static void micEnable() {
        if (micStream) return;
        if (mic.isEmpty()) { App.log("Микрофон: выберите вход в Devices → «MIC ← ВХОД» и нажмите «Старт»"); return; }
        if (!running() && !starting) start();
    }

    /* ================= recording (the engine writes a WAV file) ================= */
    static boolean recOn;
    static double recT0;
    static String recName = "", recSource = "master", recDir = "";
    static List<Object> recFiles = new ArrayList<>();
    static void toggleRec() {
        if (recOn) { EN.send("t", "rec", "on", false); return; }
        App.smooth(App.recMaster.gain, recSource.equals("mic") ? 0 : 1, 0.005);
        App.smooth(App.recMic.gain, recSource.equals("mic") ? 1 : 0, 0.005);
        save();
        EN.send("t", "rec", "on", true, "bits", bits, "stamp", new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss").format(new Date()));
        if (!running()) App.log("(!) Вывод звука не запущен (Devices → Старт) — в запись попадёт тишина");
    }
    static String recBtnText() { return recOn ? "■ STOP " + App.fmt((EN.nowMs() - recT0) / 1000) : "● REC"; }

    /* ================= screen ================= */
    private static boolean filling;
    private static JLabel lStatus, lStats, lDrv, lModeNote, lInNote, lRecInfo;
    private static final JLabel[] lLvl = new JLabel[3];
    private static JComboBox<Opt> cApi, cDev, cRate, cBuf, cTarget, cMode, cDev2, cIn3, cIn4, cMic, cLim, cRecSrc, cRecBits;
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static final JComboBox<Opt>[] cSrc = new JComboBox[3], cCh = new JComboBox[3];
    private static final JSlider[] sLvl = new JSlider[3], sDly = new JSlider[3];
    private static final JSpinner[] nDly = new JSpinner[3];
    private static final UI.Vu[] vu = new UI.Vu[5];
    private static JButton bPanel;
    private static JCheckBox kAuto, kLim;
    private static JPanel recList;
    static Runnable onState = () -> { };

    private static void status(String html, String cls) {
        statusText = html.replaceAll("<[^>]+>", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replaceAll("\\s+", " ").trim();
        if (lStatus == null) return;
        lStatus.setText("<html>" + html + "</html>");
        lStatus.setForeground(cls.equals("err") ? new Color(0xff6b6b) : cls.equals("ok") ? new Color(0x7ee08a) : UI.MUTED);
    }
    private static String ms(double x) { return App.f1(x * 1000); }

    static void devState() {
        Map<String, Object> s = state, st = EN.stats;
        List<Object> ins = Json.arr(s.get("ins")), aux = Json.arr(s.get("aux")), outs = Json.arr(s.get("outs"));
        micStream = running() && ins.size() > 2 && Json.bool(ins.get(2));
        String wtxt = "";
        for (String w : warn) wtxt += "<br>(!) " + UI.html(w);
        if (!EN.open) status("Нет связи со звуковым движком.", "err");
        else if (starting) status("Запуск драйвера…", "");
        else if (running()) {
            boolean o2on = outs.size() > 1 && Json.bool(outs.get(1));
            status("► <b>" + UI.html(apiLabel(S(s, "api"))) + "</b> работает: " + UI.html(S(s, "device")) + " • " + Math.round(Json.num(s.get("sr"), 0)) + " Гц"
                + (I(s, "block") > 0 ? " • буфер " + I(s, "block") : "") + " • ВЫХОД 1: " + srcTitle(o1.src.isEmpty() ? "master" : o1.src)
                + (o2on && !o2.src.isEmpty() ? " • ВЫХОД 2: " + srcTitle(o2.src) : "") + (!aux.isEmpty() ? " • доп. устройств: " + aux.size() : "") + wtxt, warn.isEmpty() ? "ok" : "");
        }
        else if (!err.isEmpty()) status("× " + UI.html(err), "err");
        else if (!got) status("Поиск звуковых устройств…", "");
        else if (lib == null && devs.isEmpty()) status("× Не загрузилась библиотека звуковых драйверов (" + (App.MAC ? "libportaudio.dylib должна лежать в программе, в папке Contents/Frameworks" : "libportaudio64bit-asio.dll должна лежать рядом с DJM800.exe") + "). " + UI.html(String.valueOf(liblog)), "err");
        else status("■ Вывод остановлен. Выберите устройство и нажмите «Старт».", "");
        if (running()) {
            List<Object> am = st == null ? new ArrayList<>() : Json.arr(st.get("auxMs"));
            double outLat = Json.num(s.get("outLatency"), 0), inLat = 0;
            boolean anyIn = false;
            for (int k = 0; k < ins.size(); k++) {
                if (!Json.bool(ins.get(k))) continue;
                anyIn = true;
                Object a = null;
                for (Object x : aux) if (Json.arr(Json.get(x, "ins")).contains((double) k)) a = x;
                inLat = Math.max(inLat, a != null ? Json.num(Json.get(a, "inLatency"), 0) + at(am, 2 + k) / 1000 : Json.num(s.get("inLatency"), 0));
            }
            StringBuilder t = new StringBuilder("Выход: задержка драйвера " + ms(outLat) + " мс" + (anyIn ? " • вход " + ms(inLat) + " мс • сквозная CH3 / CH4 / MIC ≈ " + ms(inLat + outLat) + " мс" : ""));
            if (App.limOn) t.append(" • лимитер: +1,5 мс на мастере");
            if (st != null) t.append("\nНагрузка звукового потока: ").append(Math.round(Json.num(st.get("load"), 0) * 100)).append(" % • срывов буфера: ").append(I(st, "xr"))
                .append(!aux.isEmpty() ? " • подстроек второго устройства: " + I(st, "slips") : "").append(" • узлов графа: ").append(I(st, "nodes"));
            for (Object a : aux) {
                t.append("\nДоп. устройство «").append(S(a, "device")).append("»: ").append(Math.round(Json.num(Json.get(a, "sr"), 0))).append(" Гц");
                Object ao = Json.get(a, "out");
                if (ao != null) { int k = Json.integer(ao, 0); t.append(", выход ").append(k + 1).append(" — задержка ≈ ").append(ms(Json.num(Json.get(a, "outLatency"), 0) + at(am, k) / 1000)).append(" мс (в связке ").append(Math.round(at(am, k))).append(" мс)"); }
                List<Object> ai = Json.arr(Json.get(a, "ins"));
                if (!ai.isEmpty()) {
                    t.append(", входы → ");
                    for (int j = 0; j < ai.size(); j++) { int k = Json.integer(ai.get(j), 0); t.append(j > 0 ? ", " : "").append(new String[] {"CH3", "CH4", "MIC"}[Math.min(2, k)]).append(" (в связке ").append(Math.round(at(am, 2 + k))).append(" мс)"); }
                }
            }
            statsText = t.toString();
        } else statsText = "—";
        if (lStats != null) lStats.setText("<html>" + UI.html(statsText).replace("\n", "<br>") + "</html>");
        onState.run();
    }
    private static double at(List<Object> l, int i) { return i >= 0 && i < l.size() ? Json.num(l.get(i), 0) : 0; }

    static void devUi() {
        if (cApi == null) { devState(); return; }
        filling = true;
        try {
            List<Object> al = new ArrayList<>();
            for (Object a : apis) { boolean any = false; for (Object d : devs) if (S(d, "api").equals(S(a, "name")) && I(d, "outs") > 0) any = true; if (any) al.add(a); }
            al.sort((x, y) -> order(I(x, "type")) - order(I(y, "type")));
            if (al.isEmpty()) { UI.fill(cApi, List.of(new Opt("", "— нет устройств —")), ""); UI.fill(cDev, List.of(new Opt("", "— нет устройств —")), ""); }
            else {
                boolean known = false;
                for (Object a : al) if (S(a, "name").equals(api)) known = true;
                if (!known && (first || api.isEmpty())) { api = S(al.get(0), "name"); dev = ""; }
                List<Opt> ao = new ArrayList<>();
                for (Object a : al) ao.add(new Opt(S(a, "name"), apiLabel(S(a, "name"))));
                UI.fill(cApi, ao, api);
                List<Object> outs = new ArrayList<>();
                for (Object d : devs) if (S(d, "api").equals(api) && I(d, "outs") > 0) outs.add(d);
                if (dev.isEmpty() && !outs.isEmpty()) {
                    Object def = null;
                    for (Object a : al) if (S(a, "name").equals(api)) for (Object d : outs) if (I(d, "i") == I(a, "defOut")) def = d;
                    dev = S(def != null ? def : outs.get(0), "name");
                }
                List<Opt> dl = new ArrayList<>();
                for (Object d : outs) dl.add(new Opt(S(d, "name"), S(d, "name") + " — " + I(d, "outs") + " вых." + (I(d, "ins") > 0 ? " / " + I(d, "ins") + " вх." : "")));
                UI.fill(cDev, dl, dev);
            }
            Object m = devMain();
            String aa = auxApi();
            UI.fill(cCh[1], m != null ? chPairs(m, "OUT") : List.of(new Opt("0,1", "OUT 1/2")), o1.ch);
            List<Opt> d2l = new ArrayList<>();
            d2l.add(new Opt("", "— то же устройство, что у выхода 1 —"));
            if (aa != null) for (Object d : devs) if (S(d, "api").equals(aa) && I(d, "outs") > 0 && d != m) d2l.add(new Opt(S(d, "api") + "::" + S(d, "name"), "[" + apiLabel(S(d, "api")) + "] " + S(d, "name")));
            UI.fill(cDev2, d2l, dev2);
            Object d2 = dev2.isEmpty() ? m : devByKey(dev2, true);
            UI.fill(cCh[2], d2 != null ? chPairs(d2, "OUT") : List.of(new Opt("2,3", "OUT 3/4")), o2.ch);
            List<Opt> io = inOpts();
            UI.fill(cIn3, io, in3); UI.fill(cIn4, io, in4); UI.fill(cMic, io, mic);
            List<Opt> bufs = new ArrayList<>();
            bufs.add(new Opt("0", "Как в драйвере"));
            Object asio = m == null ? null : Json.get(m, "asio");
            for (int n : new int[] {32, 64, 128, 256, 512, 1024, 2048, 4096})
                if (asio == null || (n >= I(asio, "min") && n <= I(asio, "max"))) bufs.add(new Opt(String.valueOf(n), n + (asio != null && I(asio, "pref") == n ? " (выбор драйвера)" : "")));
            UI.fill(cBuf, bufs, String.valueOf(buf));
            List<Opt> rates = new ArrayList<>();
            rates.add(new Opt("0", "Как у устройства" + (m != null ? " (" + Math.round(Json.num(Json.get(m, "sr"), 0)) + " Гц)" : "")));
            for (int r : new int[] {44100, 48000, 88200, 96000, 176400, 192000}) rates.add(new Opt(String.valueOf(r), String.format("%,d Гц", r).replace(',', ' ')));
            UI.fill(cRate, rates, String.valueOf(rate));
            if (!UI.select(cTarget, String.valueOf(target))) UI.select(cTarget, "30");
            if (!UI.select(cSrc[1], o1.src)) UI.select(cSrc[1], "master");
            if (!UI.select(cSrc[2], o2.src)) UI.select(cSrc[2], "");
            UI.select(cRecBits, String.valueOf(bits));
            for (int k = 1; k <= 2; k++) {
                Out o = out(k);
                sLvl[k].setValue(o.lvl);
                lLvl[k].setText(o.lvl <= 0 ? "−∞" : (lvlDb(o.lvl) > -0.05 ? "0" : String.valueOf(Math.round(lvlDb(o.lvl)))) + " dB");
                sDly[k].setValue(o.dly);
                nDly[k].setValue(o.dly);
            }
            kAuto.setSelected(auto);
            kLim.setSelected(App.limOn);
            if (!UI.select(cLim, String.valueOf(App.limDb))) UI.select(cLim, "-0.3");
            String md = modeOf();
            UI.select(cMode, md);
            lModeNote.setText("<html>" + UI.html(MODE_NOTE.get(md)) + "</html>");
            boolean core = m != null && I(m, "apiType") == API_CORE;
            bPanel.setVisible(m != null && (I(m, "apiType") == API_ASIO || core));
            bPanel.setText(core ? "Настройка Audio-MIDI (macOS)" : "Панель ASIO-драйвера");
            bPanel.setToolTipText(core ? "Открывает системную программу «Настройка Audio-MIDI»: частота и формат устройств, агрегатные устройства" : null);
            lDrv.setText(m != null ? (asio != null ? "буфер драйвера: " + I(asio, "min") + "…" + I(asio, "max") + (I(asio, "pref") > 0 ? ", предпочитает " + I(asio, "pref") : "") + " сэмплов • " : "") + "частота по умолчанию " + Math.round(Json.num(Json.get(m, "sr"), 0)) + " Гц" : "");
            lInNote.setText(isAsioLike(m) ? (I(m, "ins") > 0 ? "Входы интерфейса идут в микшер прямо в драйвере: задержка = буфер входа + буфер выхода." : (core ? "У этого устройства нет входов: выберите вход другого устройства (у него свой буфер, задержка больше) или соберите оба в агрегатное устройство в «Настройке Audio-MIDI»." : "У этого ASIO-устройства нет входов."))
                : "В этом режиме вход — отдельное устройство Windows со своим буфером (задержка больше). Для игры «с пластинки» выберите режим ASIO.");
        } finally {
            filling = false;
        }
        devState();
    }
    private static int order(int type) { for (int i = 0; i < API_ORDER.length; i++) if (API_ORDER[i] == type) return i; return 99; }

    private static void onPick(JComboBox<Opt> c, java.util.function.Consumer<String> fn) {
        c.addActionListener(e -> { if (!filling) { fn.accept(UI.val(c)); restartSoon(); } });
    }
    static void setSrc(int k, String v) {
        Out o = out(k);
        boolean had = !o.src.isEmpty();
        o.src = v; save(); route(); devUi();
        if (k == 2 && had != !o.src.isEmpty() && running()) restartSoon();
    }
    static void setLvl(int k, int v) { out(k).lvl = (int) App.clamp(v, 0, 100); save(); route(); devUi(); }
    static void setDly(int k, int v) { out(k).dly = (int) App.clamp(v, 0, 1000); save(); route(); devUi(); }
    static void setMode(String v) {
        String[] m = MODES.get(v);
        if (m != null) { boolean had = !o2.src.isEmpty(); o1.src = m[0]; o2.src = m[1]; save(); route(); devUi(); if (!had && running()) restartSoon(); }
        else devUi();
    }
    static void resetAll(Component parent) {
        if (!UI.confirm(parent, "Вернуть настройки звука по умолчанию?")) return;
        boolean run = running();
        defaults(); App.setLimiter(App.limOn); App.setLimCeil(App.limDb);
        save(); route(); devUi();
        if (run) start();
    }
    /** (tests) what the Devices tab shows: the choices of every list and the notes */
    static Map<String, Object> uiDump() {
        java.util.function.Function<JComboBox<Opt>, Object> f = c -> { List<Object> l = new ArrayList<>(); if (c != null) for (int i = 0; i < c.getItemCount(); i++) l.add(c.getItemAt(i).v() + " = " + c.getItemAt(i).t()); return l; };
        return Json.o("api", f.apply(cApi), "dev", f.apply(cDev), "dev2", f.apply(cDev2), "ch1", f.apply(cCh[1]), "ch2", f.apply(cCh[2]), "in", f.apply(cIn3), "buf", f.apply(cBuf),
            "panel", bPanel != null && bPanel.isVisible() ? bPanel.getText() : "", "drv", lDrv == null ? "" : lDrv.getText(), "inNote", lInNote == null ? "" : lInNote.getText());
    }
    static Map<String, Object> diag() {
        return Json.o("app", "DJM-800 DJ App " + App.VERSION + " (Java UI)", "engine", EN.hello, "state", state, "settings", json(), "stats", EN.stats, "library", lib, "libraryVersion", libVersion,
            "libraryLog", liblog, "lastError", err, "warnings", new ArrayList<Object>(warn), "apis", apis, "devices", devs,
            "java", System.getProperty("java.version") + " / " + System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"),
            "midi", Midi.deviceNames(), "time", new Date().toString());
    }

    static JComponent panel() {
        JPanel p = new UI.VPanel();
        p.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        lStatus = UI.note("Поиск звуковых устройств…");
        lStatus.setFont(UI.font(12f, Font.PLAIN));
        p.add(UI.row(lStatus));

        p.add(UI.row(UI.head("РЕЖИМ И НАСТРОЙКИ ДРАЙВЕРА")));
        cApi = UI.combo(190); cDev = UI.combo(360); cRate = UI.combo(190); cBuf = UI.combo(170);
        cTarget = UI.combo(150, "10", "10 мс (минимум)", "20", "20 мс", "30", "30 мс (надёжно)", "50", "50 мс", "100", "100 мс", "200", "200 мс");
        cTarget.setToolTipText("Только для второго устройства (другой выход или отдельный вход): запас между двумя звуковыми картами");
        p.add(UI.row(UI.note("Аудио-режим"), cApi, UI.note("Устройство (стерео-выход 1)"), cDev));
        p.add(UI.row(UI.note("Частота"), cRate, UI.note("Буфер драйвера (сэмплы)"), cBuf, UI.note("Запас для 2-го устройства"), cTarget));
        bPanel = UI.btn("Панель ASIO-драйвера", "");
        JButton bRefresh = UI.btn("Обновить список устройств", "blue");
        lDrv = UI.note("");
        p.add(UI.row(bPanel, bRefresh, lDrv));
        onPick(cApi, v -> { api = v; dev = ""; dev2 = ""; o1.ch = "0,1"; o2.ch = "2,3"; in3 = in4 = mic = ""; buf = 0; });
        onPick(cDev, v -> { dev = v; o1.ch = "0,1"; o2.ch = "2,3"; in3 = in4 = mic = ""; buf = 0; if (!dev2.isEmpty() && devByKey(dev2, true) == null) dev2 = ""; });
        onPick(cRate, v -> rate = Json.integer(v, 0));
        onPick(cBuf, v -> buf = Json.integer(v, 0));
        onPick(cTarget, v -> target = Json.integer(v, 30));
        bPanel.addActionListener(e -> { Object m = devMain(); if (m != null) EN.send("t", "panel", "dev", I(m, "i")); });
        bRefresh.addActionListener(e -> {
            if (running()) App.log("Список устройств обновлён без пересканирования: чтобы увидеть только что подключённое устройство, нажмите «Стоп», затем «Обновить список устройств»");
            EN.send("t", "devs", "rescan", !running());
        });

        p.add(UI.row(UI.head("ДВА СТЕРЕО-ВЫХОДА")));
        cMode = UI.combo(430, "mix", "Микшер в программе: MASTER (колонки) + наушники CUE", "ext", "Внешний микшер DJM-800: DECK A → CH1, DECK B → CH2", "booth", "MASTER + MASTER (вторая зона / рекордер)", "custom", "Свои настройки");
        lModeNote = UI.note("");
        p.add(UI.row(UI.note("Схема подключения"), cMode));
        p.add(UI.row(lModeNote));
        cMode.addActionListener(e -> { if (!filling) setMode(UI.val(cMode)); });
        String[] srcOpt = {"master", "MASTER — общий микс (после лимитера)", "cue", "Наушники / CUE", "deckA", "DECK A — линейный выход (до микшера)", "deckB", "DECK B — линейный выход (до микшера)"};
        for (int k = 1; k <= 2; k++) {
            final int kk = k;
            cSrc[k] = UI.combo(300);
            if (k == 2) cSrc[k].addItem(new Opt("", "— выключен —"));
            for (int i = 0; i < srcOpt.length; i += 2) cSrc[k].addItem(new Opt(srcOpt[i], srcOpt[i + 1]));
            cCh[k] = UI.combo(170);
            sLvl[k] = new JSlider(0, 100, 100); sLvl[k].setFocusable(false); sLvl[k].setOpaque(false); sLvl[k].setPreferredSize(new Dimension(150, 22));
            sDly[k] = new JSlider(0, 1000, 0); sDly[k].setFocusable(false); sDly[k].setOpaque(false); sDly[k].setPreferredSize(new Dimension(190, 22));
            nDly[k] = new JSpinner(new SpinnerNumberModel(0, 0, 1000, 1)); nDly[k].setPreferredSize(new Dimension(64, 24));
            lLvl[k] = UI.label("0 dB"); lLvl[k].setPreferredSize(new Dimension(46, 18));
            vu[k - 1] = new UI.Vu(90);
            JButton bt = UI.btn("Тест", "");
            JLabel title = UI.label("СТЕРЕО-ВЫХОД " + k); title.setFont(UI.font(12f, Font.BOLD));
            if (k == 1) p.add(UI.row(title, cSrc[k], UI.note("устройство выбрано выше"), cCh[k]));
            else { cDev2 = UI.combo(300); p.add(UI.row(title, cSrc[k], cDev2, cCh[k])); }
            p.add(UI.row(UI.note("Уровень"), sLvl[k], lLvl[k], UI.note("Задержка"), sDly[k], nDly[k], UI.note("мс"), vu[k - 1], bt));
            cSrc[k].addActionListener(e -> { if (!filling) setSrc(kk, UI.val(cSrc[kk])); });
            onPick(cCh[k], v -> out(kk).ch = v);
            sLvl[k].addChangeListener(e -> { if (!filling) setLvl(kk, sLvl[kk].getValue()); });
            sDly[k].addChangeListener(e -> { if (!filling) setDly(kk, sDly[kk].getValue()); });
            nDly[k].addChangeListener(e -> { if (!filling) setDly(kk, ((Number) nDly[kk].getValue()).intValue()); });
            bt.addActionListener(e -> test(kk));
        }
        onPick(cDev2, v -> { dev2 = v; o2.ch = v.isEmpty() ? "2,3" : "0,1"; });

        p.add(UI.row(UI.head("ЛИМИТЕР НА МАСТЕРЕ")));
        kLim = UI.check("включён (кнопка LIMITER на микшере)");
        cLim = UI.combo(170, "-0.1", "потолок −0,1 dBFS", "-0.3", "потолок −0,3 dBFS", "-1.0", "потолок −1 dBFS", "-3.0", "потолок −3 dBFS", "-6.0", "потолок −6 dBFS");
        p.add(UI.row(kLim, cLim, UI.note("Опережение 1,5 мс, отпускание 120 мс. Стоит после MASTER LEVEL и BALANCE: выходы MASTER, запись и мастер в наушниках не превышают потолок.")));
        kLim.addActionListener(e -> { if (!filling) { App.setLimiter(kLim.isSelected()); save(); devState(); } });
        cLim.addActionListener(e -> { if (!filling) { App.setLimCeil(Json.num(UI.val(cLim), -0.3)); save(); } });

        p.add(UI.row(UI.head("ВХОДЫ → CH3 / CH4 / MIC МИКШЕРА")));
        cIn3 = UI.combo(330); cIn4 = UI.combo(330); cMic = UI.combo(330);
        vu[2] = new UI.Vu(90); vu[3] = new UI.Vu(90); vu[4] = new UI.Vu(90);
        p.add(UI.row(fixed(UI.label("CH 3 ← ВХОД"), 96), cIn3, vu[2], UI.note("проигрыватель / CD / линейный источник → канал 3")));
        p.add(UI.row(fixed(UI.label("CH 4 ← ВХОД"), 96), cIn4, vu[3], UI.note("второй источник → канал 4")));
        p.add(UI.row(fixed(UI.label("MIC ← ВХОД"), 96), cMic, vu[4], UI.note("микрофон → MIC 1 (переключатель MIC на микшере: OFF / ON / TALK OVER)")));
        lInNote = UI.note("");
        p.add(UI.row(lInNote));
        onPick(cIn3, v -> in3 = v); onPick(cIn4, v -> in4 = v); onPick(cMic, v -> mic = v);

        JButton bStart = UI.btn("► Старт", "green"), bStop = UI.btn("■ Стоп", "red"), bReset = UI.btn("Сброс настроек", ""), bDiag = UI.btn("Диагностика", "");
        kAuto = UI.check("запускать вывод при старте программы");
        p.add(UI.row(bStart, bStop, bReset, bDiag, kAuto));
        bStart.addActionListener(e -> { save(); start(); });
        bStop.addActionListener(e -> stop());
        bReset.addActionListener(e -> resetAll(p));
        kAuto.addActionListener(e -> { if (!filling) { auto = kAuto.isSelected(); save(); } });
        bDiag.addActionListener(e -> {
            String txt = Json.pretty(diag());
            try { Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(txt), null); App.log("Диагностика скопирована в буфер обмена"); }
            catch (RuntimeException x) { App.log("Диагностика показана в окне — скопируйте вручную"); }
            if (UI.headlessDialogs) return;
            JTextArea ta = new JTextArea(txt, 24, 90);
            ta.setFont(UI.monoFont(11f, Font.PLAIN)); ta.setEditable(false);
            JOptionPane.showMessageDialog(p, new JScrollPane(ta), "Диагностика (уже в буфере обмена)", JOptionPane.PLAIN_MESSAGE);
        });
        lStats = UI.note("—");
        p.add(UI.row(lStats));
        p.add(UI.row(UI.note("Деки, микшер, эквалайзеры, эффекты, лимитер и запись считаются в звуковом движке прямо в потоке драйвера; это окно — панель управления. Настройки сохраняются автоматически.")));
        p.add(Box.createVerticalGlue());
        return UI.scroll(p);
    }
    private static JLabel fixed(JLabel l, int w) { l.setPreferredSize(new Dimension(w, 18)); l.setFont(UI.font(12f, Font.BOLD)); return l; }

    static JComponent recPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setBackground(UI.BG);
        p.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        cRecSrc = UI.combo(300, "master", "Источник: Master Mix (всё, что слышно)", "mic", "Источник: только Mic");
        cRecBits = UI.combo(120, "16", "WAV 16 бит", "24", "WAV 24 бит");
        JButton bDir = UI.btn("Открыть папку записей", "");
        lRecInfo = UI.note("");
        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(UI.row(UI.note("● REC пишет WAV-файл прямо из звукового движка (мастер — после лимитера)."), cRecSrc, cRecBits, bDir));
        top.add(UI.row(lRecInfo));
        p.add(top, BorderLayout.NORTH);
        recList = new JPanel();
        recList.setLayout(new BoxLayout(recList, BoxLayout.Y_AXIS));
        recList.setBackground(UI.BG);
        JScrollPane sp = new JScrollPane(recList);
        sp.setBorder(null);
        sp.getVerticalScrollBar().setUnitIncrement(18);
        p.add(sp, BorderLayout.CENTER);
        cRecSrc.addActionListener(e -> recSource = UI.val(cRecSrc));
        cRecBits.addActionListener(e -> { if (!filling) { bits = Json.integer(UI.val(cRecBits), 16); save(); } });
        bDir.addActionListener(e -> {
            EN.send("t", "recdir");
            if (!App.WIN && !recDir.isEmpty()) {
                try { java.awt.Desktop.getDesktop().open(new File(recDir)); } catch (Exception x) { App.log("Папка записей: " + recDir); }
            }
        });
        return p;
    }
    static void renderRecs() {
        if (recList == null) return;
        recList.removeAll();
        lRecInfo.setText("Папка записей: " + recDir);
        if (recFiles.isEmpty()) recList.add(UI.row(UI.note("Записей пока нет. Нажмите ● REC вверху.")));
        SimpleDateFormat df = new SimpleDateFormat("dd.MM.yyyy HH:mm:ss");
        for (Object f : recFiles) {
            String name = S(f, "name");
            boolean cur = recOn && name.equals(recName);
            JLabel nm = UI.label(name); nm.setFont(UI.font(12f, Font.BOLD)); nm.setPreferredSize(new Dimension(300, 18));
            JLabel meta = UI.note(App.f1(Json.num(Json.get(f, "size"), 0) / 1048576) + " МБ • " + df.format(new Date((long) (Json.num(Json.get(f, "mtime"), 0) * 1000))));
            meta.setPreferredSize(new Dimension(200, 18));
            JPanel r;
            if (cur) r = UI.row(nm, meta, UI.note("идёт запись…"));
            else {
                File file = new File(recDir, name);
                JButton open = UI.btn("► Открыть", "blue"), toA = UI.btn("→ A", "blue"), toB = UI.btn("→ B", ""), del = UI.btn("× Удалить", "");
                toB.setBackground(new Color(0x6a2c08));
                open.setToolTipText(App.MAC ? "Открыть файл в проигрывателе macOS" : "Открыть файл в проигрывателе Windows");
                toA.setToolTipText("Загрузить запись в деку A"); toB.setToolTipText("Загрузить запись в деку B");
                open.addActionListener(e -> { try { java.awt.Desktop.getDesktop().open(file); } catch (Exception x) { App.log("Не удалось открыть " + file + ": " + x.getMessage()); } });
                toA.addActionListener(e -> App.addFiles(List.of(file), App.A));
                toB.addActionListener(e -> App.addFiles(List.of(file), App.B));
                del.addActionListener(e -> { if (UI.confirm(recList, "Удалить файл " + name + "?")) EN.send("t", "recdel", "name", name); });
                r = UI.row(nm, meta, open, toA, toB, del);
            }
            r.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, UI.LINE));
            r.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
            recList.add(r);
        }
        recList.add(Box.createVerticalGlue());
        recList.revalidate(); recList.repaint();
    }

    /* ================= engine messages ================= */
    private static int tick;
    static void listen() {
        EN.on("hello", m -> {
            Map<String, Object> s = Json.obj(m.get("state"));
            state = s != null ? s : Json.o("running", false);
            got = false;
            recDir = Json.str(m.get("recDir"), "");
            EN.send("t", "devs"); EN.send("t", "recs");
            App.log("Звуковой движок " + Json.str(m.get("version"), "?") + " подключён");
        });
        EN.on("devs", m -> {
            devs = Json.arr(m.get("devs")); apis = Json.arr(m.get("apis")); lib = (String) (m.get("lib") instanceof String ? m.get("lib") : null);
            libVersion = Json.str(m.get("libVersion"), ""); liblog = Json.arr(m.get("log"));
            Map<String, Object> s = Json.obj(m.get("state"));
            if (s != null) state = s;
            got = true;
            devUi();
            if (!autoDone) {
                autoDone = true;
                App.log("Звуковые устройства: " + devs.size() + (lib != null ? " (" + lib + ")" : ""));
                if (auto && !running() && devMain() != null) start();
            }
        });
        EN.on("state", m -> {
            starting = false;
            Map<String, Object> s = Json.obj(m.get("state"));
            state = s != null ? s : Json.o("running", false);
            boolean ok = Json.bool(m.get("ok"));
            err = ok ? "" : Json.str(m.get("err"), "ошибка запуска");
            warn = new ArrayList<>();
            for (Object w : Json.arr(state.get("warn"))) warn.add(String.valueOf(w));
            if (!note.isEmpty() && running()) warn.add(note);
            if (ok && running()) App.log("► Звук: " + apiLabel(S(state, "api")) + " • " + S(state, "device") + " • " + Math.round(Json.num(state.get("sr"), 0)) + " Гц");
            else if (!ok) App.log("× Звук: " + err);
            else App.log("■ Вывод остановлен");
            for (String w : warn) App.log("(!) " + w);
            devUi();
        });
        EN.on("panel", m -> { if (m.get("err") != null) App.log("Панель драйвера: " + m.get("err")); });
        EN.on("err", m -> App.log("Движок: " + m.get("msg")));
        EN.on("close", m -> devState());
        EN.on("m", m -> {
            List<Object> o = Json.arr(m.get("out")), in = Json.arr(m.get("in"));
            pk[0] = UI.vuPos(at(o, 0)); pk[1] = UI.vuPos(at(o, 1)); pk[2] = UI.vuPos(at(in, 0)); pk[3] = UI.vuPos(at(in, 1)); pk[4] = UI.vuPos(at(in, 2));
            if (vu[0] != null && vu[0].isShowing()) for (int i = 0; i < 5; i++) vu[i].set(pk[i]);
            if (++tick % 25 == 0) devState();
        });
        EN.on("rec", m -> {
            boolean was = recOn;
            recOn = Json.bool(m.get("on"));
            if (recOn) {
                recT0 = EN.nowMs(); recName = Json.str(m.get("name"), "");
                App.log("Запись: " + recName + " • " + I(m, "sr") + " Гц, " + I(m, "bits") + " бит • " + S(m, "dir"));
                EN.send("t", "recs");
            } else {
                if (m.get("name") != null) App.log("Запись сохранена: " + m.get("name") + " — " + App.fmt(Json.num(m.get("sec"), 0)) + ", " + App.f1(Json.num(m.get("size"), 0) / 1048576) + " МБ"
                    + (m.get("why") != null ? " (" + m.get("why") + ")" : "") + " — вкладка Recordings");
                if (m.get("err") != null) App.log("Record error: " + m.get("err"));
                else if (was && m.get("name") == null) App.log("Запись остановлена");
                EN.send("t", "recs");
            }
            onState.run();
        });
        EN.on("recs", m -> { recDir = Json.str(m.get("dir"), recDir); recFiles = Json.arr(m.get("files")); renderRecs(); });
    }
}
