package djm;

import djm.App.Deck;
import djm.App.Track;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Image;
import java.awt.KeyboardFocusManager;
import java.awt.LayoutManager;
import java.awt.Rectangle;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.TransferHandler;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.AbstractTableModel;

/**
 * DJM-800 DJ App, version 12: native window (Java Swing). The sound is made by the engine (DJM800.exe, Rust), which
 * starts this program and gives it the port: java ... djm.Main --port N.
 */
public final class Main {
    private Main() {}
    static JFrame frame;
    static Rig rig;
    static JTabbedPane tabs;
    static JTextArea logArea;
    static JButton bRec, bLearn;
    static JLabel pEngine, pAudio, pMidi, pLoad, mixInfo;
    static final DeckBar[] bars = new DeckBar[2];
    static JPanel mixBar;
    static boolean ready;
    private static int tick, bottomH;                 // bottomH: height of the lower panels chosen by the user (0 = automatic)
    static JTable libTable;
    private static AbstractTableModel libModel;
    private static boolean libFilling;

    public static void main(String[] args) {
        String settings = null;
        int testPort = 0, splash = -1;                 // splash: loops of the start animation; -1 = not said
        for (int i = 0; i < args.length; i++) {
            String a = args[i], v = i + 1 < args.length ? args[i + 1] : "";
            switch (a) {
                case "--port" -> { EN.port = Json.integer(v, EN.port); i++; }
                case "--settings" -> { settings = v; i++; }
                case "--test-port" -> { testPort = Json.integer(v, 0); i++; }
                case "--splash" -> { splash = Math.max(1, Json.integer(v, Splash.LOOPS)); i++; }     // tests: play it N times
                case "--no-splash" -> splash = 0;
                default -> { }
            }
        }
        final String st = settings;
        final int tp = testPort;
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> { e.printStackTrace(); SwingUtilities.invokeLater(() -> App.log("(!) " + e)); });
        /* 12.5.1: the start animation first; the program is built behind it. The tests start without it unless they ask. */
        final int sp = splash >= 0 ? splash : testPort > 0 ? 0 : Splash.LOOPS;
        final Runnable build = () -> {
            try { start(st, tp); }
            catch (Throwable e) {
                e.printStackTrace();
                if (Splash.win != null) Splash.win.dispose();
                if (!GraphicsEnvironment.isHeadless()) JOptionPane.showMessageDialog(null, "DJM-800 DJ App не запустился:\n" + e, "DJM-800 DJ App", JOptionPane.ERROR_MESSAGE);
                System.exit(2);
            }
        };
        SwingUtilities.invokeLater(() -> { if (sp > 0) Splash.show(sp, build); else build.run(); });
    }

    /** a pill in the top bar */
    private static JLabel pill(String t) {
        JLabel l = new JLabel(t);
        l.setFont(UI.font(11f, Font.PLAIN));
        l.setForeground(UI.MUTED);
        l.setOpaque(true);
        l.setBackground(new Color(0x0b0b0c));
        l.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x2c2c2f)), BorderFactory.createEmptyBorder(3, 9, 3, 9)));
        return l;
    }
    private static void setPill(JLabel l, String t, int state) {       // 0 neutral, 1 good, 2 bad
        if (!t.equals(l.getText())) l.setText(t);
        Color c = state == 1 ? new Color(0x7ee08a) : state == 2 ? new Color(0xff6b6b) : UI.MUTED;
        if (!c.equals(l.getForeground())) l.setForeground(c);
    }

    static void start(String settings, int testPort) {
        Store.init(settings);
        UI.theme();
        Dev.load();
        if (testPort > 0) UI.headlessDialogs = true;

        frame = new JFrame("DJM-800 DJ App " + App.VERSION + " — CDJ-1000MK3 × 2 + DJM-800");
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        List<Image> icons = new ArrayList<>();
        for (int s : new int[] {16, 32, 48, 256}) {
            try (java.io.InputStream in = Main.class.getResourceAsStream("/djm/icon" + s + ".png")) { if (in != null) icons.add(ImageIO.read(in)); } catch (Exception e) { /* no icon: default one */ }
        }
        if (!icons.isEmpty()) frame.setIconImages(icons);

        /* ---- top bar ---- */
        JPanel top = new JPanel() {
            @Override protected void paintComponent(Graphics g) {
                ((Graphics2D) g).setPaint(new GradientPaint(0, 0, new Color(0x1a1a1c), 0, getHeight(), new Color(0x0d0d0e)));
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setColor(new Color(0x2a2a2c)); g.fillRect(0, getHeight() - 1, getWidth(), 1);
            }
        };
        top.setLayout(new BoxLayout(top, BoxLayout.X_AXIS));
        top.setBorder(BorderFactory.createEmptyBorder(6, 12, 7, 12));
        JLabel title = new JLabel("DJM-800 • CDJ-1000MK3");
        title.setFont(UI.font(15f, Font.BOLD)); title.setForeground(Color.WHITE);
        JLabel ver = UI.note("v" + App.VERSION + " • Java UI + Rust audio engine");
        JButton bDemo = UI.btn("DEMO", "blue"), bAdd = UI.btn("+ Треки", ""), bTone = UI.btn("Test Tone", "");
        bLearn = UI.btn("MIDI / KEY LEARN", "");
        bRec = UI.btn("● REC", "red");
        bDemo.setToolTipText("Загрузить два демонстрационных трека (124 и 128 BPM) в деки A и B");
        bAdd.setToolTipText("Добавить MP3 / WAV / FLAC / OGG / M4A в библиотеку (можно и перетащить файлы в окно)");
        bLearn.setToolTipText("Включите, щёлкните по ручке / кнопке на экране, затем подвигайте контрол на MIDI-контроллере или нажмите клавишу");
        pEngine = pill("Движок: подключение…"); pAudio = pill("Звук: —"); pMidi = pill("MIDI: —"); pLoad = pill("DSP —");
        top.add(title); top.add(Box.createHorizontalStrut(10)); top.add(ver); top.add(Box.createHorizontalStrut(14));
        for (Component c : new Component[] {bDemo, bAdd, bTone, bLearn, bRec}) { top.add(c); top.add(Box.createHorizontalStrut(6)); }
        top.add(Box.createHorizontalGlue());
        for (Component c : new Component[] {pEngine, pAudio, pMidi, pLoad}) { top.add(Box.createHorizontalStrut(6)); top.add(c); }
        bDemo.addActionListener(e -> { if (ready) App.loadDemos(); });
        bAdd.addActionListener(e -> chooseFiles());
        bTone.addActionListener(e -> { if (ready) App.testTone(880); });
        bLearn.addActionListener(e -> setLearn(!Midi.learnMode));
        bRec.addActionListener(e -> { if (ready && !Midi.pickLearn("rec")) Dev.toggleRec(); });

        /* ---- rig + bars under it ---- */
        rig = new Rig();
        // keys belong to the rig unless the user is typing: the rig takes the keyboard focus at the start and on every click
        rig.setFocusable(true);
        rig.addMouseListener(new MouseAdapter() { @Override public void mousePressed(MouseEvent e) { rig.requestFocusInWindow(); } });
        mixBar = new JPanel(new BorderLayout());
        mixBar.setBackground(new Color(0x0d0d0e));
        mixBar.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x232326)), BorderFactory.createEmptyBorder(5, 8, 5, 8)));
        mixInfo = UI.note("");
        mixInfo.setVerticalAlignment(JLabel.TOP);
        mixBar.add(mixInfo, BorderLayout.CENTER);
        final JPanel rigBox = new JPanel(null);
        rigBox.setBackground(new Color(0x060607));
        rigBox.add(rig); rigBox.add(mixBar);

        /* ---- tabs + log ---- */
        tabs = new JTabbedPane();
        tabs.setFocusable(false);
        UI.tabs(tabs);
        tabs.addTab("Library", libPanel());
        tabs.addTab("Devices", Dev.panel());
        tabs.addTab("MIDI / Key Map", new JPanel());                       // filled when the controls exist
        tabs.addTab("Recordings", Dev.recPanel());
        tabs.addTab("Setup", setupPanel());
        tabs.addTab("Remote / Net MIDI", Remote.panel());
        logArea = new JTextArea();
        logArea.setEditable(false); logArea.setFocusable(false);
        logArea.setBackground(Color.BLACK); logArea.setForeground(new Color(0x9fe8b0));
        logArea.setFont(UI.monoFont(11f, Font.PLAIN));
        logArea.setLineWrap(true); logArea.setWrapStyleWord(true);
        logArea.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        JScrollPane logScroll = new JScrollPane(logArea);
        logScroll.setBorder(BorderFactory.createLineBorder(new Color(0x232326)));
        for (String l : App.logLines) logArea.append(l + "\n");
        App.logSink = l -> {
            logArea.append(l + "\n");
            if (logArea.getLineCount() > 500) { try { logArea.replaceRange("", 0, logArea.getLineEndOffset(logArea.getLineCount() - 400)); } catch (Exception e) { logArea.setText(""); } }
            logArea.setCaretPosition(logArea.getDocument().getLength());
        };

        /* ---- layout: bar on top, the rig as large as the window allows, tabs and log share the rest ---- */
        final JPanel root = new JPanel(null);
        root.setBackground(new Color(0x060607));
        final JComponent grip = new JComponent() {                          // drag it to give the lower panels more or less room
            @Override protected void paintComponent(Graphics g) {
                g.setColor(new Color(0x1a1a1d)); g.fillRect(0, 2, getWidth(), 3);
                g.setColor(new Color(0x4a4a50)); g.fillRect(getWidth() / 2 - 22, 2, 44, 3);
            }
        };
        grip.setCursor(java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.N_RESIZE_CURSOR));
        grip.setToolTipText("Потяните вверх или вниз: больше места пульту или нижним вкладкам (двойной щелчок — как было)");
        MouseAdapter gm = new MouseAdapter() {
            int y0, h0;
            @Override public void mousePressed(MouseEvent e) { y0 = e.getYOnScreen(); h0 = tabs.getHeight(); if (e.getClickCount() == 2) { bottomH = 0; Store.set("bottomH", 0); root.revalidate(); root.repaint(); } }
            @Override public void mouseDragged(MouseEvent e) { bottomH = Math.max(90, h0 - (e.getYOnScreen() - y0)); Store.set("bottomH", bottomH); root.revalidate(); root.repaint(); }
        };
        grip.addMouseListener(gm); grip.addMouseMotionListener(gm);
        bottomH = Json.integer(Store.get("bottomH"), 0);
        root.add(top); root.add(rigBox); root.add(grip); root.add(tabs); root.add(logScroll);
        root.setLayout(new LayoutManager() {
            @Override public void addLayoutComponent(String n, Component c) { }
            @Override public void removeLayoutComponent(Component c) { }
            @Override public Dimension preferredLayoutSize(Container p) { return new Dimension(1500, 900); }
            @Override public Dimension minimumLayoutSize(Container p) { return new Dimension(900, 560); }
            @Override public void layoutContainer(Container p) {
                int W = p.getWidth(), H = p.getHeight(), th = top.getPreferredSize().height, barH = 84, pad = 8;
                top.setBounds(0, 0, W, th);
                int minBottom = bottomH > 0 ? Math.min(bottomH, H - th - 300) : Math.max(200, Math.min(300, H / 4));
                int rigH = Math.max(120, Math.min(Rig.heightFor(W - 2 * pad), H - th - pad - barH - 12 - minBottom));
                rigBox.setBounds(0, th + pad, W, rigH + barH + 4);
                grip.setBounds(pad, th + pad + rigH + barH + 4, W - 2 * pad, 7);
                rig.setBounds(pad, 0, W - 2 * pad, rigH);
                for (int i = 0; i < 3; i++) {
                    Component c = i == 1 ? mixBar : bars[i / 2];
                    if (c != null) c.setBounds(pad + rig.faceX(i), rigH + 4, rig.faceW(), barH);
                }
                int by = th + pad + rigH + barH + 12, bh = Math.max(60, H - by - pad), tw = (int) ((W - 3 * pad) * 2.2 / 3.2);
                tabs.setBounds(pad, by, tw, bh);
                logScroll.setBounds(2 * pad + tw, by, W - 3 * pad - tw, bh);
            }
        });
        frame.setContentPane(root);
        root.setTransferHandler(new TransferHandler() {
            @Override public boolean canImport(TransferSupport s) { return s.isDataFlavorSupported(DataFlavor.javaFileListFlavor); }
            @SuppressWarnings("unchecked")
            @Override public boolean importData(TransferSupport s) {
                try { List<File> f = (List<File>) s.getTransferable().getTransferData(DataFlavor.javaFileListFlavor); if (ready) App.addFiles(new ArrayList<>(f)); return true; }
                catch (Exception e) { App.log("Перетаскивание: " + e.getMessage()); return false; }
            }
        });

        /* ---- window ---- */
        Rectangle scr = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        List<Object> wb = Json.arr(Store.get("win"));
        if (wb.size() == 4) {
            Rectangle r = new Rectangle(Json.integer(wb.get(0), 0), Json.integer(wb.get(1), 0), Json.integer(wb.get(2), 1400), Json.integer(wb.get(3), 880));
            if (r.width >= 800 && r.height >= 500 && scr.intersects(r)) frame.setBounds(r); else wb = new ArrayList<>();
        }
        if (wb.size() != 4) { frame.setSize(Math.min(scr.width, 1720), Math.min(scr.height, 1010)); frame.setLocationRelativeTo(null); }
        frame.setMinimumSize(new Dimension(900, 560));
        if (Json.bool(Store.get("max")) || (wb.size() != 4 && scr.width <= 1920)) frame.setExtendedState(JFrame.MAXIMIZED_BOTH);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { quit(); }
            @Override public void windowDeactivated(WindowEvent e) { Midi.keysRelease(); }
        });
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(e -> ready && Midi.onKey(e));

        /* ---- engine ---- */
        Dev.listen();
        Dev.onState = Main::pills;
        Midi.onChange = Main::pills;
        App.libView = Main::libRefresh;
        EN.on("open", m -> onOpen());
        EN.on("fail", m -> { setPill(pEngine, "Движок: нет связи", 2); App.log("(!) " + m.get("why")); App.log(App.MAC ? "Запускайте программу значком «DJM800 DJ App» — он включает звуковой движок и открывает это окно." : "Запускайте программу файлом DJM800.exe — он включает звуковой движок и открывает это окно."); });
        EN.on("close", m -> { setPill(pEngine, "Движок: связь потеряна", 2); App.log("(!) Связь со звуковым движком потеряна" + (m.get("why") != null ? ": " + m.get("why") : "") + ". Закройте окно и запустите DJM800.exe заново."); });
        EN.on("bye", m -> App.log("(!) Движок: " + m.get("why")));
        App.log("DJM-800 DJ App " + App.VERSION + " • настройки: " + Store.file);
        Splash.then(() -> { frame.setVisible(true); rig.requestFocusInWindow(); });      // 12.5.1: the window comes when the start animation is over
        EN.connect();
        new Timer(16, e -> frameTick()).start();
        if (testPort > 0) TestPort.start(testPort);
    }

    static void onOpen() {
        if (ready) { App.log("(!) Движок перезапущен — перезапустите программу, чтобы восстановить деки"); return; }
        App.build();
        Dev.build();
        rig.build();
        Remote.start();
        for (int i = 0; i < 2; i++) { bars[i] = new DeckBar(App.DECKS[i]); rig.getParent().add(bars[i]); }
        /* controls that live outside the painted rig */
        App.regBtn("rec", bRec, Dev::toggleRec);
        App.regSel("libBrowse", null, () -> App.libList().size(), true, null, () -> App.libSel, v -> App.libSetSel((int) Math.round(v)));
        App.regBtn("libUp", null, () -> App.libSetSel(App.libSel - 1));
        App.regBtn("libDown", null, () -> App.libSetSel(App.libSel + 1));
        App.regBtn("loadA", null, () -> App.libLoad(App.A));
        App.regBtn("loadB", null, () -> App.libLoad(App.B));
        for (Runnable r : App.inits) r.run();
        App.jogLoad();
        App.setLimiter(App.limOn); App.setLimCeil(App.limDb);
        Dev.route();
        Midi.load();
        tabs.setComponentAt(2, Midi.panel());
        Lib.load(Store.file.resolveSibling("library.json"));          // 12.4: the collection and the playlists of the last session
        libRefresh();
        ready = true;
        setPill(pEngine, "Движок: OK", 1);
        frame.getContentPane().revalidate();
        frame.getContentPane().doLayout();
        frame.repaint();
        EN.later(50, Midi::refreshDevices);
        App.log("Готово. DEMO — два демо-трека; «+ Треки» — свои файлы; Devices — звуковая карта (" + (App.MAC ? "Core Audio" : "ASIO / WASAPI") + ").");
    }

    static void setLearn(boolean on) {
        Midi.learnMode = on;
        if (!on) Midi.learnCancel();
        UI.style(bLearn, "", on);
        bLearn.setText(on ? "LEARN: щёлкните контрол" : "MIDI / KEY LEARN");
        if (on) { tabs.setSelectedIndex(2); App.log("Learn: щёлкните по ручке, фейдеру или кнопке на экране, затем подвигайте контрол на MIDI-контроллере или нажмите клавишу. Esc — отмена."); }
        rig.all = true;
    }

    static void pills() {
        if (pAudio == null) return;
        if (Dev.running()) {
            int blk = Dev.I(Dev.state, "block");
            setPill(pAudio, "Звук: " + Dev.apiLabel(Dev.S(Dev.state, "api")) + " • " + Math.round(Json.num(Dev.state.get("sr"), 0)) + " Гц" + (blk > 0 ? " • " + blk : ""), Dev.warn.isEmpty() ? 1 : 0);
        } else setPill(pAudio, Dev.starting ? "Звук: запуск…" : !Dev.err.isEmpty() ? "Звук: ошибка" : "Звук: остановлен", Dev.err.isEmpty() ? 0 : 2);
        setPill(pMidi, "MIDI: " + Midi.inLabel() + " • привязок " + Midi.maps.size(), Midi.ins.isEmpty() ? 0 : 1);
    }

    static long lastTick, lagMax;
    static void frameTick() {
        if (!ready) return;
        long now = System.nanoTime();
        if (lastTick != 0 && now - lastTick > lagMax) lagMax = now - lastTick;
        lastTick = now;
        App.frame();
        tick++;
        if ((tick & 1) == 0) rig.tick();
        if (tick % 3 == 0) for (DeckBar b : bars) b.upd();
        if (tick % 6 == 0) {
            String rt = Dev.recBtnText();
            if (!rt.equals(bRec.getText())) bRec.setText(rt);
            boolean lit = Dev.recOn && Rig.blink(1000);
            bRec.setBackground(lit ? new Color(0xff2a2a) : new Color(0x3a0b0b));
            bRec.setForeground(lit ? Color.WHITE : new Color(0xff8a8a));
            if ("rec".equals(Midi.learnTarget)) bRec.setBackground(UI.AMBER);
        }
        if (tick % 20 == 0) {
            double load = EN.stats == null ? 0 : Json.num(EN.stats.get("load"), 0);
            int xr = EN.stats == null ? 0 : Json.integer(EN.stats.get("xr"), 0);
            setPill(pLoad, Dev.running() ? "DSP " + Math.round(load * 100) + " %" + (xr > 0 ? " • срывов " + xr : "") : "DSP —", xr > 0 ? 2 : 0);
            String cm = App.colorMode == null ? "OFF" : App.colorMode.toUpperCase();
            mixInfo.setText("<html><b style='color:#ddd'>DJM-800</b> &nbsp; LIMITER: <b style='color:" + (App.limOn ? (App.limGr > 0.3 ? "#ffb347'>ON −" + App.f1(App.limGr) + " dB" : "#7ee08a'>ON " + App.f1(App.limDb) + " dBFS") : "#ff6b6b'>OFF")
                + "</b> &nbsp; COLOR: " + cm + " &nbsp; BEAT FX: " + (App.fxOn ? "<b style='color:#ffb347'>" + App.FX_LIST[App.fxType][0] + " → " + App.FX_CH[App.fxCh] + "</b>" : "off")
                + "<br>Ручки: тяните вверх / вниз, Shift — точно, двойной щелчок — сброс, колесо мыши — шаг. " + UI.html(Dev.statusText.length() > 150 ? Dev.statusText.substring(0, 150) + "…" : Dev.statusText) + "</html>");
        }
    }

    static void quit() {
        try {
            boolean max = (frame.getExtendedState() & JFrame.MAXIMIZED_BOTH) != 0;
            Store.set("max", max);
            if (!max) { Rectangle r = frame.getBounds(); Store.set("win", Json.a(r.x, r.y, r.width, r.height)); }
            if (Dev.recOn) EN.send("t", "rec", "on", false);
            EN.flush();
            Store.flush();
            Lib.close();                                             // 15.3: waits until the writer thread has the collection on the disk
        } catch (Throwable e) { e.printStackTrace(); }
        frame.setVisible(false);
        Timer t = new Timer(Dev.recOn ? 400 : 60, e -> System.exit(0));
        t.setRepeats(false); t.start();
    }

    static void chooseFiles() {
        if (!ready) return;
        JFileChooser fc = new JFileChooser(Json.str(Store.get("lastDir"), System.getProperty("user.home")));
        fc.setMultiSelectionEnabled(true);
        fc.setFileSelectionMode(JFileChooser.FILES_AND_DIRECTORIES);     // 12.4: a folder = every sound file in it
        fc.setDialogTitle("Добавить треки");
        fc.setFileFilter(new FileNameExtensionFilter("Аудио (MP3, WAV, FLAC, OGG, M4A, AAC, AIFF)", "mp3", "wav", "flac", "ogg", "oga", "m4a", "mp4", "aac", "aif", "aiff"));
        if (fc.showOpenDialog(frame) != JFileChooser.APPROVE_OPTION) return;
        File[] f = fc.getSelectedFiles();
        if (f.length == 0) return;
        Store.set("lastDir", f[0].getParent());
        App.addFiles(new ArrayList<>(List.of(f)));
    }

    /* ================= Library ================= */
    /* 12.4: on the left the lists (all tracks + playlists), on the right the tracks of the chosen list.
       The buttons are kept by name so that the tests press the same buttons as the user. */
    static final java.util.Map<String, JButton> libBtn = new java.util.LinkedHashMap<>();
    static javax.swing.JList<String> plList;
    private static javax.swing.DefaultListModel<String> plModel;
    private static JLabel libInfo;
    private static JButton lb(String key, String text, String kind) { JButton b = UI.btn(text, kind); libBtn.put(key, b); return b; }
    static JComponent libPanel() {
        JPanel p = new JPanel(new BorderLayout(6, 4));
        p.setBackground(UI.BG);
        p.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        JTextField q = new JTextField(14);
        JButton add = lb("add", "+ Добавить файлы…", "blue"), demo = lb("demo", "Demo", ""), toA = lb("toA", "→ Deck A", "blue"), toB = lb("toB", "→ Deck B", ""),
            toPl = lb("toPl", "В плейлист…", ""), up = lb("up", "▲", ""), down = lb("down", "▼", ""), del = lb("del", "× Убрать", "");
        toB.setBackground(new Color(0x6a2c08));
        libInfo = UI.note("");
        JButton an = lb("an", "Анализ", "");
        an.setToolTipText("Досчитать тональность, громкость и теги у треков, добавленных в прошлой версии. Ещё раз — остановить.");
        an.addActionListener(e -> { if (ready) Lib.fill(); });
        q.setToolTipText("Ищет в названии, исполнителе, альбоме, жанре, годе и имени файла; несколько слов — должны найтись все. Код тональности («8A», «Am») — точное совпадение.");
        JButton colsBtn = lb("cols", "Колонки…", "");
        colsBtn.setToolTipText("Какие колонки показывать. То же — правой кнопкой мыши по заголовку таблицы. Щелчок по заголовку — сортировка.");
        /* 15.3: filters. They narrow the list together with the search. */
        fGenre = UI.combo(150); fKey = UI.combo(90); fStatus = UI.combo(124);
        fBpmLo = new JTextField(4); fBpmHi = new JTextField(4);
        JButton verify = lb("verify", "Проверить файлы", "");
        verify.setToolTipText("Посмотреть для всех треков, на месте ли файл и тот ли он, что был проанализирован. Результат — в колонке «Анализ».");
        verify.addActionListener(e -> { if (ready) Lib.verify(); });
        JButton fReset = lb("fReset", "Сброс", "");
        fReset.setToolTipText("Убрать поиск и все фильтры");
        libCount = UI.note("");
        JPanel north = new JPanel();
        north.setOpaque(false);
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.add(UI.row(UI.note("Поиск"), q, add, demo, toA, toB, toPl, up, down, del, an, colsBtn));
        north.add(UI.row(UI.note("Жанр"), fGenre, UI.note("Тональность"), fKey, UI.note("BPM от"), fBpmLo, UI.note("до"), fBpmHi, UI.note("Анализ"), fStatus, fReset, verify, libCount, libInfo));
        p.add(north, BorderLayout.NORTH);

        /* ---- the lists ---- */
        plModel = new javax.swing.DefaultListModel<>();
        plList = new javax.swing.JList<>(plModel);
        plList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        plList.setFocusable(false); plList.setBackground(UI.BG2); plList.setForeground(UI.TXT); plList.setFixedCellHeight(22);
        plList.setSelectionBackground(new Color(0x123a7a)); plList.setSelectionForeground(Color.WHITE);
        plList.addListSelectionListener(e -> {
            if (libFilling || e.getValueIsAdjusting()) return;
            int i = plList.getSelectedIndex();
            Lib.show(i <= 0 || i > Lib.playlists.size() ? null : Lib.playlists.get(i - 1));
        });
        JButton plNew = lb("plNew", "+ Плейлист", "green"), plName = lb("plName", "Имя…", ""), plDel = lb("plDel", "×", "");
        plNew.setToolTipText("Новый пустой плейлист. Треки в него: выделить в списке → «В плейлист ▾» (или правая кнопка мыши)"); plName.setToolTipText("Переименовать плейлист"); plDel.setToolTipText("Удалить плейлист (треки останутся в библиотеке)");
        JPanel left = new JPanel(new BorderLayout(0, 4));
        left.setOpaque(false);
        JScrollPane lsp = new JScrollPane(plList);
        lsp.setPreferredSize(new Dimension(210, 80));
        left.add(lsp, BorderLayout.CENTER);
        left.add(UI.row(plNew, plName, plDel), BorderLayout.SOUTH);
        p.add(left, BorderLayout.WEST);

        /* ---- the tracks ---- */
        /* 15.3: one column per field; the model has every column, the table shows the chosen ones. The rows are the
           list of App.libList() - searched, filtered and ordered there, once per change. */
        libModel = new AbstractTableModel() {
            @Override public int getRowCount() { return App.libList().size(); }
            @Override public int getColumnCount() { return COLS.length; }
            @Override public String getColumnName(int c) { return COLS[c].title(); }
            @Override public Object getValueAt(int r, int c) {
                List<Track> l = App.libList();
                return r >= l.size() ? "" : cell(l.get(r), COLS[c].id());
            }
        };
        libTable = new JTable() {
            // as wide as the window when the columns fit, else a horizontal scroll bar instead of squeezed columns
            @Override public boolean getScrollableTracksViewportWidth() { return getParent() != null && getPreferredSize().width < getParent().getWidth(); }
            // the tip of a row is made when the mouse asks for it, not for every cell that is painted
            @Override public String getToolTipText(MouseEvent e) { int r = rowAtPoint(e.getPoint()); List<Track> l = App.libList(); return r >= 0 && r < l.size() ? l.get(r).tip() : null; }
        };
        libTable.setAutoCreateColumnsFromModel(false);
        libTable.setModel(libModel);
        libTable.setAutoResizeMode(JTable.AUTO_RESIZE_SUBSEQUENT_COLUMNS);
        libTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        libTable.setRowHeight(22); libTable.setFocusable(false); libTable.setShowVerticalLines(false); libTable.setFillsViewportHeight(true);
        libTable.getTableHeader().setReorderingAllowed(true);
        colsLoad();
        final javax.swing.table.TableCellRenderer headBase = libTable.getTableHeader().getDefaultRenderer();
        libTable.getTableHeader().setDefaultRenderer((tb, v, sel, foc, r, c) -> {
            String id = c >= 0 && c < tb.getColumnCount() ? String.valueOf(tb.getColumnModel().getColumn(c).getIdentifier()) : "";
            return headBase.getTableCellRendererComponent(tb, id.equals(App.libSort) ? v + (App.libDesc ? "  ▼" : "  ▲") : v, sel, foc, r, c);
        });
        libTable.getTableHeader().setToolTipText("Щелчок — сортировка (ещё раз — в обратном порядке, третий раз — исходный порядок). Правая кнопка — выбор колонок. Колонки можно перетаскивать.");
        libTable.getTableHeader().addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (!javax.swing.SwingUtilities.isLeftMouseButton(e) || libTable.getTableHeader().getCursor().getType() == java.awt.Cursor.E_RESIZE_CURSOR) return;
                int c = libTable.getTableHeader().columnAtPoint(e.getPoint());
                if (c >= 0) libSortBy(String.valueOf(libTable.getColumnModel().getColumn(c).getIdentifier()));
            }
            @Override public void mousePressed(MouseEvent e) { if (e.isPopupTrigger()) colsMenu().show(e.getComponent(), e.getX(), e.getY()); }
            @Override public void mouseReleased(MouseEvent e) { if (e.isPopupTrigger()) colsMenu().show(e.getComponent(), e.getX(), e.getY()); }
        });
        libTable.getColumnModel().addColumnModelListener(new javax.swing.event.TableColumnModelListener() {
            @Override public void columnAdded(javax.swing.event.TableColumnModelEvent e) { }
            @Override public void columnRemoved(javax.swing.event.TableColumnModelEvent e) { }
            @Override public void columnMoved(javax.swing.event.TableColumnModelEvent e) { if (e.getFromIndex() != e.getToIndex()) colsSave(); }
            @Override public void columnMarginChanged(javax.swing.event.ChangeEvent e) { colsSave(); }
            @Override public void columnSelectionChanged(javax.swing.event.ListSelectionEvent e) { }
        });
        libTable.setDefaultRenderer(Object.class, new javax.swing.table.DefaultTableCellRenderer() {
            @Override public Component getTableCellRendererComponent(JTable tb, Object v, boolean sel, boolean foc, int r, int c) {
                Component x = super.getTableCellRendererComponent(tb, v, sel, false, r, c);
                List<Track> l = App.libList();
                Track t = r < l.size() ? l.get(r) : null;
                String id = String.valueOf(tb.getColumnModel().getColumn(c).getIdentifier());
                int rank = t == null ? 0 : t.statusRank();
                x.setForeground(rank == 3 ? new Color(0xb06a6a) : id.equals("status") && (rank == 1 || rank == 2) ? new Color(0xd0a040) : sel ? tb.getSelectionForeground() : tb.getForeground());
                setHorizontalAlignment(id.equals("n") || id.equals("dur") || id.equals("lufs") ? RIGHT : LEFT);
                return x;
            }
        });
        JScrollPane sp = new JScrollPane(libTable);
        sp.getVerticalScrollBar().setUnitIncrement(22);
        p.add(sp, BorderLayout.CENTER);
        libTable.getSelectionModel().addListSelectionListener(e -> { if (!libFilling && libTable.getSelectionModel().getLeadSelectionIndex() >= 0 && libTable.getSelectedRow() >= 0) App.libSel = shownSel = libTable.getSelectionModel().getLeadSelectionIndex(); });
        libTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() != 2 || !ready || javax.swing.SwingUtilities.isRightMouseButton(e)) return;
                Track t = selTrack();
                if (t != null) App.loadTrack(App.B.buffer == null && App.A.buffer != null ? App.B : App.A.buffer == null || App.A.playing && !App.B.playing ? (App.A.buffer == null ? App.A : App.B) : App.A, t);
                libRefresh();
            }
            @Override public void mousePressed(MouseEvent e) { menu(e); }
            @Override public void mouseReleased(MouseEvent e) { menu(e); }
            private void menu(MouseEvent e) {
                if (!e.isPopupTrigger() || !ready) return;
                int r = libTable.rowAtPoint(e.getPoint());
                if (r >= 0 && !libTable.isRowSelected(r)) libTable.setRowSelectionInterval(r, r);
                if (selTracks().isEmpty()) return;
                javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
                javax.swing.JMenuItem a = new javax.swing.JMenuItem("→ Deck A"), b = new javax.swing.JMenuItem("→ Deck B");
                a.addActionListener(x -> toA.doClick()); b.addActionListener(x -> toB.doClick());
                m.add(a); m.add(b); m.addSeparator();
                plMenu(m);
                m.addSeparator();
                javax.swing.JMenuItem d = new javax.swing.JMenuItem(Lib.view == null ? "Убрать из библиотеки" : "Убрать из плейлиста");
                d.addActionListener(x -> del.doClick());
                m.add(d);
                m.show(libTable, e.getX(), e.getY());
            }
        });
        q.getDocument().addDocumentListener(new DocumentListener() {
            void go() { if (libFilling) return; App.libQuery = q.getText().trim(); App.libSel = 0; libRefresh(); }
            @Override public void insertUpdate(DocumentEvent e) { go(); }
            @Override public void removeUpdate(DocumentEvent e) { go(); }
            @Override public void changedUpdate(DocumentEvent e) { go(); }
        });
        libQ = q;
        java.awt.event.ActionListener filt = e -> { if (!libFilling) filtersRead(); };
        fGenre.addActionListener(filt); fKey.addActionListener(filt); fStatus.addActionListener(filt);
        fBpmLo.addActionListener(filt); fBpmHi.addActionListener(filt);
        java.awt.event.FocusAdapter fl = new java.awt.event.FocusAdapter() { @Override public void focusLost(java.awt.event.FocusEvent e) { if (!libFilling) filtersRead(); } };
        fBpmLo.addFocusListener(fl); fBpmHi.addFocusListener(fl);
        fReset.addActionListener(e -> libFilter("", "", "", "", 0, 0));
        colsBtn.addActionListener(e -> colsMenu().show(colsBtn, 0, colsBtn.getHeight()));
        add.addActionListener(e -> chooseFiles());
        demo.addActionListener(e -> { if (ready) App.loadDemos(); });
        toA.addActionListener(e -> { if (ready && !Midi.pickLearn("loadA")) { App.libLoad(App.A); libRefresh(); } });
        toB.addActionListener(e -> { if (ready && !Midi.pickLearn("loadB")) { App.libLoad(App.B); libRefresh(); } });
        del.addActionListener(e -> {
            if (!ready) return;
            List<Track> ts = selTracks();
            if (ts.isEmpty()) return;
            if (Lib.view != null) Lib.remove(Lib.view, ts);                        // out of the playlist only
            // 15.3: out of the library (and of every playlist) - asked first, the analysis of the tracks goes with them
            else if (UI.confirm(p, "Убрать из библиотеки треков: " + ts.size() + "?\nФайлы на диске останутся. Анализ этих треков и их места в плейлистах будут удалены.")) App.removeTracks(ts);
        });
        toPl.addActionListener(e -> {
            if (!ready) return;
            if (selTracks().isEmpty()) { App.log("Выделите треки в списке (Ctrl / Shift — несколько), затем «В плейлист»"); return; }
            javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
            plMenu(m);
            m.show(toPl, 0, toPl.getHeight());
        });
        up.addActionListener(e -> { Track t = selTrack(); if (ready && t != null && Lib.view != null && !App.libNarrowed() && !App.libOrdered()) Lib.move(Lib.view, t, -1); });
        down.addActionListener(e -> { Track t = selTrack(); if (ready && t != null && Lib.view != null && !App.libNarrowed() && !App.libOrdered()) Lib.move(Lib.view, t, 1); });
        plNew.addActionListener(e -> { if (ready) newPlaylist(List.of()); });
        plName.addActionListener(e -> {
            if (!ready || Lib.view == null) { App.log("Выберите плейлист слева"); return; }
            String n = askName != null ? askName : UI.ask(p, "Название плейлиста", Lib.view.name);
            askName = null;
            if (n != null && !n.trim().isEmpty()) Lib.rename(Lib.view, n);
        });
        plDel.addActionListener(e -> {
            if (!ready || Lib.view == null) { App.log("Выберите плейлист слева"); return; }
            if (UI.confirm(p, "Удалить плейлист «" + Lib.view.name + "»? Треки останутся в библиотеке.")) Lib.delete(Lib.view);
        });
        return p;
    }
    /** the name typed by the user (tests: the name given through the test port, else a default) */
    static String askName;
    private static void newPlaylist(List<Track> with) {
        String n = askName != null ? askName : UI.ask(frame, "Название нового плейлиста", "Плейлист " + (Lib.playlists.size() + 1));
        askName = null;
        if (n == null) return;
        Lib.Playlist pl = Lib.create(n);
        int k = Lib.add(pl, with);
        if (k > 0) App.log("В плейлист «" + pl.name + "» добавлено треков: " + k);
    }
    /** "add the selected tracks to ..." entries */
    private static void plMenu(javax.swing.JPopupMenu m) {
        List<Track> ts = selTracks();
        for (Lib.Playlist pl : Lib.playlists) {
            if (pl == Lib.view) continue;
            javax.swing.JMenuItem it = new javax.swing.JMenuItem("В плейлист «" + pl.name + "»");
            it.addActionListener(x -> { int k = Lib.add(pl, ts); App.log("В плейлист «" + pl.name + "» добавлено треков: " + k + (k < ts.size() ? " (остальные уже в нём)" : "")); });
            m.add(it);
        }
        javax.swing.JMenuItem nw = new javax.swing.JMenuItem("В новый плейлист…");
        nw.addActionListener(x -> newPlaylist(ts));
        m.add(nw);
    }
    /** test port: the entries of the "to playlist" menu for the selected tracks; `pick` = press the entry with this text */
    static List<String> plMenuTest(String pick) {
        javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
        plMenu(m);
        List<String> out = new ArrayList<>();
        for (Component c : m.getComponents()) if (c instanceof javax.swing.JMenuItem it) { out.add(it.getText()); if (it.getText().equals(pick)) it.doClick(0); }
        return out;
    }
    static List<Track> selTracks() {
        List<Track> l = App.libList(), out = new ArrayList<>();
        if (libTable == null) return out;
        for (int r : libTable.getSelectedRows()) if (r >= 0 && r < l.size()) out.add(l.get(r));
        return out;
    }
    private static Track selTrack() {
        List<Track> l = App.libList();
        int r = libTable.getSelectionModel().getLeadSelectionIndex();
        if (r < 0 || !libTable.isRowSelected(r)) r = libTable.getSelectedRow();
        return r >= 0 && r < l.size() ? l.get(r) : null;
    }
    /* ---------------- 15.3: columns, order, filters ---------------- */
    record Col(String id, String title, int width) {}
    static final Col[] COLS = {
        new Col("n", "#", 42), new Col("title", "Название", 220), new Col("artist", "Исполнитель", 150), new Col("album", "Альбом", 130), new Col("dur", "Длина", 54),
        new Col("bpm", "BPM", 66), new Col("key", "Тональность", 106), new Col("genre", "Жанр", 104), new Col("lufs", "LUFS", 52), new Col("fmt", "Формат", 104),
        new Col("path", "Расположение", 280), new Col("status", "Анализ", 104), new Col("deck", "Дека", 46)};
    /** shown when the user has not chosen: every field but the place of the file (it is in the list "Колонки…" and in the tip of the row) */
    static final String[] COLS_USUAL = {"n", "title", "artist", "album", "dur", "bpm", "key", "genre", "lufs", "fmt", "status", "deck"};
    private static javax.swing.JComboBox<UI.Opt> fGenre, fKey, fStatus;
    private static JTextField fBpmLo, fBpmHi, libQ;
    private static JLabel libCount;
    private static List<Track> shown = List.of();           // the list that the table showed after the last refresh
    private static String shownKey = "";
    private static int shownSel = -1;
    private static long genresRev = -1;
    private static String genresSig = "", keysSig = "";
    /** what a cell of the table shows */
    static String cell(Track t, String id) {
        return switch (id) {
            case "n" -> String.valueOf(App.libPos(t) + 1);
            case "title" -> t.title();
            case "artist" -> t.artist();
            case "album" -> t.album();
            case "dur" -> t.buffer == null ? "" : App.fmt(t.buffer.duration);
            case "bpm" -> t.bpmText();
            case "key" -> t.keyText();
            case "genre" -> t.genre();
            case "lufs" -> t.loudText();
            case "fmt" -> t.fmt();
            case "path" -> t.file == null ? "" : t.file.getPath();
            case "status" -> t.status();
            case "deck" -> (App.A != null && App.A.track == t ? "A " : "") + (App.B != null && App.B.track == t ? "B" : "")
                + (App.A != null && App.A.pending == t ? "…A " : "") + (App.B != null && App.B.pending == t ? "…B" : "");
            default -> "";
        };
    }
    private static int colIndex(String id) { for (int i = 0; i < COLS.length; i++) if (COLS[i].id().equals(id)) return i; return -1; }
    /** the columns of the last session (settings: "libCols" = [[id, width] ...] in the order shown); all columns when there are none */
    private static void colsLoad() {
        List<Object> saved = Json.arr(Store.get("libCols"));
        List<String> ids = new ArrayList<>(); List<Integer> ws = new ArrayList<>();
        for (Object o : saved) { List<Object> x = Json.arr(o); if (x.size() >= 1) { String id = String.valueOf(x.get(0)); if (colIndex(id) >= 0 && !ids.contains(id)) { ids.add(id); ws.add(x.size() > 1 ? Json.integer(x.get(1), 0) : 0); } } }
        if (ids.isEmpty()) for (String id : COLS_USUAL) { ids.add(id); ws.add(0); }
        colsSet(ids, ws);
        String so = Json.str(Store.get("libSort"), "");
        App.libSort = colIndex(so) > 0 ? so : ""; App.libDesc = Json.bool(Store.get("libDesc"));
    }
    private static boolean colsBusy;
    /** shows these columns in this order; width 0 = the usual width of the column */
    static void colsSet(List<String> ids, List<Integer> widths) {
        colsBusy = true;
        javax.swing.table.TableColumnModel cm = libTable.getColumnModel();
        while (cm.getColumnCount() > 0) cm.removeColumn(cm.getColumn(0));
        for (int k = 0; k < ids.size(); k++) {
            int i = colIndex(ids.get(k));
            if (i < 0) continue;
            int w = widths != null && k < widths.size() && widths.get(k) >= 20 ? widths.get(k) : COLS[i].width();
            javax.swing.table.TableColumn tc = new javax.swing.table.TableColumn(i, w);
            tc.setIdentifier(COLS[i].id()); tc.setHeaderValue(COLS[i].title()); tc.setMinWidth(24);
            cm.addColumn(tc);
        }
        colsBusy = false;
    }
    static List<String> colsShown() {
        List<String> l = new ArrayList<>();
        for (int i = 0; i < libTable.getColumnCount(); i++) l.add(String.valueOf(libTable.getColumnModel().getColumn(i).getIdentifier()));
        return l;
    }
    static void colsSave() {
        if (colsBusy || libTable == null) return;
        List<Object> l = new ArrayList<>();
        for (int i = 0; i < libTable.getColumnCount(); i++) { javax.swing.table.TableColumn tc = libTable.getColumnModel().getColumn(i); l.add(Json.a(String.valueOf(tc.getIdentifier()), (double) tc.getWidth())); }
        Store.set("libCols", l);
    }
    /** shows or hides one column (a hidden column comes back at its usual place among the shown ones) */
    static void colShow(String id, boolean on) {
        List<String> ids = colsShown(); List<Integer> ws = new ArrayList<>();
        for (int i = 0; i < libTable.getColumnCount(); i++) ws.add(libTable.getColumnModel().getColumn(i).getWidth());
        int at = ids.indexOf(id);
        if (on == (at >= 0) || colIndex(id) < 0) return;
        if (!on) { if (ids.size() <= 1) return; ids.remove(at); ws.remove(at); }
        else {
            int k = 0;                                       // after the last shown column that stands before it in the usual order
            for (int i = 0; i < ids.size(); i++) if (colIndex(ids.get(i)) < colIndex(id)) k = i + 1;
            ids.add(k, id); ws.add(k, 0);
        }
        colsSet(ids, ws);
        colsSave();
        if (!on && id.equals(App.libSort)) libSortSet("", false);
        libTable.getTableHeader().repaint();
    }
    private static javax.swing.JPopupMenu colsMenu() {
        javax.swing.JPopupMenu m = new javax.swing.JPopupMenu();
        List<String> ids = colsShown();
        for (Col c : COLS) {
            javax.swing.JCheckBoxMenuItem it = new javax.swing.JCheckBoxMenuItem(c.title(), ids.contains(c.id()));
            it.addActionListener(e -> colShow(c.id(), it.isSelected()));
            m.add(it);
        }
        m.addSeparator();
        javax.swing.JMenuItem all = new javax.swing.JMenuItem("Все колонки"), usual = new javax.swing.JMenuItem("Как в начале");
        all.addActionListener(e -> { List<String> l = new ArrayList<>(); for (Col c : COLS) l.add(c.id()); colsSet(l, null); colsSave(); libTable.getTableHeader().repaint(); });
        usual.addActionListener(e -> { colsSet(List.of(COLS_USUAL), null); colsSave(); libTable.getTableHeader().repaint(); });
        m.add(all); m.add(usual);
        return m;
    }
    /** a click on the head of a column: ascending, descending, then the order of the list itself again */
    static void libSortBy(String id) {
        if (id.equals("n")) libSortSet("", false);
        else if (!id.equals(App.libSort)) libSortSet(id, false);
        else if (!App.libDesc) libSortSet(id, true);
        else libSortSet("", false);
    }
    static void libSortSet(String id, boolean desc) {
        App.libSort = colIndex(id) > 0 ? id : ""; App.libDesc = !App.libSort.isEmpty() && desc;
        Store.set("libSort", App.libSort); Store.set("libDesc", App.libDesc);
        libRefresh();
        libTable.getTableHeader().repaint();
    }
    private static double bpmOf(JTextField f) { try { double v = Double.parseDouble(f.getText().trim().replace(',', '.')); return v > 0 && v < 1000 ? v : 0; } catch (NumberFormatException e) { return 0; } }
    private static void filtersRead() {
        App.fGenre = UI.val(fGenre); App.fKey = UI.val(fKey); App.fStatus = UI.val(fStatus);
        App.fBpmLo = bpmOf(fBpmLo); App.fBpmHi = bpmOf(fBpmHi);
        App.libSel = 0;
        libRefresh();
    }
    /** sets the search and the filters (the reset button, the test port); null = leave as it is */
    static void libFilter(String query, String genre, String key, String status, double lo, double hi) {
        libFilling = true;
        if (query != null) { App.libQuery = query.trim(); if (libQ != null) libQ.setText(query); }
        if (genre != null) App.fGenre = genre;
        if (key != null) App.fKey = key;
        if (status != null) App.fStatus = status;
        if (lo >= 0) { App.fBpmLo = lo; fBpmLo.setText(lo > 0 ? App.trim(lo) : ""); }
        if (hi >= 0) { App.fBpmHi = hi; fBpmHi.setText(hi > 0 ? App.trim(hi) : ""); }
        libFilling = false;
        App.libSel = 0;
        genresRev = -1;
        libRefresh();
    }
    /** the values that the filters offer: the genres and the keys that the collection has, with the number of tracks */
    private static void filtersFill() {
        if (genresRev == Lib.rev) return;
        genresRev = Lib.rev;
        java.util.TreeMap<String, int[]> g = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int[] keys = new int[26];
        for (Track t : App.library) {
            String v = t.genre();
            if (!v.isEmpty()) g.computeIfAbsent(v, k -> new int[1])[0]++;
            double k = t.buffer == null ? Double.NaN : App.camelotOrder(t.buffer.camelot);
            if (!Double.isNaN(k)) keys[(int) k]++;
        }
        StringBuilder sig = new StringBuilder();
        for (java.util.Map.Entry<String, int[]> e : g.entrySet()) sig.append(e.getKey()).append('\u0001').append(e.getValue()[0]).append('\u0002');
        if (!sig.toString().equals(genresSig) || fGenre.getItemCount() == 0) {
            genresSig = sig.toString();
            fGenre.removeAllItems();
            fGenre.addItem(new UI.Opt("", "Все жанры"));
            for (java.util.Map.Entry<String, int[]> e : g.entrySet()) fGenre.addItem(new UI.Opt(e.getKey(), e.getKey() + "  (" + e.getValue()[0] + ")"));
        }
        if (!App.fGenre.isEmpty() && !g.containsKey(App.fGenre)) fGenre.addItem(new UI.Opt(App.fGenre, App.fGenre + "  (0)"));
        UI.select(fGenre, App.fGenre);
        String ks = java.util.Arrays.toString(keys);
        if (!ks.equals(keysSig) || fKey.getItemCount() == 0) {
            keysSig = ks;
            fKey.removeAllItems();
            fKey.addItem(new UI.Opt("", "Любая"));
            for (int n = 1; n <= 12; n++) for (char m : new char[] {'A', 'B'}) { int c = keys[n * 2 + (m == 'B' ? 1 : 0)]; if (c > 0 || (n + "" + m).equalsIgnoreCase(App.fKey)) fKey.addItem(new UI.Opt(n + "" + m, n + "" + m + "  (" + c + ")")); }
        }
        UI.select(fKey, App.fKey.toUpperCase(java.util.Locale.ROOT));
        if (fStatus.getItemCount() == 0) {
            fStatus.addItem(new UI.Opt("", "Любой"));
            for (String st : App.Track.STATUS) fStatus.addItem(new UI.Opt(st, st));
        }
        UI.select(fStatus, App.fStatus);
    }
    /** test port */
    static javax.swing.JComboBox<UI.Opt> filterBox(String which) { return which.equals("genre") ? fGenre : which.equals("key") ? fKey : fStatus; }
    static String libCountText() { return libCount == null ? "" : libCount.getText(); }
    /** test port: selects rows of the track table */
    static void libSelect(List<Integer> rows) {
        libFilling = true;
        libTable.clearSelection();
        for (int r : rows) if (r >= 0 && r < libTable.getRowCount()) libTable.addRowSelectionInterval(r, r);
        libFilling = false;
        if (!rows.isEmpty()) App.libSel = shownSel = rows.get(rows.size() - 1);
    }
    static void libRefresh() {
        if (libModel == null) return;
        libFilling = true;
        try {
            filtersFill();
            List<Track> now = App.libList();
            int n = now.size(), cur = n == 0 ? -1 : (int) App.clamp(App.libSel, 0, n - 1);
            /* The cursor and the selection belong to tracks, not to row numbers: when the list is put into another
               order, or tracks come and go, the same tracks stay selected. They belong to row numbers when the
               cursor itself was moved (MIDI browse, ▲ ▼) or another list is shown (search, filter, playlist). */
            String key = App.libQuery + "\u0001" + App.fGenre + "\u0001" + App.fKey + "\u0001" + App.fStatus + "\u0001" + App.fBpmLo + "\u0001" + App.fBpmHi + "\u0001" + (Lib.view == null ? 0 : System.identityHashCode(Lib.view));
            boolean same = key.equals(shownKey), follow = same && App.libSel == shownSel && now != shown;
            int[] keep = libTable.getSelectedRows();
            Rectangle vis = libTable.getVisibleRect();
            boolean wasSeen = shownSel >= 0 && shownSel < libTable.getRowCount() && vis.intersects(libTable.getCellRect(shownSel, 0, true).x, libTable.getCellRect(shownSel, 0, true).y, Math.max(1, vis.width), libTable.getRowHeight());
            java.util.BitSet rows = new java.util.BitSet();
            boolean moved = !same || App.libSel != shownSel;
            if (follow) {
                java.util.Set<Track> sel = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (int r : keep) if (r < shown.size()) sel.add(shown.get(r));
                Track lead = shownSel >= 0 && shownSel < shown.size() ? shown.get(shownSel) : null;
                int at = -1;
                for (int i = 0; i < n; i++) { Track t = now.get(i); if (t == lead) at = i; if (!sel.isEmpty() && sel.contains(t)) rows.set(i); }
                if (at >= 0) cur = at;
            } else if (now == shown || same) {
                boolean had = false;
                for (int r : keep) if (r == cur) had = true;
                if (had) for (int r : keep) if (r < n) rows.set(r);            // several rows stay selected while the list itself is the same
            }
            libModel.fireTableDataChanged();
            if (n > 0) {
                ListSelectionModel sm = libTable.getSelectionModel();
                sm.setValueIsAdjusting(true);
                for (int a = rows.nextSetBit(0); a >= 0; ) { int b = rows.nextClearBit(a); sm.addSelectionInterval(a, b - 1); a = rows.nextSetBit(b); }
                sm.addSelectionInterval(cur, cur);
                sm.setValueIsAdjusting(false);
                if (moved || wasSeen) { Rectangle c = libTable.getCellRect(cur, 0, true); c.x = libTable.getVisibleRect().x; c.width = 1; libTable.scrollRectToVisible(c); }
                App.libSel = cur;
            }
            shown = now; shownKey = key; shownSel = cur;
            if (plModel != null) {
                // the names of the lists are written again only when they differ (the list does not flicker and keeps its place)
                List<String> names = new ArrayList<>();
                names.add("Все треки  (" + App.library.size() + ")");
                for (Lib.Playlist pl : Lib.playlists) names.add(pl.name + "  (" + pl.tracks.size() + ")");
                boolean eq = names.size() == plModel.size();
                for (int i = 0; eq && i < names.size(); i++) eq = names.get(i).equals(plModel.get(i));
                if (!eq) { plModel.clear(); for (String x : names) plModel.addElement(x); }
                int want = Lib.view == null ? 0 : Lib.playlists.indexOf(Lib.view) + 1;
                if (plList.getSelectedIndex() != want) plList.setSelectedIndex(want);
            }
            if (libInfo != null) {
                JButton d = libBtn.get("del"), u = libBtn.get("up"), dn = libBtn.get("down");
                d.setText(Lib.view == null ? "× Убрать" : "× Из плейлиста");
                libBtn.get("verify").setEnabled(!Lib.verifying);
                boolean mv = Lib.view != null && !App.libNarrowed() && !App.libOrdered();
                u.setEnabled(mv); dn.setEnabled(mv);
                String why = Lib.view == null ? "Порядок меняется внутри плейлиста" : mv ? "Передвинуть трек в плейлисте" : "Чтобы менять порядок плейлиста, уберите поиск, фильтры и сортировку (щелчок по «#»)";
                u.setToolTipText(why); dn.setToolTipText(why);
                int lack = Lib.lacking().size(); JButton an = libBtn.get("an");
                an.setVisible(lack > 0 || Lib.filling);
                an.setText(Lib.filling ? "Стоп (" + Lib.fillDone + " / " + Lib.fillTotal + ")" : "Анализ: " + lack);
                libInfo.setText("•  звук: " + (Lib.liveBytes() >> 20) + " / " + (Lib.budget >> 20) + " МБ");
                libInfo.setToolTipText("Декодированный звук треков, который держит движок. Двойной щелчок по треку — в свободную деку. Файлы и папки можно перетащить в окно.");
                int total = Lib.base().size();
                String err = Lib.saveError();
                libCount.setText((n == total ? "Треков: " + total : "Показано " + n + " из " + total) + (err != null ? "   (!) библиотека не сохранена: " + err : ""));
                libCount.setForeground(err != null ? new Color(0xff8a70) : UI.MUTED);
            }
        } finally { libFilling = false; }
    }

    /* ================= Setup ================= */
    static JComponent setupPanel() {
        JPanel p = new UI.VPanel();
        p.setBorder(BorderFactory.createEmptyBorder(6, 8, 8, 8));
        JButton reset = UI.btn("Вернуть ручки и фейдеры в исходное положение", ""), folder = UI.btn("Открыть папку настроек", "");
        p.add(UI.row(reset, folder));
        /* 12.4: how much decoded sound the engine may hold (the decks are always held) */
        javax.swing.JComboBox<UI.Opt> mem = UI.combo(150);
        for (int mb : Lib.BUDGETS) mem.addItem(new UI.Opt(String.valueOf(mb), mb + " МБ"));
        if (!UI.select(mem, String.valueOf(Lib.budget >> 20))) { UI.Opt o = new UI.Opt(String.valueOf(Lib.budget >> 20), (Lib.budget >> 20) + " МБ"); mem.addItem(o); mem.setSelectedItem(o); }
        mem.addActionListener(e -> { if (ready) { try { Lib.setBudget(Long.parseLong(UI.val(mem)) << 20); } catch (NumberFormatException x) { /* not a number: keep the value */ } } });
        p.add(UI.row(UI.label("Память под декодированные треки"), mem, UI.note("Треки на деках держатся в памяти всегда; остальные — последние использованные, пока хватает этого объёма (5 минут музыки ≈ 100 МБ). Прочие декодируются заново при загрузке в деку.")));
        JLabel t = UI.note("<html><b style='color:#ddd'>Быстрый старт</b><br>"
            + (App.MAC ? "1. Devices: выберите звуковую карту (режим Core Audio), «Старт». Выход 1 — колонки (MASTER), выход 2 — наушники (CUE): другая пара каналов той же карты или второе устройство. При первом включении входа macOS спросит разрешение на микрофон.<br>"
                : "1. Devices: выберите режим (ASIO — самая малая задержка) и звуковую карту, «Старт». Выход 1 — колонки (MASTER), выход 2 — наушники (CUE).<br>")
            + "2. DEMO или «+ Треки». Трек из Library — в деку A или B. PLAY / PAUSE и CUE — на плеере, темп — фейдером TEMPO, SYNC — под плеером.<br>"
            + "3. Микшер: TRIM, HI / MID / LOW, COLOR, фейдеры каналов, кроссфейдер. CUE на канале — прослушка в наушниках.<br>"
            + "4. MASTER LIMITER (правый нижний угол микшера, включён по умолчанию) не даёт мастеру превысить потолок; полоска GR показывает, насколько он прижимает сигнал. Потолок — Devices → «Лимитер на мастере».<br>"
            + "5. MIDI / KEY LEARN: щёлкните контрол на экране, затем подвигайте ручку контроллера или нажмите клавишу. Таблица — вкладка MIDI / Key Map.<br>"
            + "6. ● REC пишет мастер (после лимитера) в WAV; файлы — вкладка Recordings.<br><br>"
            + "<b style='color:#ddd'>Мышь</b>: ручки — тянуть вверх / вниз (Shift — точно), двойной щелчок — исходное положение, колесо — шаг. Джог: центр — скретч (VINYL), край — подтормаживание / ускорение.<br>"
            + "<b style='color:#ddd'>Клавиши по умолчанию</b>: Пробел — Play A, Enter — Play B, ← / → — кроссфейдер, R — запись.<br><br>"
            + "Настройки: " + UI.html(String.valueOf(Store.file)) + "</html>");
        p.add(UI.row(t));
        p.add(Box.createVerticalGlue());
        reset.addActionListener(e -> { if (ready && UI.confirm(p, "Вернуть все ручки, фейдеры и переключатели в исходное положение?")) { for (Runnable r : App.inits) r.run(); App.log("Ручки и фейдеры возвращены в исходное положение"); } });
        folder.addActionListener(e -> { try { java.awt.Desktop.getDesktop().open(Store.file.getParent().toFile()); } catch (Exception x) { App.log("Папка настроек: " + Store.file.getParent()); } });
        return UI.scroll(p);
    }

    /* ================= bar under each player ================= */
    static final class DeckBar extends JPanel {
        final Deck d; final JLabel title; final JButton sync, loop; final JSpinner bpm; final Rig.Wave wave;
        private Track shown; private boolean filling; private String lastTitle = ""; private int lastSt = -1; private long lastWave = Long.MIN_VALUE;
        DeckBar(Deck d) {
            super(new BorderLayout(0, 4));
            this.d = d;
            setBackground(new Color(0x0d0d0e));
            setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(new Color(0x232326)), BorderFactory.createEmptyBorder(4, 6, 5, 6)));
            JLabel tag = new JLabel(d.id, JLabel.CENTER);
            tag.setOpaque(true); tag.setBackground(d.id.equals("A") ? new Color(0x2f7df6) : new Color(0xff6a1f)); tag.setForeground(Color.WHITE);
            tag.setFont(UI.font(13f, Font.BOLD)); tag.setPreferredSize(new Dimension(22, 22));
            title = new JLabel("— нет трека: Library → " + d.id + " —");
            title.setForeground(Color.WHITE); title.setFont(UI.font(12f, Font.BOLD));
            title.setMinimumSize(new Dimension(40, 20));
            sync = UI.btn("SYNC", ""); loop = UI.btn("LOOP 4", "");
            sync.setMargin(new java.awt.Insets(2, 6, 2, 6)); loop.setMargin(new java.awt.Insets(2, 6, 2, 6));
            bpm = new JSpinner(new SpinnerNumberModel(120.0, 40.0, 300.0, 0.1));
            bpm.setPreferredSize(new Dimension(70, 24)); bpm.setMaximumSize(new Dimension(70, 24));
            JPanel row = new JPanel();
            row.setOpaque(false);
            row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
            row.add(tag); row.add(Box.createHorizontalStrut(6)); row.add(title); row.add(Box.createHorizontalGlue());
            row.add(Box.createHorizontalStrut(6)); row.add(sync); row.add(Box.createHorizontalStrut(4)); row.add(loop); row.add(Box.createHorizontalStrut(6));
            row.add(bpm);
            bpm.setToolTipText("BPM трека (исправьте, если определён неверно) — по нему работают SYNC, LOOP и Beat FX");
            add(row, BorderLayout.NORTH);
            wave = new Rig.Wave(d);
            add(wave, BorderLayout.CENTER);
            sync.addActionListener(e -> { if (!Midi.pickLearn("sync" + d.id)) App.safe(() -> App.sync(d), "sync"); });
            loop.addActionListener(e -> { if (!Midi.pickLearn("autoLoop" + d.id)) App.safe(() -> App.autoLoop(d, 4), "loop"); });
            App.regBtn("sync" + d.id, sync, () -> App.safe(() -> App.sync(d), "sync" + d.id));
            App.regBtn("autoLoop" + d.id, loop, () -> App.safe(() -> App.autoLoop(d, 4), "autoLoop" + d.id));
            bpm.addChangeListener(e -> { if (filling) return; double x = ((Number) bpm.getValue()).doubleValue(); if (x > 0 && d.buffer != null) { d.bpm = x; if (d.track != null) d.track.bpm = x; } });
        }
        void upd() {
            if (shown != d.track) {
                shown = d.track;
                filling = true;
                if (d.track != null && d.bpm > 0) bpm.setValue(App.clamp(Math.round(d.bpm * 10) / 10.0, 40, 300));
                filling = false;
                libRefresh();
            }
            String t = d.buffer == null ? "— нет трека: Library → " + d.id + " —"
                : d.name + "   " + App.fmt(d.pos) + " / " + App.fmt(d.buffer.duration);
            int avail = getWidth() - 22 - sync.getWidth() - loop.getWidth() - bpm.getWidth() - 48;
            if (d.buffer != null && getWidth() > 0 && title.getFontMetrics(title.getFont()).stringWidth(t) > avail) t = d.name;      // narrow bar: the name only (the time is on the player's display)
            if (!t.equals(lastTitle)) { lastTitle = t; title.setText(t); title.setToolTipText(d.buffer == null ? null : d.name); }
            int st = (d.loopOn ? 1 : 0) | (("sync" + d.id).equals(Midi.learnTarget) ? 2 : 0) | (("autoLoop" + d.id).equals(Midi.learnTarget) ? 4 : 0);
            if (st != lastSt) { lastSt = st; UI.style(loop, "", (st & 5) != 0); UI.style(sync, "", (st & 2) != 0); }
            long ws = d.buffer == null ? -1 : Math.round(d.pos * 1120 / d.buffer.duration) * 31 + Math.round(d.cue * 100) + (d.loopOn ? 7 : 0) + Double.hashCode(d.loopIn + d.loopOut) + java.util.Arrays.hashCode(d.hot) + d.mem.size() * 131L + System.identityHashCode(d.buffer);
            if (ws != lastWave) { lastWave = ws; wave.repaint(); }
        }
    }
}
