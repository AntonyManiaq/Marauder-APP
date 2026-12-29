package djm;

import djm.App.Target;
import djm.UI.Opt;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sound.midi.MidiDevice;
import javax.sound.midi.MidiMessage;
import javax.sound.midi.MidiSystem;
import javax.sound.midi.Receiver;
import javax.sound.midi.Sequencer;
import javax.sound.midi.ShortMessage;
import javax.sound.midi.Synthesizer;
import javax.sound.midi.Transmitter;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.text.JTextComponent;

/**
 * MIDI controllers and the computer keyboard. Every control of the rig is a target (registry App.MT, filled by the
 * screen builders). A mapping = {key, t: cc | note | pb, ch: -1 (any) | 0..15, n, mode (cc only), inv, arg, step} or
 * {key, t: key, code (physical key, the names are the same as in the browser versions, so exported maps of
 * v9 ... v11 can be imported), mods ("C", "A", "S" = Ctrl, Alt, Shift), arg, step}.
 */
final class Midi {
    private Midi() {}

    static final class M {
        String key, t, mode, arg, code, mods = "";
        int ch = -1, n, step;
        boolean inv;
        // run-time state
        double set = Double.NaN, prev = Double.NaN;
        int last = -1;
        boolean on, kd;
        Timer tm;
        boolean isKey() { return "key".equals(t); }
    }
    static final class Msg {
        String t; int n, raw, ch; boolean on;
        Msg(String t, int n, int raw, boolean on, int ch) { this.t = t; this.n = n; this.raw = raw; this.on = on; this.ch = ch; }
    }

    static final List<M> maps = new ArrayList<>();
    private static Map<String, List<M>> midiIdx = new HashMap<>(), keyIdx = new HashMap<>();
    static boolean learnMode, learnAdd, pickup, keys = true;
    static String learnTarget, learnArg, keyEat = "", monitor = "Последнее сообщение: —";
    static int jogTicks = 256;
    private static M probeM; private static int probeCh; private static List<Integer> probeVals; private static boolean probeRep; private static double probeUntil;
    private static double lastMidiLog;
    static Runnable onChange = () -> { };

    static final Map<Integer, String> CC_DEF = new LinkedHashMap<>(), NOTE_DEF = new LinkedHashMap<>();
    static final String[][] KEY_DEF = {{"playA", "Space", "", ""}, {"playB", "Enter", "", ""}, {"xf", "ArrowLeft", "dec", "5"}, {"xf", "ArrowRight", "inc", "5"}, {"rec", "KeyR", "", ""}};
    static final int[] STEPS = {1, 2, 5, 10, 25}, JOG_SP = {15, 30, 60, 100};
    static final Map<String, String> MODES = new LinkedHashMap<>(), KEY_NAMES = new HashMap<>(), DECK_L = new HashMap<>(), CH_L = new HashMap<>(), ARG_RU = new HashMap<>();
    static final Map<String, String[]> OTHER_L = new HashMap<>();
    static final String G_MST = "DJM-800 • Crossfader / Master", G_MIC = "DJM-800 • Mic / Phones", G_COL = "DJM-800 • Sound Color FX", G_FX = "DJM-800 • Beat FX", G_LIB = "Библиотека и запись";
    static final List<String> G_ORDER = List.of("CDJ-1000MK3 • Deck A", "CDJ-1000MK3 • Deck B", "DJM-800 • CH1", "DJM-800 • CH2", "DJM-800 • CH3", "DJM-800 • CH4", G_MST, G_MIC, G_COL, G_FX, G_LIB, "Прочее");
    static {
        int[][] cc = {{16, 0}, {17, 1}, {18, 2}, {19, 3}, {20, 4}, {22, 5}, {24, 6}, {25, 7}, {26, 8}, {27, 9}, {28, 10}, {30, 11}, {31, 12}, {32, 13}, {33, 14}, {34, 15}, {40, 16}, {41, 17}, {50, 18}, {51, 19}, {52, 20}, {56, 21}, {57, 22}, {58, 23}, {60, 24}, {61, 25}, {62, 26}};
        String[] ck = {"hi1", "mid1", "low1", "trim1", "fader1", "color1", "hi2", "mid2", "low2", "trim2", "fader2", "color2", "xf", "master", "booth", "hpLevel", "fxDepth", "fxTime", "mic1", "micHi", "micLow", "hi3", "mid3", "low3", "hi4", "mid4", "low4"};
        for (int[] c : cc) CC_DEF.put(c[0], ck[c[1]]);
        NOTE_DEF.put(21, "cue1"); NOTE_DEF.put(29, "cue2"); NOTE_DEF.put(42, "fxOn"); NOTE_DEF.put(54, "playA"); NOTE_DEF.put(55, "playB");
        MODES.put("abs", "0–127 · ручка / фейдер"); MODES.put("rel2", "энкодер · 1 / 127"); MODES.put("rel64", "энкодер · 65 / 63"); MODES.put("relsm", "энкодер · 1 / 65"); MODES.put("btn", "кнопка · 127 / 0");
        String[] kn = {"Space", "Пробел", "Enter", "Enter", "NumpadEnter", "Num Enter", "ArrowLeft", "←", "ArrowRight", "→", "ArrowUp", "↑", "ArrowDown", "↓", "Backspace", "Backspace", "Tab", "Tab", "Delete", "Del", "Insert", "Ins",
            "Home", "Home", "End", "End", "PageUp", "PgUp", "PageDown", "PgDn", "CapsLock", "CapsLock", "Minus", "-", "Equal", "=", "BracketLeft", "[", "BracketRight", "]", "Backslash", "\\", "Semicolon", ";", "Quote", "'",
            "Comma", ",", "Period", ".", "Slash", "/", "Backquote", "`", "IntlBackslash", "\\ (доп.)", "NumpadAdd", "Num +", "NumpadSubtract", "Num -", "NumpadMultiply", "Num *", "NumpadDivide", "Num /", "NumpadDecimal", "Num ."};
        for (int i = 0; i < kn.length; i += 2) KEY_NAMES.put(kn[i], kn[i + 1]);
        String[] dl = {"play", "PLAY / PAUSE", "cue", "CUE", "recMode", "HOT CUE REC MODE", "timeMode", "TIME MODE", "textMode", "TEXT MODE", "memory", "MEMORY", "delete", "DELETE", "loopIn", "LOOP IN / REALTIME CUE", "loopOut", "LOOP OUT",
            "reloop", "RELOOP / EXIT", "autoLoop", "AUTO LOOP 4 (кнопка LOOP 4)", "folderPrev", "FOLDER ◄ (первый трек)", "folderNext", "FOLDER ► (последний трек)", "callPrev", "CALL ◄", "callNext", "CALL ►", "jogAdj", "JOG SENS (чувствительность джога)", "jogAcc", "JOG ACCEL (ускорение джога)",
            "brake", "TOUCH / BRAKE", "start", "RELEASE / START", "reverse", "DIRECTION FWD / REV", "trackPrev", "TRACK SEARCH |◄", "trackNext", "TRACK SEARCH ►|", "searchRw", "SEARCH ◄◄", "searchFf", "SEARCH ►►", "jog", "JOG — вращение",
            "jogTouch", "JOG — касание пластины", "jogMode", "JOG MODE VINYL / CDJ", "tempoRange", "TEMPO ±6 / ±10 / ±16 / WIDE", "masterTempo", "MASTER TEMPO", "tempo", "TEMPO (фейдер)", "tempoReset", "TEMPO RESET", "eject", "EJECT",
            "lock", "UNLOCK / LOCK", "needle", "Позиция в треке (полоса волны)", "sync", "SYNC"};
        for (int i = 0; i < dl.length; i += 2) DECK_L.put(dl[i], dl[i + 1]);
        String[] cl = {"in", "Вход (переключатель)", "trim", "TRIM", "hi", "HI", "mid", "MID", "low", "LOW", "color", "COLOR", "cue", "CUE", "fader", "Фейдер канала", "assign", "CROSS FADER ASSIGN A / THRU / B", "fs", "FADER START"};
        for (int i = 0; i < cl.length; i += 2) CH_L.put(cl[i], cl[i + 1]);
        String[][] ol = {{"xf", G_MST, "CROSSFADER"}, {"master", G_MST, "MASTER LEVEL"}, {"balance", G_MST, "BALANCE"}, {"cueMaster", G_MST, "MASTER CUE"}, {"mono", G_MST, "MONO / STEREO"}, {"booth", G_MST, "BOOTH MONITOR"},
            {"chCurve", G_MST, "CH FADER — кривая"}, {"xfCurve", G_MST, "CROSS FADER — кривая"}, {"limiter", G_MST, "MASTER LIMITER ON / OFF"},
            {"mic1", G_MIC, "MIC 1 LEVEL"}, {"mic2", G_MIC, "MIC 2 LEVEL"}, {"micHi", G_MIC, "MIC EQ HI"}, {"micLow", G_MIC, "MIC EQ LOW"}, {"micSw", G_MIC, "MIC OFF / ON / TALK OVER"}, {"hpMode", G_MIC, "PHONES MONO SPLIT / STEREO"},
            {"hpMix", G_MIC, "PHONES MIXING"}, {"hpLevel", G_MIC, "PHONES LEVEL"},
            {"color_harmonic", G_COL, "HARMONIC"}, {"color_sweep", G_COL, "SWEEP"}, {"color_crush", G_COL, "CRUSH"}, {"color_filter", G_COL, "FILTER"},
            {"fxSel", G_FX, "EFFECT SELECT"}, {"fxChSel", G_FX, "CH. SELECT"}, {"fxBeatDn", G_FX, "BEAT ◄"}, {"fxBeatUp", G_FX, "BEAT ►"}, {"fxAuto", G_FX, "AUTO / TAP"}, {"fxTap", G_FX, "TAP"}, {"fxCue", G_FX, "FX CUE"},
            {"fxTime", G_FX, "TIME"}, {"fxDepth", G_FX, "LEVEL / DEPTH"}, {"fxOn", G_FX, "ON / OFF"}, {"midiStart", G_FX, "MIDI START / STOP"},
            {"rec", G_LIB, "● REC — запись"}, {"libBrowse", G_LIB, "Курсор списка треков (энкодер / ручка)"}, {"libUp", G_LIB, "Курсор ▲"}, {"libDown", G_LIB, "Курсор ▼"},
            {"loadA", G_LIB, "Загрузить выбранный трек → Deck A"}, {"loadB", G_LIB, "Загрузить выбранный трек → Deck B"}};
        for (String[] o : ol) OTHER_L.put(o[0], new String[] {o[1], o[2]});
        String[] ar = {"inc", "больше ▲", "dec", "меньше ▼", "next", "следующее положение", "prev", "предыдущее положение", "fwd", "вперёд", "back", "назад"};
        for (int i = 0; i < ar.length; i += 2) ARG_RU.put(ar[i], ar[i + 1]);
    }
    private static final Pattern P_HOT = Pattern.compile("^hot([AB])([ABC])$"), P_DECK = Pattern.compile("^([a-zA-Z]+?)([AB])$"), P_CH = Pattern.compile("^([a-z]+)([1-4])$"), P_CODE = Pattern.compile("^[A-Za-z0-9]{1,24}$");

