package djm;

import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import javax.swing.BoxLayout;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.Scrollable;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.plaf.ColorUIResource;
import javax.swing.plaf.FontUIResource;
import javax.swing.plaf.metal.DefaultMetalTheme;
import javax.swing.plaf.metal.MetalLookAndFeel;

/** Look of the standard Swing parts (dark theme) and small helpers for building the panels. */
final class UI {
    private UI() {}
    static final Color BG = new Color(0x0e0e10), BG2 = new Color(0x131315), LINE = new Color(0x2a2a2d), TXT = new Color(0xeeeeee), MUTED = new Color(0x8b8f97),
        AMBER = new Color(0xff9a1f), BLUE = new Color(0x2f7df6), RED = new Color(0xff4a4a), GREEN = new Color(0x2fb344);
    static String sans = "Dialog", mono = "Monospaced";
    /** set by the test port: dialogs answer "yes" without showing */
    static boolean headlessDialogs;

    static Font font(float size, int style) { return new Font(sans, style, 12).deriveFont(size); }
    static Font monoFont(float size, int style) { return new Font(mono, style, 12).deriveFont(size); }

    private static final class Dark extends DefaultMetalTheme {
        private final ColorUIResource p1 = new ColorUIResource(0x1c4f9e), p2 = new ColorUIResource(0x2f6fd0), p3 = new ColorUIResource(0x1d4a8f),
            s1 = new ColorUIResource(0x3a3a3e), s2 = new ColorUIResource(0x2a2a2e), s3 = new ColorUIResource(0x0e0e10),
            white = new ColorUIResource(0x17171a), black = new ColorUIResource(0xeeeeee);
        private final FontUIResource f = new FontUIResource(font(12f, Font.PLAIN)), fb = new FontUIResource(font(12f, Font.BOLD)), fs = new FontUIResource(font(11f, Font.PLAIN));
        @Override public String getName() { return "DJM dark"; }
        @Override protected ColorUIResource getPrimary1() { return p1; }
        @Override protected ColorUIResource getPrimary2() { return p2; }
        @Override protected ColorUIResource getPrimary3() { return p3; }
        @Override protected ColorUIResource getSecondary1() { return s1; }
        @Override protected ColorUIResource getSecondary2() { return s2; }
        @Override protected ColorUIResource getSecondary3() { return s3; }
        @Override protected ColorUIResource getWhite() { return white; }
        @Override protected ColorUIResource getBlack() { return black; }
        @Override public FontUIResource getControlTextFont() { return fb; }
        @Override public FontUIResource getSystemTextFont() { return f; }
        @Override public FontUIResource getUserTextFont() { return f; }
        @Override public FontUIResource getMenuTextFont() { return f; }
        @Override public FontUIResource getWindowTitleFont() { return fb; }
        @Override public FontUIResource getSubTextFont() { return fs; }
    }