    /** {group, label} of a control */
    static String[] tInfo(String key) {
        Matcher m = P_HOT.matcher(key);
        if (m.matches()) return new String[] {"CDJ-1000MK3 • Deck " + m.group(1), "HOT CUE " + m.group(2)};
        m = P_DECK.matcher(key);
        if (m.matches() && DECK_L.containsKey(m.group(1))) return new String[] {"CDJ-1000MK3 • Deck " + m.group(2), DECK_L.get(m.group(1))};
        m = P_CH.matcher(key);
        if (m.matches() && CH_L.containsKey(m.group(1))) return new String[] {"DJM-800 • CH" + m.group(2), CH_L.get(m.group(1))};
        if (OTHER_L.containsKey(key)) return OTHER_L.get(key);
        return new String[] {"Прочее", key};
    }
    static String typeRu(char t) { return switch (t) { case 'a' -> "ручка / фейдер"; case 'b' -> "кнопка"; case 'h' -> "кнопка с удержанием"; case 's' -> "переключатель"; default -> "джог"; }; }
    static boolean isBtnSrc(M m) { return m.t.equals("note") || m.t.equals("key") || (m.t.equals("cc") && "btn".equals(m.mode)); }
    static String keyName(String code) {
        if (KEY_NAMES.containsKey(code)) return KEY_NAMES.get(code);
        if (code.matches("^Key[A-Z]$")) return code.substring(3);
        if (code.matches("^Digit\\d$")) return code.substring(5);
        if (code.matches("^Numpad\\d$")) return "Num " + code.substring(6);
        return code;
    }
    static String keyTxt(M m) { return "Клавиша " + (m.mods.contains("C") ? "Ctrl + " : "") + (m.mods.contains("A") ? "Alt + " : "") + (m.mods.contains("S") ? "Shift + " : "") + keyName(m.code); }
    static String midiTxt(M m) { return (m.t.equals("cc") ? "CC " + m.n : m.t.equals("note") ? "Note " + m.n : "Pitch Bend") + " · " + (m.ch < 0 ? "любой канал" : "ch " + (m.ch + 1)); }
    static String srcTxt(M m) { return m.isKey() ? keyTxt(m) : midiTxt(m); }
    static boolean sameSrc(M a, M b) {
        if (!a.t.equals(b.t)) return false;
        if (a.isKey()) return a.code.equals(b.code) && a.mods.equals(b.mods);
        return a.n == b.n && (a.ch < 0 || b.ch < 0 || a.ch == b.ch);
    }
    /** what a press does when the action is not chosen: a key steps a knob up and nudges the jog forward, a MIDI button resets a knob */
    static String defArg(Target T, M m) { return T.type == 'a' ? (m.isKey() ? "inc" : "def") : T.type == 's' ? "next" : T.type == 'j' ? "fwd" : ""; }
    static String argOf(Target T, M m) { return m.arg != null && !m.arg.isEmpty() ? m.arg : defArg(T, m); }
    static boolean okArg(Object a) { return a instanceof String s && s.length() < 12 && !s.isEmpty(); }
    static String defMode(Target T, int raw) { return T.type == 'b' || T.type == 'h' ? "btn" : T.type == 'j' ? (raw >= 58 && raw <= 70 ? "rel64" : "rel2") : "abs"; }

    static M validMap(Object v) {
        Map<String, Object> o = Json.obj(v);
        if (o == null) return null;
        String key = Json.str(o.get("key"), "");
        Target T = App.MT.get(key);
        if (T == null) return null;
        String t = Json.str(o.get("t"), "");
        M m = new M();
        m.key = key; m.t = t;
        int st = Json.integer(o.get("step"), 0);
        if (t.equals("key")) {
            String code = Json.str(o.get("code"), "");
            if (!P_CODE.matcher(code).matches() || code.equals("Escape") || code.matches("^(Shift|Control|Alt|Meta|OS)(Left|Right)$")) return null;
            String md = o.get("mods") instanceof String s ? s : "";
            m.code = code; m.mods = (md.contains("C") ? "C" : "") + (md.contains("A") ? "A" : "") + (md.contains("S") ? "S" : "");
            if (okArg(o.get("arg"))) m.arg = (String) o.get("arg");
            if (st >= 1 && st <= 100) m.step = st;
            return m;
        }
        if (!t.equals("cc") && !t.equals("note") && !t.equals("pb")) return null;
        int n = t.equals("pb") ? 0 : Json.integer(o.get("n"), -1);
        if (n < 0 || n > 127) return null;
        int ch = Json.integer(o.get("ch"), -1);
        m.n = n; m.ch = ch >= 0 && ch <= 15 ? ch : -1;
        if (t.equals("cc")) { String md = Json.str(o.get("mode"), ""); m.mode = MODES.containsKey(md) ? md : defMode(T, 0); }
        m.inv = Json.bool(o.get("inv"));
        if (okArg(o.get("arg"))) m.arg = (String) o.get("arg");
        if (st >= 1 && st <= 100) m.step = st;
        return m;
    }
    static Map<String, Object> cleanMap(M m) {
        Map<String, Object> o = m.isKey() ? Json.o("key", m.key, "t", m.t, "code", m.code) : Json.o("key", m.key, "t", m.t, "ch", m.ch, "n", m.n);
        if (m.isKey() && !m.mods.isEmpty()) o.put("mods", m.mods);
        if (m.t.equals("cc")) o.put("mode", m.mode);
        if (m.inv) o.put("inv", true);
        if (m.arg != null && !m.arg.isEmpty()) o.put("arg", m.arg);
        if (m.step > 0) o.put("step", m.step);
        return o;
    }
    static void reindex() {
        midiIdx = new HashMap<>(); keyIdx = new HashMap<>();
        for (M m : maps) {
            if (m.isKey()) keyIdx.computeIfAbsent(m.code, k -> new ArrayList<>()).add(m);
            else midiIdx.computeIfAbsent(m.t + m.n, k -> new ArrayList<>()).add(m);
        }
    }
    static Map<String, Object> optJson() { return Json.o("pickup", pickup, "jogTicks", jogTicks, "keys", keys); }
    static void save() {
        List<Object> l = new ArrayList<>();
        for (M m : maps) l.add(cleanMap(m));
        List<Object> off = new ArrayList<>(offNames);
        Store.set("midi", Json.o("v", 12, "maps", l, "opt", optJson(), "off", off, "out", outName));
        reindex();
    }
    /** add a mapping. Normal learn: the control gets exactly this message and the message is taken away from other controls.
     *  add = true ("+"): keeps the other mappings of the control and allows one message to drive several controls. */
    static List<String> put(M m, boolean add) {
        List<String> moved = new ArrayList<>();
        List<M> keep = new ArrayList<>();
        for (M x : maps) {
            boolean same = sameSrc(x, m), k = true;
            if (x.key.equals(m.key)) k = (add || x.isKey() != m.isKey()) && !same;      // a new key does not take away the MIDI mapping of the control, and the other way round
            else if (same && !add) { if (!moved.contains(x.key)) moved.add(x.key); k = false; }
            if (k) keep.add(x); else mapStop(x);
        }
        maps.clear(); maps.addAll(keep); maps.add(m);
        return moved;
    }
    static List<M> keyPresetMaps() {
        List<M> l = new ArrayList<>();
        for (String[] k : KEY_DEF) {
            Map<String, Object> o = Json.o("key", k[0], "t", "key", "code", k[1]);
            if (!k[2].isEmpty()) { o.put("arg", k[2]); o.put("step", Integer.parseInt(k[3])); }
            M m = validMap(o);
            if (m != null) l.add(m);
        }
        return l;
    }
    /** adds the standard keys; a key that is already in use stays as the user set it */
    static int keyPresetAdd() {
        int n = 0;
        for (M m : keyPresetMaps()) { boolean used = false; for (M x : maps) if (sameSrc(x, m)) used = true; if (!used) { maps.add(m); n++; } }
        return n;
    }
    static List<M> presetMaps() {
        List<M> l = new ArrayList<>();
        CC_DEF.forEach((n, k) -> { M m = validMap(Json.o("key", k, "t", "cc", "ch", -1, "n", n)); if (m != null) l.add(m); });
        NOTE_DEF.forEach((n, k) -> { M m = validMap(Json.o("key", k, "t", "note", "ch", -1, "n", n)); if (m != null) l.add(m); });
        return l;
    }
    static void setOpt(Map<String, Object> o) {
        if (o == null) return;
        pickup = Json.bool(o.get("pickup"));
        int j = Json.integer(o.get("jogTicks"), 0);
        if (j >= 16 && j <= 8192) jogTicks = j;
        if (o.get("keys") instanceof Boolean b) keys = b;
    }
    static void load() {
        Map<String, Object> d = Json.obj(Store.get("midi"));
        maps.clear();
        if (d != null && d.get("maps") instanceof List) {
            for (Object o : Json.arr(d.get("maps"))) { M m = validMap(o); if (m != null) maps.add(m); }
            setOpt(Json.obj(d.get("opt")));
            for (Object o : Json.arr(d.get("off"))) offNames.add(String.valueOf(o));
            outName = Json.str(d.get("out"), "");
        } else { maps.addAll(presetMaps()); maps.addAll(keyPresetMaps()); }
        reindex();
    }
    static Map<String, Object> exportObj() {
        List<Object> l = new ArrayList<>();
        for (M m : maps) l.add(cleanMap(m));
        return Json.o("app", "DJM800-DJ-App", "version", 9, "opt", optJson(), "maps", l);
    }
    static int importText(String text) {
        Map<String, Object> d = Json.obj(Json.tryParse(text));
        if (d == null) { App.log("MIDI import: файл не является JSON"); return -1; }
        List<Object> list = null;
        if (d.get("maps") instanceof List) list = Json.arr(d.get("maps"));
        else if (Json.obj(d.get("learned")) != null) {       // export of v4…v7
            list = new ArrayList<>();
            for (Map.Entry<String, Object> e : Json.obj(d.get("learned")).entrySet())
                list.add(Json.o("key", e.getKey(), "t", Json.integer(Json.get(e.getValue(), "t"), 0) == 0xB0 ? "cc" : "note", "ch", -1, "n", Json.get(e.getValue(), "n")));
        }
        if (list == null) { App.log("MIDI import: в файле нет привязок"); return -1; }
        List<M> good = new ArrayList<>();
        for (Object o : list) { M m = validMap(o); if (m != null) good.add(m); }
        mapStopAll(); maps.clear();
        for (M m : good) put(m, true);
        setOpt(Json.obj(d.get("opt")));
        save(); optUi(); changed();
        int nk = 0;
        for (M m : maps) if (m.isKey()) nk++;
        App.log("Import: загружено привязок " + maps.size() + " (клавиатура: " + nk + ")" + (list.size() - good.size() > 0 ? " (пропущено " + (list.size() - good.size()) + " — неизвестный контрол или формат)" : ""));
        return maps.size();
    }

    /* ---------------------------------------------------------------- learn */
    static void changed() { renderTable(); onChange.run(); }
    static void learnStart(String key, boolean add) {
        if (!App.MT.containsKey(key)) return;
        if (key.equals(learnTarget) && learnAdd == add && learnArg == null) { learnCancel(); return; }
        learnTarget = key; learnAdd = add; learnArg = null;
        String[] i = tInfo(key);
        App.log("Learn: «" + i[1] + "» (" + i[0] + ") — теперь подвигайте или нажмите контрол на MIDI-контроллере либо нажмите клавишу на клавиатуре");
        changed();
    }
    static void learnCancel() { boolean had = learnTarget != null; learnTarget = null; learnAdd = false; learnArg = null; if (had) changed(); }
    /** a control of the rig was clicked while LEARN is on: it becomes the learn target (returns true = the click is used up) */
    static boolean pickLearn(String key) {
        if (!learnMode || key == null || !App.MT.containsKey(key)) return false;
        learnTarget = key; learnAdd = false; learnArg = null;
        String[] i = tInfo(key);
        App.log("Learn: выбран «" + i[1] + "» (" + i[0] + ") — теперь подвигайте или нажмите контрол на MIDI-контроллере либо нажмите клавишу на клавиатуре");
        changed();
        return true;
    }
    private static String movedTxt(List<String> moved) {
        if (moved.isEmpty()) return "";
        StringBuilder b = new StringBuilder(" (снято с: ");
        for (int i = 0; i < moved.size(); i++) b.append(i > 0 ? ", " : "").append(tInfo(moved.get(i))[1]);
        return b.append(")").toString();
    }
    private static void midiLearned(Msg msg) {
        String key = learnTarget;
        Target T = App.MT.get(key);
        M m = new M();
        m.key = key; m.t = msg.t; m.ch = msg.ch; m.n = msg.n;
        if (msg.t.equals("cc")) m.mode = defMode(T, msg.raw);
        List<String> moved = put(m, learnAdd || learnArg != null);
        save();
        if (msg.t.equals("cc")) {
            probeM = m; probeCh = msg.ch; probeVals = new ArrayList<>(List.of(msg.raw)); probeRep = false; probeUntil = EN.nowMs() + 650;
            EN.later(700, () -> { if (probeM == m) probeEnd(); });
        }
        App.log("Назначено MIDI: «" + tInfo(key)[1] + "» ← " + midiTxt(m) + movedTxt(moved));
        learnTarget = null; learnAdd = false; learnArg = null;
        changed();
    }
    /** a key pressed while a control waits for learn. One key cannot move a knob both ways, so a knob, a fader, the jog and
     *  a selector with more than 2 positions ask for a second key (the opposite direction) right away; Esc skips it. */
    private static void keyLearned(String code, String mods) {
        String key = learnTarget;
        Target T = App.MT.get(key);
        M m = new M();
        m.key = key; m.t = "key"; m.code = code; m.mods = mods;
        String arg = learnArg != null ? learnArg : defArg(T, m);
        if (!arg.isEmpty()) m.arg = arg;
        if (arg.equals("inc") || arg.equals("dec")) m.step = 5; else if (arg.equals("fwd") || arg.equals("back")) m.step = 30;
        List<String> moved = put(m, learnAdd || learnArg != null);
        save();
        App.log("Назначена клавиша: «" + tInfo(key)[1] + "» ← " + keyTxt(m) + (ARG_RU.containsKey(arg) ? " (" + ARG_RU.get(arg) + ")" : "") + movedTxt(moved));
        mon(keyTxt(m) + "  → назначено");
        String back = learnArg != null ? null : switch (arg) { case "inc" -> "dec"; case "next" -> "prev"; case "fwd" -> "back"; default -> null; };
        boolean two = back != null && (T.type != 's' || T.dynN || T.n.getAsInt() > 2);
        if (two) for (M x : maps) if (x.key.equals(key) && x.isKey() && argOf(T, x).equals(back)) two = false;
        if (two) {
            learnArg = back;
            App.log("Клавиша: теперь нажмите клавишу для обратного направления — «" + ARG_RU.get(back) + "» (Esc — пропустить)");
            changed();
            return;
        }
        learnTarget = null; learnAdd = false; learnArg = null;
        changed();
    }
    /** the messages that follow a learned CC within 0.65 s tell what kind of control it is:
     *  an encoder repeats the same value (65 65 65 / 1 1 1), a button sends only 127 and 0, a knob or fader sends changing values */
    private static void probeEnd() {
        M m = probeM;
        List<Integer> v = probeVals;
        boolean rep = probeRep;
        probeM = null;
        if (m == null || !maps.contains(m)) return;
        Target T = App.MT.get(m.key);
        String was = m.mode;
        boolean lo = false, mid = false, allBtn = true, all127 = true;
        for (int x : v) { if (x >= 1 && x <= 7) lo = true; if (x >= 65 && x <= 71) mid = true; if (x != 0 && x != 127) allBtn = false; if (x != 127) all127 = false; }
        if (T.type == 'j') { if (lo && mid) m.mode = "relsm"; }
        else if (T.type == 'a' || T.type == 's') {
            if (rep && !allBtn || rep && all127) m.mode = lo && mid ? "relsm" : (v.get(0) >= 58 && v.get(0) <= 70 ? "rel64" : "rel2");
            else if (allBtn && !rep) m.mode = "btn";
        }
        if (!m.mode.equals(was)) { save(); changed(); App.log("MIDI: «" + tInfo(m.key)[1] + "» — определён режим «" + MODES.get(m.mode) + "» (можно изменить во вкладке MIDI / Key Map)"); }
    }