    static void theme() {
        Set<String> fam = new HashSet<>(Arrays.asList(GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
        for (String n : new String[] {"Segoe UI", "Arial", "Liberation Sans", "DejaVu Sans"}) if (fam.contains(n)) { sans = n; break; }
        for (String n : new String[] {"Consolas", "Menlo", "Courier New", "Liberation Mono", "DejaVu Sans Mono"}) if (fam.contains(n)) { mono = n; break; }
        try {
            MetalLookAndFeel.setCurrentTheme(new Dark());
            UIManager.setLookAndFeel(new MetalLookAndFeel());
        } catch (Exception e) {
            App.log("theme: " + e);
        }
        UIManager.put("swing.boldMetal", Boolean.FALSE);
        UIManager.put("ToolTip.background", new ColorUIResource(0x26262a));
        UIManager.put("ToolTip.foreground", new ColorUIResource(0xeeeeee));
        UIManager.put("ComboBox.selectionBackground", new ColorUIResource(0x1d4a8f));
        UIManager.put("ComboBox.selectionForeground", new ColorUIResource(0xffffff));
        UIManager.put("Table.gridColor", new ColorUIResource(0x232326));
        UIManager.put("TabbedPane.selected", new ColorUIResource(0x26262a));
        UIManager.put("TabbedPane.contentBorderInsets", new Insets(1, 0, 0, 0));
        UIManager.put("ScrollBar.width", 12);
        UIManager.put(Scroll.class.getName(), Scroll.class);
        UIManager.put("ScrollBarUI", Scroll.class.getName());
        UIManager.put("Slider.horizontalThumbIcon", null);
        UIManager.put("OptionPane.yesButtonText", "Да");
        UIManager.put("OptionPane.noButtonText", "Нет");
        UIManager.put("OptionPane.cancelButtonText", "Отмена");
        UIManager.put("OptionPane.okButtonText", "OK");
    }

    /* ---------------------------------------------------------------- parts */
    /** kind: "" | blue | green | red */
    static JButton btn(String text, String kind) {
        JButton b = new JButton(text);
        b.setFocusable(false);
        b.setFont(font(12f, Font.BOLD));
        b.setMargin(new Insets(4, 9, 4, 9));
        style(b, kind, false);
        return b;
    }
    static void style(JButton b, String kind, boolean on) {
        Color bg = on ? AMBER : switch (kind) { case "blue" -> new Color(0x123a7a); case "green" -> new Color(0x0f4a22); case "red" -> new Color(0x5a1010); default -> new Color(0x1b1b1e); };
        Color br = on ? new Color(0xffc37a) : switch (kind) { case "blue" -> BLUE; case "green" -> GREEN; case "red" -> RED; default -> new Color(0x3a3a3e); };
        b.setBackground(bg);
        b.setForeground(on ? Color.BLACK : TXT);
        b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(br), BorderFactory.createEmptyBorder(4, 9, 4, 9)));
        b.setContentAreaFilled(true);
        b.setOpaque(true);
    }
    static JLabel label(String t) { JLabel l = new JLabel(t); l.setForeground(TXT); return l; }
    static JLabel note(String t) { JLabel l = new Note(); l.setForeground(MUTED); l.setFont(font(11f, Font.PLAIN)); l.setText(t); return l; }
    /** small grey text that breaks into lines when it is wider than its row */
    static final class Note extends JLabel {
        @Override public void setText(String t) { super.setText(t == null || t.isEmpty() || t.startsWith("<html>") ? t : "<html>" + html(t).replace("\n", "<br>") + "</html>"); }
        @Override public Dimension getPreferredSize() {
            Dimension d = super.getPreferredSize();
            Container c = getParent();
            if (c == null || !(c.getLayout() instanceof Wrap)) return d;
            while (c.getWidth() == 0 && c.getParent() != null) c = c.getParent();
            int avail = c.getWidth() - 16;
            if (avail > 80 && d.width > avail) {
                Object v = getClientProperty(javax.swing.plaf.basic.BasicHTML.propertyKey);
                if (v instanceof javax.swing.text.View view) {
                    view.setSize(avail, 0);
                    Insets in = getInsets();
                    d = new Dimension(avail, (int) Math.ceil(view.getPreferredSpan(javax.swing.text.View.Y_AXIS)) + in.top + in.bottom);
                    view.setSize(avail, d.height);
                }
            }
            return d;
        }
    }
    static JLabel head(String t) { JLabel l = new JLabel(t); l.setForeground(new Color(0xffb347)); l.setFont(font(11f, Font.BOLD)); return l; }
    static JCheckBox check(String t) { JCheckBox c = new JCheckBox(t); c.setFocusable(false); c.setOpaque(false); c.setForeground(TXT); return c; }
    /** a row of parts that wraps to the next line when the panel is narrow */
    static JPanel row(Component... c) {
        JPanel p = new JPanel(new Wrap()) {
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        p.setOpaque(false);
        for (Component x : c) p.add(x);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }
    /** FlowLayout whose preferred height counts the wrapped lines (the plain one reports a single line) */
    static final class Wrap extends FlowLayout {
        Wrap() { super(FlowLayout.LEFT, 6, 3); }
        @Override public Dimension preferredLayoutSize(Container t) { return size(t, true); }
        @Override public Dimension minimumLayoutSize(Container t) { Dimension d = size(t, false); d.width -= getHgap() + 1; return d; }
        private Dimension size(Container t, boolean pref) {
            synchronized (t.getTreeLock()) {
                Container c = t;
                while (c.getSize().width == 0 && c.getParent() != null) c = c.getParent();
                int tw = c.getSize().width;
                if (tw == 0) tw = Integer.MAX_VALUE;
                Insets in = t.getInsets();
                int max = tw - in.left - in.right - getHgap() * 2, w = 0, h = 0, rw = 0, rh = 0;
                for (Component m : t.getComponents()) {
                    if (!m.isVisible()) continue;
                    Dimension d = pref ? m.getPreferredSize() : m.getMinimumSize();
                    if (rw + d.width > max && rw > 0) { w = Math.max(w, rw); h += rh + getVgap(); rw = 0; rh = 0; }
                    if (rw != 0) rw += getHgap();
                    rw += d.width; rh = Math.max(rh, d.height);
                }
                w = Math.max(w, rw); h += rh;
                return new Dimension(w + in.left + in.right + getHgap() * 2, h + in.top + in.bottom + getVgap() * 2);
            }
        }
    }
    /** a vertical panel for a scroll pane: as wide as the visible area (rows wrap), scrolls up and down only */
    static final class VPanel extends JPanel implements Scrollable {
        VPanel() {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
            setBackground(BG);
            addComponentListener(new java.awt.event.ComponentAdapter() {
                int lastW = -1;
                @Override public void componentResized(java.awt.event.ComponentEvent e) { if (getWidth() != lastW) { lastW = getWidth(); revalidate(); } }
            });
        }
        @Override public Dimension getPreferredScrollableViewportSize() { return getPreferredSize(); }
        @Override public int getScrollableUnitIncrement(Rectangle r, int o, int d) { return 22; }
        @Override public int getScrollableBlockIncrement(Rectangle r, int o, int d) { return Math.max(22, r.height - 22); }
        @Override public boolean getScrollableTracksViewportWidth() { return true; }
        @Override public boolean getScrollableTracksViewportHeight() { return false; }
    }
    /** scroll pane around a VPanel */
    static JScrollPane scroll(JComponent c) {
        JScrollPane sp = new JScrollPane(c, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        sp.setBorder(null);
        sp.getViewport().setBackground(BG);
        return sp;
    }
    /** dark scroll bar: grey thumb, no arrow buttons */
    public static final class Scroll extends javax.swing.plaf.basic.BasicScrollBarUI {
        public static javax.swing.plaf.ComponentUI createUI(JComponent c) { return new Scroll(); }
        private static JButton none() { JButton b = new JButton(); Dimension z = new Dimension(0, 0); b.setPreferredSize(z); b.setMinimumSize(z); b.setMaximumSize(z); b.setFocusable(false); return b; }
        @Override protected JButton createDecreaseButton(int o) { return none(); }
        @Override protected JButton createIncreaseButton(int o) { return none(); }
        @Override protected void paintTrack(Graphics g, JComponent c, Rectangle r) { g.setColor(new Color(0x101012)); g.fillRect(r.x, r.y, r.width, r.height); }
        @Override protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
            if (r.isEmpty() || !scrollbar.isEnabled()) return;
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.setColor(isDragging ? new Color(0x6a6a70) : isThumbRollover() ? new Color(0x56565c) : new Color(0x3c3c41));
            g2.fillRoundRect(r.x + 2, r.y + 2, r.width - 4, r.height - 4, 7, 7);
            g2.dispose();
        }
    }
    /** tab strip: flat dark tabs, the open one bright with an amber line */
    static void tabs(JTabbedPane t) {
        t.setUI(new javax.swing.plaf.basic.BasicTabbedPaneUI() {
            @Override protected void installDefaults() { super.installDefaults(); tabAreaInsets = new Insets(0, 0, 0, 0); contentBorderInsets = new Insets(1, 0, 0, 0); tabInsets = new Insets(6, 14, 6, 14); selectedTabPadInsets = new Insets(0, 0, 0, 0); }
            @Override protected void paintTabBackground(Graphics g, int place, int i, int x, int y, int w, int h, boolean sel) {
                g.setColor(sel ? new Color(0x1e1e22) : getRolloverTab() == i ? new Color(0x17171a) : new Color(0x0b0b0c)); g.fillRect(x, y, w, h);
                if (sel) { g.setColor(AMBER); g.fillRect(x, y, w, 2); }
            }
            @Override protected void paintTabBorder(Graphics g, int place, int i, int x, int y, int w, int h, boolean sel) { g.setColor(new Color(0x2a2a2d)); g.drawLine(x + w - 1, y + 3, x + w - 1, y + h - 4); }
            @Override protected void paintFocusIndicator(Graphics g, int place, Rectangle[] r, int i, Rectangle ir, Rectangle tr, boolean sel) { }
            @Override protected void paintContentBorder(Graphics g, int place, int sel) { Insets in = tabPane.getInsets(); int y = in.top + calculateTabAreaHeight(place, runCount, maxTabHeight); g.setColor(new Color(0x2a2a2d)); g.fillRect(in.left, y, tabPane.getWidth() - in.left - in.right, 1); }
            @Override protected void paintText(Graphics g, int place, Font f, java.awt.FontMetrics fm, int i, String title, Rectangle tr, boolean sel) {
                g.setFont(f); ((Graphics2D) g).setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                g.setColor(sel ? Color.WHITE : MUTED); g.drawString(title, tr.x, tr.y + fm.getAscent());
            }
            @Override protected int getTabLabelShiftX(int place, int i, boolean sel) { return 0; }
            @Override protected int getTabLabelShiftY(int place, int i, boolean sel) { return 0; }
        });
        t.setFont(font(12f, Font.BOLD));
        t.setBackground(BG); t.setOpaque(true);
        t.addMouseMotionListener(new java.awt.event.MouseMotionAdapter() { @Override public void mouseMoved(java.awt.event.MouseEvent e) { t.repaint(0, 0, t.getWidth(), 34); } });
    }
    static String html(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    /** value + text of a list entry */
    record Opt(String v, String t) {
        @Override public String toString() { return t; }
    }
    static JComboBox<Opt> combo(int width) {
        JComboBox<Opt> c = new JComboBox<>();
        c.setFocusable(false);
        c.setMaximumRowCount(18);
        if (width > 0) { c.setPreferredSize(new Dimension(width, 25)); c.setMaximumSize(new Dimension(width, 25)); }
        return c;
    }
    static JComboBox<Opt> combo(int width, String... vt) {
        JComboBox<Opt> c = combo(width);
        for (int i = 0; i + 1 < vt.length; i += 2) c.addItem(new Opt(vt[i], vt[i + 1]));
        return c;
    }
    /** fills the list and selects val; a value that is not in the list is shown as missing (settings of a device that is unplugged) */
    static void fill(JComboBox<Opt> c, List<Opt> opts, String val) {
        c.removeAllItems();
        for (Opt o : opts) c.addItem(o);
        if (!select(c, val)) {
            if (val != null && !val.isEmpty()) { Opt o = new Opt(val, "(!) нет в системе: " + val.replaceFirst("^.*::", "")); c.addItem(o); c.setSelectedItem(o); }
            else if (c.getItemCount() > 0) c.setSelectedIndex(0);
        }
    }
    static boolean select(JComboBox<Opt> c, String val) {
        for (int i = 0; i < c.getItemCount(); i++) if (c.getItemAt(i).v().equals(val)) { c.setSelectedIndex(i); return true; }
        return false;
    }
    static String val(JComboBox<Opt> c) { Object o = c.getSelectedItem(); return o instanceof Opt x ? x.v() : ""; }

    /** small horizontal level bar, value 0..1 */
    static final class Vu extends JComponent {
        double v; Color col = new Color(0x27d43c);
        Vu(int w) { setPreferredSize(new Dimension(w, 8)); setMaximumSize(new Dimension(w, 8)); }
        void set(double x) { x = App.clamp01(x); if (Math.abs(x - v) > 0.004) { v = x; repaint(); } }
        @Override protected void paintComponent(Graphics g) {
            g.setColor(Color.BLACK); g.fillRect(0, 0, getWidth(), getHeight());
            g.setColor(col); g.fillRect(0, 0, (int) Math.round(getWidth() * v), getHeight());
            g.setColor(new Color(0x333336)); g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
        }
    }
    /** peak 0..1 (linear) -> bar position, the scale covers 48 dB */
    static double vuPos(double peak) { return App.clamp((20 * Math.log10(Math.max(peak, 1e-5)) + 48) / 48, 0, 1); }

    /** a line of text from the user; null = cancelled (tests: the default) */
    static String ask(Component parent, String text, String def) {
        if (headlessDialogs) return def;
        Object o = JOptionPane.showInputDialog(parent, text, "DJM-800 DJ App", JOptionPane.QUESTION_MESSAGE, null, null, def);
        return o == null ? null : String.valueOf(o);
    }
    static boolean confirm(Component parent, String text) {
        if (headlessDialogs) return true;
        return JOptionPane.showConfirmDialog(parent, text, "DJM-800 DJ App", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) == JOptionPane.YES_OPTION;
    }
}