    /* ---------------------------------------------------------------- incoming messages */
    private static void pickupSet(Target T, M m, double x) {
        double cur = T.get.getAsDouble();
        if (!pickup || (!Double.isNaN(m.set) && Math.abs(cur - m.set) < 0.004)) { T.set.accept(x); m.set = T.get.getAsDouble(); m.prev = x; return; }   // off, or the control is still where MIDI left it
        double prev = m.prev;
        m.prev = x;
        if (Math.abs(x - cur) < 0.04 || (!Double.isNaN(prev) && (prev - cur) * (x - cur) <= 0)) { T.set.accept(x); m.set = T.get.getAsDouble(); }      // hardware value reached / crossed the on-screen value
    }
    /* held button or key: repeated steps of a knob (inc / dec) and the turning jog (fwd / back) */
    private static void tmStop(M m) { if (m.tm != null) { m.tm.stop(); m.tm = null; } }
    static void mapStop(M m) {
        tmStop(m);
        if (m.kd) { m.kd = false; Target T = App.MT.get(m.key); if (T != null && T.type == 'h' && m.on) { m.on = false; App.safe(T.up, "key up " + m.key); } }
    }
    static void mapStopAll() { for (M m : maps) mapStop(m); }
    private static void stepRun(M m, Target T, int dir) {
        tmStop(m);
        double st = (m.step > 0 ? m.step : 5) / 100.0 * dir;
        Runnable go = () -> { if (!maps.contains(m)) { tmStop(m); return; } T.set.accept(T.get.getAsDouble() + st); m.set = T.get.getAsDouble(); };
        go.run();
        m.tm = new Timer(70, e -> go.run());
        m.tm.setInitialDelay(320);
        m.tm.start();
    }
    private static void jogRun(M m, Target T, int dir) {
        tmStop(m);
        double[] last = {EN.nowMs()};
        double sp = (m.step > 0 ? m.step : 30) / 100.0 * dir;
        m.tm = new Timer(25, e -> {
            if (!maps.contains(m)) { tmStop(m); return; }
            double now = EN.nowMs(), dt = Math.min(0.06, (now - last[0]) / 1000);
            last[0] = now;
            T.turn.accept(sp * 3.49 * dt / (2 * Math.PI));
        });
        m.tm.start();
    }
    static void applyMap(M m, Msg msg) {
        Target T = App.MT.get(m.key);
        if (T == null) return;
        char kind;
        double x = 0;
        int dl = 0;
        boolean on = false;
        if (msg.t.equals("note") || msg.t.equals("key")) { kind = 'b'; on = msg.on; }
        else if (msg.t.equals("pb")) { kind = 'c'; x = msg.raw / 16383.0; }
        else if ("btn".equals(m.mode)) { kind = 'b'; on = msg.raw >= 64; }
        else if ("abs".equals(m.mode)) {
            if (T.type == 'j') { int last = m.last; m.last = msg.raw; if (last < 0) return; kind = 'r'; dl = ((msg.raw - last + 64) & 127) - 64; }
            else { kind = 'c'; x = msg.raw / 127.0; }
        } else { kind = 'r'; int v = msg.raw; dl = "rel64".equals(m.mode) ? v - 64 : "relsm".equals(m.mode) ? (v < 64 ? v : 64 - v) : (v < 64 ? v : v - 128); }
        if (m.inv) { x = 1 - x; dl = -dl; }
        switch (T.type) {
            case 'a' -> {
                if (kind == 'c') pickupSet(T, m, x);
                else if (kind == 'r') { T.set.accept(T.get.getAsDouble() + dl / 127.0); m.set = T.get.getAsDouble(); }
                else {
                    String a = argOf(T, m);
                    if (a.equals("inc") || a.equals("dec")) { if (on) stepRun(m, T, a.equals("inc") ? 1 : -1); else tmStop(m); }
                    else if (a.equals("hold")) T.set.accept(on != m.inv ? 1 : 0);
                    else if (on) { if (a.equals("toggle")) T.set.accept(T.get.getAsDouble() > 0.5 ? 0 : 1); else T.set.accept(T.def); }
                }
            }
            case 's' -> {
                int n = T.n.getAsInt();
                if (n < 1) break;
                int cur = (int) Math.round(T.get.getAsDouble());
                if (kind == 'c') T.set.accept(Math.round(x * (n - 1)));
                else if (kind == 'r') T.set.accept(App.clamp(cur + App.clamp(dl, -4, 4), 0, n - 1));
                else if (on) {
                    String a = m.arg != null && !m.arg.isEmpty() ? m.arg : "next";
                    if (a.equals("prev")) T.set.accept((cur - 1 + n) % n);
                    else if (a.startsWith("=")) T.set.accept(App.clamp(Json.num(a.substring(1), 0), 0, n - 1));
                    else T.set.accept((cur + 1) % n);
                }
            }
            case 'b' -> {
                if (kind == 'b') { if (on) T.fire.run(); }
                else if (kind == 'c') { boolean o2 = x >= 0.5; if (o2 && !m.on) T.fire.run(); m.on = o2; }
                else if (dl > 0) T.fire.run();
            }
            case 'h' -> {
                if (kind == 'r') break;
                boolean o2 = kind == 'b' ? on : x >= 0.5;
                if (o2 != m.on) { m.on = o2; if (o2) T.down.run(); else T.up.run(); }
            }
            case 'j' -> {
                if (kind == 'r' && dl != 0) T.turn.accept(dl / (double) jogTicks);
                else if (kind == 'b') { if (on) jogRun(m, T, "back".equals(m.arg) ? -1 : 1); else tmStop(m); }
            }
            default -> { }
        }
    }
    /** one MIDI message of an input device (event thread) */
    static void handleMidi(String devName, int[] data) {
        if (data.length == 0) return;
        int st = data[0];
        if (st >= 0xF0) return;
        int hi = st & 0xF0, ch = st & 15, d1 = data.length > 1 ? data[1] : 0, d2 = data.length > 2 ? data[2] : 0;
        Msg msg;
        if (hi == 0x90 && d2 > 0) msg = new Msg("note", d1, d2, true, ch);
        else if (hi == 0x80 || hi == 0x90) msg = new Msg("note", d1, 0, false, ch);
        else if (hi == 0xB0) msg = new Msg("cc", d1, d2, false, ch);
        else if (hi == 0xE0) msg = new Msg("pb", 0, d1 | (d2 << 7), false, ch);
        else return;
        double now = EN.nowMs();
        if (learnTarget != null || now - lastMidiLog > 250) { lastMidiLog = now; App.log("MIDI " + devName + ": " + st + " " + d1 + " " + d2); }
        if (probeM != null) {
            if (now > probeUntil) probeEnd();
            else if (msg.t.equals("cc") && msg.n == probeM.n && ch == probeCh) { if (msg.raw == probeVals.get(probeVals.size() - 1)) probeRep = true; probeVals.add(msg.raw); return; }
        }
        String txt = (msg.t.equals("cc") ? "CC " + msg.n : msg.t.equals("note") ? "Note " + msg.n + (msg.on ? " ON" : " OFF") : "Pitch Bend") + " · ch " + (ch + 1) + " = " + msg.raw;
        if (learnTarget != null) { if (msg.t.equals("note") && !msg.on) return; midiLearned(msg); mon(txt + "  → назначено"); return; }
        List<M> list = midiIdx.get(msg.t + msg.n);
        List<String> hit = new ArrayList<>();
        if (list != null) for (M m : new ArrayList<>(list)) {
            if (m.ch >= 0 && m.ch != ch) continue;
            App.safe(() -> applyMap(m, msg), "midi " + m.key);
            hit.add(m.key);
        }
        mon(txt + "  → " + (hit.isEmpty() ? "не назначено" : labels(hit)));
        for (String k : hit) flash(k);
    }
    private static String labels(List<String> keys) { StringBuilder b = new StringBuilder(); for (String k : keys) b.append(b.length() > 0 ? ", " : "").append(tInfo(k)[1]); return b.toString(); }
    private static void mon(String s) { monitor = "Последнее сообщение: " + s; if (lMon != null) lMon.setText(monitor); }

    /* ---------------------------------------------------------------- computer keyboard */
    /** name of the physical key, the same names as KeyboardEvent.code in the browser versions */
    static String codeOf(KeyEvent e) {
        int k = e.getKeyCode();
        if (k >= KeyEvent.VK_A && k <= KeyEvent.VK_Z) return "Key" + (char) k;
        if (k >= KeyEvent.VK_0 && k <= KeyEvent.VK_9) return "Digit" + (char) k;
        if (k >= KeyEvent.VK_NUMPAD0 && k <= KeyEvent.VK_NUMPAD9) return "Numpad" + (k - KeyEvent.VK_NUMPAD0);
        if (k >= KeyEvent.VK_F1 && k <= KeyEvent.VK_F12) return "F" + (k - KeyEvent.VK_F1 + 1);
        return switch (k) {
            case KeyEvent.VK_SPACE -> "Space";
            case KeyEvent.VK_ENTER -> e.getKeyLocation() == KeyEvent.KEY_LOCATION_NUMPAD ? "NumpadEnter" : "Enter";
            case KeyEvent.VK_LEFT -> "ArrowLeft"; case KeyEvent.VK_RIGHT -> "ArrowRight"; case KeyEvent.VK_UP -> "ArrowUp"; case KeyEvent.VK_DOWN -> "ArrowDown";
            case KeyEvent.VK_KP_LEFT -> "ArrowLeft"; case KeyEvent.VK_KP_RIGHT -> "ArrowRight"; case KeyEvent.VK_KP_UP -> "ArrowUp"; case KeyEvent.VK_KP_DOWN -> "ArrowDown";
            case KeyEvent.VK_BACK_SPACE -> "Backspace"; case KeyEvent.VK_TAB -> "Tab"; case KeyEvent.VK_DELETE -> "Delete"; case KeyEvent.VK_INSERT -> "Insert";
            case KeyEvent.VK_HOME -> "Home"; case KeyEvent.VK_END -> "End"; case KeyEvent.VK_PAGE_UP -> "PageUp"; case KeyEvent.VK_PAGE_DOWN -> "PageDown"; case KeyEvent.VK_CAPS_LOCK -> "CapsLock";
            case KeyEvent.VK_MINUS -> "Minus"; case KeyEvent.VK_EQUALS -> "Equal"; case KeyEvent.VK_OPEN_BRACKET -> "BracketLeft"; case KeyEvent.VK_CLOSE_BRACKET -> "BracketRight";
            case KeyEvent.VK_BACK_SLASH -> "Backslash"; case KeyEvent.VK_SEMICOLON -> "Semicolon"; case KeyEvent.VK_QUOTE -> "Quote"; case KeyEvent.VK_COMMA -> "Comma"; case KeyEvent.VK_PERIOD -> "Period";
            case KeyEvent.VK_SLASH -> "Slash"; case KeyEvent.VK_BACK_QUOTE -> "Backquote";
            case KeyEvent.VK_ADD -> "NumpadAdd"; case KeyEvent.VK_SUBTRACT -> "NumpadSubtract"; case KeyEvent.VK_MULTIPLY -> "NumpadMultiply"; case KeyEvent.VK_DIVIDE -> "NumpadDivide"; case KeyEvent.VK_DECIMAL -> "NumpadDecimal";
            case KeyEvent.VK_ESCAPE -> "Escape";
            case KeyEvent.VK_SHIFT, KeyEvent.VK_CONTROL, KeyEvent.VK_ALT, KeyEvent.VK_ALT_GRAPH, KeyEvent.VK_META, KeyEvent.VK_WINDOWS, KeyEvent.VK_UNDEFINED -> null;
            default -> "VK" + k;
        };
    }
    private static final java.util.Set<String> down = new java.util.HashSet<>();
    /** all key events of the program pass here; true = the key is used up */
    static boolean onKey(KeyEvent e) {
        if (e.getID() == KeyEvent.KEY_TYPED) return !keyEat.isEmpty() || (learnTarget != null);
        if (e.getID() != KeyEvent.KEY_PRESSED && e.getID() != KeyEvent.KEY_RELEASED) return false;
        java.awt.Window w = KeyboardFocusManager.getCurrentKeyboardFocusManager().getActiveWindow();
        if (w != null && w != Main.frame) return false;                      // a dialog is open
        String code = codeOf(e);
        String mods = (e.isControlDown() ? "C" : "") + (e.isAltDown() ? "A" : "") + (e.isShiftDown() ? "S" : "");
        boolean typing = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof JTextComponent;
        return e.getID() == KeyEvent.KEY_PRESSED ? keyDown(code, mods, typing) : keyUp(code);
    }
    static boolean keyDown(String code, String mods, boolean typing) {
        if ("Escape".equals(code)) { if (learnTarget != null) { learnCancel(); App.log("Learn: отменено"); return true; } return false; }
        if (code == null) return false;
        boolean repeat = !down.add(code);
        if (learnTarget != null) { keyEat = code; if (!repeat) keyLearned(code, mods); return true; }
        if (keyEat.equals(code) && repeat) return true;                       // the key that was just learned is still held: do not fire it
        if (!keys || typing) return false;
        List<M> list = keyIdx.get(code);
        if (list == null) return false;
        List<M> hit = new ArrayList<>();
        for (M m : list) if (m.mods.equals(mods)) hit.add(m);
        if (hit.isEmpty()) return false;
        if (repeat) return true;
        List<String> hk = new ArrayList<>();
        for (M m : hit) { m.kd = true; App.safe(() -> applyMap(m, new Msg("key", 0, 0, true, 0)), "key " + m.key); flash(m.key); hk.add(m.key); }
        mon(keyTxt(hit.get(0)) + "  → " + labels(hk));
        return true;
    }
    static boolean keyUp(String code) {
        if (code == null) return false;
        down.remove(code);
        boolean any = false;
        if (keyEat.equals(code)) { keyEat = ""; any = true; }
        List<M> list = keyIdx.get(code);
        if (list != null) for (M m : new ArrayList<>(list)) {
            if (!m.kd) continue;
            any = true; m.kd = false;
            App.safe(() -> applyMap(m, new Msg("key", 0, 0, false, 0)), "key " + m.key);
        }
        return any;
    }
    /** the window lost the focus: nothing stays "held" */
    static void keysRelease() {
        down.clear();
        for (M m : maps) if (m.kd) { m.kd = false; App.safe(() -> applyMap(m, new Msg("key", 0, 0, false, 0)), "key " + m.key); }
    }

    /* ---------------------------------------------------------------- MIDI devices (javax.sound.midi) */
    static final class In { MidiDevice dev; Transmitter tr; String name; boolean open; }
    static final List<In> ins = new ArrayList<>();
    static final List<MidiDevice> outs = new ArrayList<>();
    static final java.util.Set<String> offNames = new java.util.HashSet<>();
    static String outName = "", inFilter = "all";
    private static MidiDevice outDev;
    static boolean midiRun;
    static List<Object> deviceNames() {
        List<Object> l = new ArrayList<>();
        for (In i : ins) l.add("in: " + i.name + (i.open ? "" : " (выключен)"));
        for (MidiDevice d : outs) l.add("out: " + d.getDeviceInfo().getName());
        return l;
    }
    static void refreshDevices() {
        for (In i : ins) closeIn(i);
        ins.clear(); outs.clear();
        try {
            for (MidiDevice.Info info : MidiSystem.getMidiDeviceInfo()) {
                MidiDevice d;
                try { d = MidiSystem.getMidiDevice(info); } catch (Exception e) { continue; }
                if (d instanceof Sequencer || d instanceof Synthesizer) continue;
                if (d.getMaxTransmitters() != 0) {
                    In in = new In();
                    in.dev = d; in.name = info.getName();
                    ins.add(in);
                    if (!offNames.contains(in.name)) openIn(in);
                }
                if (d.getMaxReceivers() != 0) outs.add(d);
            }
        } catch (Throwable e) {
            App.log("MIDI: " + e);
        }
        int n = 0;
        for (In i : ins) if (i.open) n++;
        App.log("MIDI: входов " + ins.size() + " (открыто " + n + "), выходов " + outs.size());
        devUi();
        onChange.run();
    }
    private static void openIn(In in) {
        try {
            if (!in.dev.isOpen()) in.dev.open();
            in.tr = in.dev.getTransmitter();
            final String name = in.name;
            in.tr.setReceiver(new Receiver() {
                @Override public void send(MidiMessage msg, long ts) {
                    if (!(msg instanceof ShortMessage sm) || sm.getStatus() >= 0xF0) return;
                    int[] d = {sm.getStatus(), sm.getData1(), sm.getData2()};
                    SwingUtilities.invokeLater(() -> { if (inFilter.equals("all") || inFilter.equals(name)) handleMidi(name, d); });
                }
                @Override public void close() { }
            });
            in.open = true;
        } catch (Exception e) {
            in.open = false;
            App.log("MIDI: вход «" + in.name + "» не открылся (занят другой программой?): " + e.getMessage());
        }
    }
    private static void closeIn(In in) {
        try { if (in.tr != null) in.tr.close(); if (in.dev.isOpen()) in.dev.close(); } catch (Exception e) { /* nothing to do */ }
        in.tr = null; in.open = false;
    }
    static void midiOut(int... bytes) throws Exception {
        MidiDevice d = null;
        for (MidiDevice x : outs) if (x.getDeviceInfo().getName().equals(outName)) d = x;
        if (d == null) throw new IllegalStateException("MIDI Output не выбран (вкладка MIDI / Key Map)");
        if (outDev != d) { if (outDev != null && outDev.isOpen()) outDev.close(); outDev = d; }
        if (!d.isOpen()) d.open();
        ShortMessage m = bytes.length == 1 ? new ShortMessage(bytes[0]) : new ShortMessage(bytes[0] & 0xF0, bytes[0] & 15, bytes[1], bytes.length > 2 ? bytes[2] : 0);
        d.getReceiver().send(m, -1);
    }
    static void startStop() {
        midiRun = !midiRun;
        try { midiOut(midiRun ? 0xFA : 0xFC); App.log("MIDI " + (midiRun ? "START" : "STOP") + " → " + outName); }
        catch (Exception e) { App.log("MIDI START/STOP: " + e.getMessage()); }
    }
    static String inLabel() {
        int n = 0;
        for (In i : ins) if (i.open) n++;
        return ins.isEmpty() ? "нет" : n + " из " + ins.size();
    }

    /* ---------------------------------------------------------------- screen: tab "MIDI / Key Map" */
    private static final class Row { String key, group, label; }
    private static final List<Row> rows = new ArrayList<>();
    private static final Map<String, Double> flashT = new HashMap<>();
    private static JTable table; private static AbstractTableModel model;
    private static JTextField tFilter; private static JCheckBox kOnly, kPickup, kKeys;
    private static JSpinner nJog; private static JLabel lCount, lMon; private static JPanel editor, devBox;
    private static JComboBox<Opt> cIn, cOut;
    private static JButton bLearn, bAdd, bClear;
    private static double clearArm;
    private static boolean filling;

    private static void flash(String key) {
        flashT.put(key, EN.nowMs());
        if (table != null && table.isShowing()) { table.repaint(); EN.later(200, table::repaint); }
    }
    static java.util.Set<String> mappedKeys() { java.util.Set<String> s = new java.util.HashSet<>(); for (M m : maps) s.add(m.key); return s; }
    private static String cell(String key) {
        Target T = App.MT.get(key);
        StringBuilder b = new StringBuilder();
        for (M m : maps) {
            if (!m.key.equals(key)) continue;
            if (b.length() > 0) b.append("   |   ");
            b.append(srcTxt(m));
            if (m.t.equals("cc") && !"abs".equals(m.mode)) b.append(" (").append(MODES.get(m.mode)).append(")");
            if (isBtnSrc(m) && (T.type == 'a' || T.type == 's' || T.type == 'j')) { String a = argOf(T, m); b.append(" [").append(ARG_RU.getOrDefault(a, a)).append("]"); }
            if (m.inv) b.append(" инв.");
        }
        if (key.equals(learnTarget)) b.append(b.length() > 0 ? "   |   " : "").append(learnArg != null ? "… жду клавишу «" + ARG_RU.get(learnArg) + "» (Esc — пропустить)" : "… жду MIDI-сообщение или клавишу" + (learnAdd ? " (дополнительная привязка)" : ""));
        return b.length() == 0 ? "—" : b.toString();
    }
    static void renderTable() {
        if (table == null) return;
        String sel = selectedKey();
        String q = tFilter.getText().trim().toLowerCase();
        boolean only = kOnly.isSelected();
        java.util.Set<String> mapped = mappedKeys();
        List<String> keysL = new ArrayList<>(App.MT.keySet());
        List<String[]> inf = new ArrayList<>();
        for (String k : keysL) inf.add(tInfo(k));
        Integer[] idx = new Integer[keysL.size()];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> { int d = G_ORDER.indexOf(inf.get(a)[0]) - G_ORDER.indexOf(inf.get(b)[0]); return d != 0 ? d : a - b; });
        rows.clear();
        String lastG = "";
        for (int i : idx) {
            String k = keysL.get(i);
            String[] in = inf.get(i);
            if (!q.isEmpty() && !(in[1] + " " + in[0] + " " + k).toLowerCase().contains(q)) continue;
            if (only && !mapped.contains(k) && !k.equals(learnTarget)) continue;
            if (!in[0].equals(lastG)) { lastG = in[0]; Row g = new Row(); g.group = in[0]; rows.add(g); }
            Row r = new Row(); r.key = k; r.group = in[0]; r.label = in[1];
            rows.add(r);
        }
        model.fireTableDataChanged();
        String want = learnTarget != null ? learnTarget : sel;
        if (want != null) for (int i = 0; i < rows.size(); i++) if (want.equals(rows.get(i).key)) { table.setRowSelectionInterval(i, i); if (learnTarget != null) table.scrollRectToVisible(table.getCellRect(i, 0, true)); break; }
        int nk = 0;
        for (M m : maps) if (m.isKey()) nk++;
        lCount.setText("Контролов: " + App.MT.size() + " • привязок: " + maps.size() + " (MIDI " + (maps.size() - nk) + ", клавиатура " + nk + ")");
        renderEditor();
    }
    private static String selectedKey() { int r = table == null ? -1 : table.getSelectedRow(); return r >= 0 && r < rows.size() ? rows.get(r).key : null; }

    private static JComboBox<Opt> pick(List<Opt> opts, String cur, java.util.function.Consumer<String> fn) {
        JComboBox<Opt> c = UI.combo(0);
        for (Opt o : opts) c.addItem(o);
        UI.select(c, cur);
        c.addActionListener(e -> { if (!filling) fn.accept(UI.val(c)); });
        return c;
    }
    private static void edited(M m) { mapStop(m); m.on = false; m.last = -1; m.set = Double.NaN; m.prev = Double.NaN; save(); changed(); }
    private static void renderEditor() {
        if (editor == null) return;
        filling = true;
        editor.removeAll();
        String key = selectedKey();
        Target T = key == null ? null : App.MT.get(key);
        boolean wait = key != null && key.equals(learnTarget);
        bLearn.setEnabled(T != null); bAdd.setEnabled(T != null);
        bLearn.setText(wait && !learnAdd ? "Отмена" : "Learn");
        UI.style(bLearn, "blue", wait && !learnAdd);
        UI.style(bAdd, "", wait && learnAdd);
        if (T == null) editor.add(UI.row(UI.note("Выберите контрол в таблице. Learn — назначить, «+ ещё» — добавить вторую привязку.")));
        else {
            String[] in = tInfo(key);
            JLabel t = UI.label(in[1] + "  (" + in[0] + ")"); t.setFont(UI.font(12f, Font.BOLD));
            editor.add(UI.row(t));
            editor.add(UI.row(UI.note(typeRu(T.type) + (T.type == 's' && !T.dynN ? " · " + T.n.getAsInt() + " положения" : "") + " • имя: " + key)));
            boolean any = false;
            for (M m : new ArrayList<>(maps)) {
                if (!m.key.equals(key)) continue;
                any = true;
                JPanel r = UI.row();
                JLabel s = UI.label(srcTxt(m)); s.setFont(UI.font(12f, Font.BOLD)); s.setForeground(m.isKey() ? new Color(0x9fe8b0) : new Color(0xffb347));
                r.add(s);
                if (!m.isKey()) {
                    List<Opt> ch = new ArrayList<>();
                    ch.add(new Opt("-1", "любой канал"));
                    for (int c = 0; c < 16; c++) ch.add(new Opt(String.valueOf(c), "ch " + (c + 1)));
                    r.add(pick(ch, String.valueOf(m.ch), v -> { m.ch = Json.integer(v, -1); edited(m); }));
                }
                if (m.t.equals("cc")) {
                    List<Opt> md = new ArrayList<>();
                    MODES.forEach((k, v) -> md.add(new Opt(k, v)));
                    r.add(pick(md, m.mode, v -> { m.mode = v; m.arg = null; m.step = 0; edited(m); }));
                }
                if (isBtnSrc(m) && T.type == 'a') {
                    String a = argOf(T, m);
                    r.add(pick(List.of(new Opt("inc", "шаг ▲ больше (удержание — повтор)"), new Opt("dec", "шаг ▼ меньше (удержание — повтор)"), new Opt("def", "нажатие: в исходное положение"),
                        new Opt("hold", "удержание: максимум, отпущено: минимум"), new Opt("toggle", "нажатие: минимум ↔ максимум")), a, v -> { m.arg = v; m.step = 0; edited(m); }));
                    if (a.equals("inc") || a.equals("dec")) {
                        List<Opt> so = new ArrayList<>();
                        for (int v : STEPS) so.add(new Opt(String.valueOf(v), "шаг " + v + " %"));
                        r.add(pick(so, String.valueOf(m.step > 0 ? m.step : 5), v -> { m.step = Json.integer(v, 5); edited(m); }));
                    }
                }
                if (isBtnSrc(m) && T.type == 'j') {
                    r.add(pick(List.of(new Opt("fwd", "крутить вперёд (+)"), new Opt("back", "крутить назад (−)")), m.arg == null ? "fwd" : m.arg, v -> { m.arg = v; edited(m); }));
                    List<Opt> so = new ArrayList<>();
                    for (int v : JOG_SP) so.add(new Opt(String.valueOf(v), "скорость " + v + " %"));
                    r.add(pick(so, String.valueOf(m.step > 0 ? m.step : 30), v -> { m.step = Json.integer(v, 30); edited(m); }));
                }
                if (isBtnSrc(m) && T.type == 's') {
                    List<Opt> so = new ArrayList<>(List.of(new Opt("next", "следующее положение"), new Opt("prev", "предыдущее положение")));
                    if (!T.dynN) for (int p = 0; p < T.n.getAsInt(); p++) so.add(new Opt("=" + p, "→ " + (T.labels != null ? T.labels[p] : "положение " + (p + 1))));
                    r.add(pick(so, m.arg == null ? "next" : m.arg, v -> { m.arg = v; m.step = 0; edited(m); }));
                }
                if (!m.isKey() && !(isBtnSrc(m) && T.type != 'a')) {
                    JCheckBox inv = UI.check("инв.");
                    inv.setSelected(m.inv);
                    inv.setToolTipText("Инвертировать направление");
                    inv.addActionListener(e -> { m.inv = inv.isSelected(); edited(m); });
                    r.add(inv);
                }
                JButton del = UI.btn("×", "");
                del.setToolTipText("Удалить привязку");
                del.addActionListener(e -> { mapStop(m); maps.remove(m); save(); changed(); });
                r.add(del);
                editor.add(r);
            }
            if (wait) { JLabel w = UI.label(learnArg != null ? "… жду клавишу «" + ARG_RU.get(learnArg) + "» (Esc — пропустить)" : "… жду MIDI-сообщение или клавишу" + (learnAdd ? " (дополнительная привязка)" : "")); w.setForeground(new Color(0xffb347)); editor.add(UI.row(w)); }
            else if (!any) editor.add(UI.row(UI.note("Привязок нет.")));
        }
        editor.add(Box.createVerticalGlue());
        editor.revalidate(); editor.repaint();
        filling = false;
    }
    static void optUi() { if (kPickup == null) return; filling = true; kPickup.setSelected(pickup); nJog.setValue(jogTicks); kKeys.setSelected(keys); filling = false; }
    private static void devUi() {
        if (devBox == null) return;
        filling = true;
        devBox.removeAll();
        if (ins.isEmpty()) devBox.add(UI.row(UI.note("MIDI-входов нет. Подключите контроллер (USB-MIDI) и нажмите «Обновить MIDI».")));
        for (In in : ins) {
            JCheckBox c = UI.check(in.name + (in.open ? "" : offNames.contains(in.name) ? " (выключен)" : " (не открылся)"));
            c.setSelected(in.open);
            c.addActionListener(e -> {
                if (c.isSelected()) { offNames.remove(in.name); openIn(in); } else { offNames.add(in.name); closeIn(in); }
                App.log("MIDI input " + (in.open ? "enabled" : "disabled") + ": " + in.name);
                save(); devUi(); onChange.run();
            });
            devBox.add(UI.row(c));
        }
        List<Opt> io = new ArrayList<>(List.of(new Opt("all", "Все входы")));
        for (In in : ins) io.add(new Opt(in.name, in.name));
        UI.fill(cIn, io, inFilter);
        List<Opt> oo = new ArrayList<>(List.of(new Opt("", "MIDI Output: нет")));
        for (MidiDevice d : outs) oo.add(new Opt(d.getDeviceInfo().getName(), d.getDeviceInfo().getName()));
        cOut.removeAllItems();
        for (Opt o : oo) cOut.addItem(o);
        if (!UI.select(cOut, outName)) cOut.setSelectedIndex(0);
        devBox.revalidate(); devBox.repaint();
        filling = false;
    }

    static JComponent panel() {
        JPanel p = new JPanel(new BorderLayout(6, 4));
        p.setBackground(UI.BG);
        p.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        tFilter = new JTextField(14);
        kOnly = UI.check("только назначенные");
        bLearn = UI.btn("Learn", "blue"); bAdd = UI.btn("+ ещё", "");
        bAdd.setToolTipText("Добавить ещё одну привязку к этому контролу (например, второй контроллер или отдельные кнопки «вперёд» и «назад»)");
        kPickup = UI.check("Soft takeover"); kPickup.setToolTipText("Ручка контроллера «подхватывает» экранную только когда дойдёт до её положения");
        kKeys = UI.check("Клавиатура");
        nJog = new JSpinner(new SpinnerNumberModel(256, 16, 8192, 16)); nJog.setPreferredSize(new Dimension(70, 24));
        JButton bKeyPreset = UI.btn("Пресет клавиатуры", ""), bPreset = UI.btn("Пресет DJM-800", ""), bExport = UI.btn("Export JSON", ""), bImport = UI.btn("Import JSON", "");
        bClear = UI.btn("Очистить всё", "");
        lCount = UI.note(""); lMon = UI.note(monitor);
        JPanel top = new JPanel();
        top.setOpaque(false);
        top.setLayout(new BoxLayout(top, BoxLayout.Y_AXIS));
        top.add(UI.row(UI.note("Поиск"), tFilter, kOnly, bLearn, bAdd, kPickup, UI.note("Jog: тиков на оборот"), nJog, kKeys, bKeyPreset, bPreset, bExport, bImport, bClear));
        top.add(UI.row(lCount, lMon));
        p.add(top, BorderLayout.NORTH);

        model = new AbstractTableModel() {
            @Override public int getRowCount() { return rows.size(); }
            @Override public int getColumnCount() { return 3; }
            @Override public String getColumnName(int c) { return new String[] {"Контрол", "Тип", "MIDI / клавиши"}[c]; }
            @Override public Object getValueAt(int r, int c) {
                Row x = rows.get(r);
                if (x.key == null) return c == 0 ? x.group : "";
                Target T = App.MT.get(x.key);
                return c == 0 ? x.label : c == 1 ? typeRu(T.type) + (T.type == 's' && !T.dynN ? " · " + T.n.getAsInt() : "") : cell(x.key);
            }
        };
        table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setRowHeight(22);
        table.setFocusable(false);
        table.setShowVerticalLines(false);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(250);
        table.getColumnModel().getColumn(1).setPreferredWidth(130);
        table.getColumnModel().getColumn(2).setPreferredWidth(480);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable t, Object v, boolean sel, boolean foc, int r, int c) {
                Row x = rows.get(r);
                Component k = super.getTableCellRendererComponent(t, v, sel && x.key != null, false, r, c);
                boolean hit = x.key != null && EN.nowMs() - flashT.getOrDefault(x.key, -1e9) < 180, wait = x.key != null && x.key.equals(learnTarget);
                k.setFont(UI.font(12f, x.key == null || c == 0 ? Font.BOLD : Font.PLAIN));
                if (x.key == null) { k.setBackground(new Color(0x1b1b1e)); k.setForeground(new Color(0xffb347)); }
                else if (wait) { k.setBackground(new Color(0x4a3208)); k.setForeground(Color.WHITE); }
                else if (hit) { k.setBackground(new Color(0x14501f)); k.setForeground(Color.WHITE); }
                else if (!sel) { k.setBackground(UI.BG2); k.setForeground(c == 2 && "—".equals(v) ? UI.MUTED : UI.TXT); }
                return k;
            }
        });
        table.getSelectionModel().addListSelectionListener(e -> { if (!e.getValueIsAdjusting()) renderEditor(); });
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) { if (e.getClickCount() == 2) { String k = selectedKey(); if (k != null) learnStart(k, false); } }
        });
        JScrollPane sp = new JScrollPane(table);
        sp.getVerticalScrollBar().setUnitIncrement(22);
        p.add(sp, BorderLayout.CENTER);

        JPanel right = new UI.VPanel();                                   // the whole right column scrolls when the panel is low
        right.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        editor = new JPanel();
        editor.setLayout(new BoxLayout(editor, BoxLayout.Y_AXIS));
        editor.setBackground(UI.BG2);
        editor.setAlignmentX(Component.LEFT_ALIGNMENT);
        editor.setBorder(BorderFactory.createTitledBorder(BorderFactory.createLineBorder(UI.LINE), "Привязки выбранного контрола"));
        right.add(editor);
        right.add(Box.createVerticalStrut(6));
        JPanel dv = new JPanel();
        dv.setLayout(new BoxLayout(dv, BoxLayout.Y_AXIS));
        dv.setBackground(UI.BG2);
        dv.setBorder(BorderFactory.createTitledBorder(BorderFactory.createLineBorder(UI.LINE), "MIDI-устройства"));
        cIn = UI.combo(190); cOut = UI.combo(190);
        JButton bRef = UI.btn("Обновить MIDI", "blue"), bNote = UI.btn("Test Note", ""), bCc = UI.btn("Test CC31", "");
        dv.add(UI.row(bRef, UI.note("Слушать"), cIn, cOut));
        dv.add(UI.row(bNote, bCc, UI.note("Входы открываются при запуске; снимите галочку, чтобы отдать порт другой программе.")));
        devBox = new JPanel();
        devBox.setLayout(new BoxLayout(devBox, BoxLayout.Y_AXIS));
        devBox.setOpaque(false);
        dv.add(devBox);
        dv.setAlignmentX(Component.LEFT_ALIGNMENT);
        right.add(dv);
        JScrollPane rs = UI.scroll(right);
        rs.setPreferredSize(new Dimension(560, 100));
        p.add(rs, BorderLayout.EAST);

        tFilter.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e) { renderTable(); }
            @Override public void removeUpdate(DocumentEvent e) { renderTable(); }
            @Override public void changedUpdate(DocumentEvent e) { renderTable(); }
        });
        kOnly.addActionListener(e -> renderTable());
        bLearn.addActionListener(e -> { String k = selectedKey(); if (k != null) learnStart(k, false); });
        bAdd.addActionListener(e -> { String k = selectedKey(); if (k != null) learnStart(k, true); });
        kPickup.addActionListener(e -> { if (filling) return; pickup = kPickup.isSelected(); save(); App.log("MIDI Soft takeover: " + (pickup ? "ON" : "OFF")); });
        nJog.addChangeListener(e -> { if (filling) return; jogTicks = (int) App.clamp(((Number) nJog.getValue()).intValue(), 16, 8192); save(); });
        kKeys.addActionListener(e -> { if (filling) return; keys = kKeys.isSelected(); if (!keys) keysRelease(); save(); App.log("Клавиатура: управление " + (keys ? "включено" : "выключено")); });
        bKeyPreset.addActionListener(e -> { int n = keyPresetAdd(); save(); changed(); App.log("Клавиатура: стандартные клавиши — добавлено " + n + " из " + KEY_DEF.length + " (Пробел / Enter — Play A / B, ← / → — кроссфейдер, R — запись)" + (n < KEY_DEF.length ? "; занятые клавиши оставлены как есть" : "")); });
        bPreset.addActionListener(e -> { for (M m : presetMaps()) put(m, false); save(); changed(); App.log("MIDI: пресет DJM-800 добавлен (" + (CC_DEF.size() + NOTE_DEF.size()) + " привязок, любой канал)"); });
        bClear.addActionListener(e -> {
            double now = EN.nowMs();
            if (now - clearArm > 4000 && !UI.headlessDialogs) {
                clearArm = now; bClear.setText("Точно очистить? Нажмите ещё раз"); UI.style(bClear, "red", false);
                EN.later(4000, () -> { bClear.setText("Очистить всё"); UI.style(bClear, "", false); });
                return;
            }
            clearAll();
            bClear.setText("Очистить всё"); UI.style(bClear, "", false);
        });
        bExport.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setSelectedFile(new File("djm800-midi-map.json"));
            fc.setFileFilter(new FileNameExtensionFilter("JSON", "json"));
            if (fc.showSaveDialog(p) != JFileChooser.APPROVE_OPTION) return;
            try { Files.writeString(fc.getSelectedFile().toPath(), Json.pretty(exportObj()), StandardCharsets.UTF_8); App.log("Export: " + fc.getSelectedFile()); }
            catch (Exception x) { App.log("Export: " + x.getMessage()); }
        });
        bImport.addActionListener(e -> {
            JFileChooser fc = new JFileChooser();
            fc.setFileFilter(new FileNameExtensionFilter("JSON", "json"));
            if (fc.showOpenDialog(p) != JFileChooser.APPROVE_OPTION) return;
            try { importText(Files.readString(fc.getSelectedFile().toPath(), StandardCharsets.UTF_8)); } catch (Exception x) { App.log("MIDI import: " + x.getMessage()); }
        });
        bRef.addActionListener(e -> refreshDevices());
        cIn.addActionListener(e -> { if (!filling) { inFilter = UI.val(cIn); App.log("MIDI Input: " + cIn.getSelectedItem()); } });
        cOut.addActionListener(e -> { if (!filling) { outName = UI.val(cOut); save(); App.log("MIDI Output: " + cOut.getSelectedItem()); } });
        bNote.addActionListener(e -> { try { midiOut(0x90, 60, 100); EN.later(300, () -> { try { midiOut(0x80, 60, 0); } catch (Exception x) { /* closed meanwhile */ } }); App.log("MIDI Test Note → " + outName); } catch (Exception x) { App.log(x.getMessage()); } });
        bCc.addActionListener(e -> { try { midiOut(0xB0, 31, 64); App.log("MIDI Test CC31 → " + outName); } catch (Exception x) { App.log(x.getMessage()); } });
        optUi(); devUi(); renderTable();
        return p;
    }
    static void clearAll() {
        clearArm = 0;
        mapStopAll(); maps.clear(); learnCancel(); save(); changed();
        App.log("Все привязки MIDI и клавиатуры удалены (стандартные клавиши возвращает кнопка «Пресет клавиатуры»)");
    }
}
