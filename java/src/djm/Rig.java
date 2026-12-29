package djm;

import djm.App.Ctl;
import djm.App.Deck;
import djm.App.Strip;
import djm.App.Sw;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.LinearGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.AffineTransform;
import java.awt.geom.Arc2D;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;
import javax.swing.JComponent;
import javax.swing.Timer;

/**
 * The painted rig: CDJ-1000MK3 (A) | DJM-800 | CDJ-1000MK3 (B). Every face is 560 x 656 units; the whole picture is
 * scaled to the window. The fixed print (labels, lines, plates) is drawn once into a picture per face, the moving
 * parts (knobs, faders, lamps, displays, jog) are drawn on every frame. Coordinates are the ones of the earlier
 * HTML panel, so both versions look the same.
 */
final class Rig extends JComponent {
    static final int FW = 560, FH = 656, GAP = 12, TOTAL = 3 * FW + 2 * GAP;
    static final Color SILK = new Color(0xd6d6d6), DIM = new Color(0x777777), LINE = new Color(0x3b3b3d), AMBER = new Color(0xff9a1f), HL = new Color(0xffb347);
    static String sans = "SansSerif", mono = "Monospaced";
    static Font F(double size, int style) { return new Font(sans, style, 10).deriveFont((float) size); }
    static Font FM(double size) { return new Font(mono, Font.BOLD, 10).deriveFont((float) size); }
    static boolean blink(int periodMs) { return (long) EN.nowMs() % periodMs < periodMs / 2; }
    static Color rgba(int rgb, double a) { return new Color((rgb >> 16) & 255, (rgb >> 8) & 255, rgb & 255, (int) Math.round(App.clamp01(a) * 255)); }

    /* ================= widgets ================= */
    abstract static class W {
        String key; double x, y, w, h; boolean round; boolean down;
        void box(double cx, double cy, double bw, double bh) { x = cx - bw / 2; y = cy - bh / 2; w = bw; h = bh; }
        boolean hit(double px, double py) {
            double pad = Math.max(0, (13 - Math.min(w, h)) / 2);          // very small buttons get a larger target
            if (round) { double dx = (px - (x + w / 2)) / (w / 2 + pad), dy = (py - (y + h / 2)) / (h / 2 + pad); return dx * dx + dy * dy <= 1; }
            return px >= x - pad && px <= x + w + pad && py >= y - pad && py <= y + h + pad;
        }
        Shape outline() { return round ? new Ellipse2D.Double(x - 2, y - 2, w + 4, h + 4) : new RoundRectangle2D.Double(x - 2, y - 2, w + 4, h + 4, 4, 4); }
        abstract void paint(Graphics2D g);
        /** changes when the picture of the control changes: only then its piece of the screen is painted again */
        long sig() { return down ? 1 : 0; }
        long last = Long.MIN_VALUE;
        /** area the control paints into (with its glow), face units: x, y, w, h */
        double[] box() { double p = Math.min(40, Math.max(8, 0.5 * Math.max(w, h))); return new double[] {x - p, y - p, w + 2 * p, h + 2 * p}; }
        void press(double px, double py, MouseEvent e) { }
        void drag(double px, double py, MouseEvent e) { }
        void release(double px, double py, MouseEvent e) { }
        void wheel(int sign, MouseEvent e) { }
        void dbl() { }
    }
    /** a moving picture without a control (display, meter, lamp) */
    static final class Dyn {
        final double[] box; final Consumer<Graphics2D> p; final LongSupplier sig; long last = Long.MIN_VALUE;
        Dyn(double x, double y, double w, double h, LongSupplier sig, Consumer<Graphics2D> p) { box = new double[] {x, y, w, h}; this.sig = sig; this.p = p; }
    }
    /** a number that changes n times a second: signature of things that move by themselves */
    static long clock(int perSecond) { return (long) (EN.nowMs() * perSecond / 1000); }
    static final class Face {
        final boolean cdj;
        final List<Consumer<Graphics2D>> deco = new ArrayList<>();
        final List<Dyn> dyn = new ArrayList<>();
        final List<W> ws = new ArrayList<>();
        BufferedImage bg; double bgScale;
        Face(boolean cdj) { this.cdj = cdj; }
    }

    static RadialGradientPaint rad(double cx, double cy, double r, double fxp, double fyp, float[] st, Color... c) {
        return new RadialGradientPaint(new Point2D.Double(cx, cy), (float) (r * 1.05), new Point2D.Double(cx - r + 2 * r * fxp, cy - r + 2 * r * fyp), st, c,
            java.awt.MultipleGradientPaint.CycleMethod.NO_CYCLE);
    }
    static Color C(int rgb) { return new Color(rgb); }
    static final float[] S2 = {0f, 1f}, S3 = {0f, .62f, 1f};
    static void glow(Graphics2D g, double cx, double cy, double r, int rgb) {
        g.setPaint(new RadialGradientPaint(new Point2D.Double(cx, cy), (float) r, new float[] {0f, .45f, 1f}, new Color[] {rgba(rgb, .55), rgba(rgb, .28), rgba(rgb, 0)}));
        g.fill(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));
    }
    /** text: (x, y) = anchor, y is the middle of the block; align -1 left, 0 centre, 1 right; "\n" = new line */
    static void text(Graphics2D g, String s, double x, double y, Font f, Color c, int align) {
        g.setFont(f); g.setColor(c);
        String[] ln = s.split("\n");
        double lh = f.getSize2D() * 1.15, y0 = y - lh * (ln.length - 1) / 2 + f.getSize2D() * 0.355;
        java.awt.FontMetrics fm = g.getFontMetrics();
        for (int i = 0; i < ln.length; i++) {
            double w = fm.getStringBounds(ln[i], g).getWidth();
            g.drawString(ln[i], (float) (align < 0 ? x : align > 0 ? x - w : x - w / 2), (float) (y0 + i * lh));
        }
    }
    static double textW(Graphics2D g, String s, Font f) { return g.getFontMetrics(f).getStringBounds(s, g).getWidth(); }
    /** small pictograms drawn as shapes (no dependence on the fonts of the computer) */
    static void icon(Graphics2D g, String name, double cx, double cy, double s, Color c) {
        g.setColor(c);
        switch (name) {
            case "left" -> tri(g, cx + s * .4, cy, -s, s);
            case "right" -> tri(g, cx - s * .4, cy, s, s);
            case "prev" -> { g.fill(new Rectangle2D.Double(cx - s * .85, cy - s * .55, s * .28, s * 1.1)); tri(g, cx + s * .75, cy, -s * 1.2, s * 1.1); }
            case "next" -> { g.fill(new Rectangle2D.Double(cx + s * .57, cy - s * .55, s * .28, s * 1.1)); tri(g, cx - s * .75, cy, s * 1.2, s * 1.1); }
            case "rw" -> { tri(g, cx, cy, -s, s * 1.1); tri(g, cx + s, cy, -s, s * 1.1); }
            case "ff" -> { tri(g, cx - s, cy, s, s * 1.1); tri(g, cx, cy, s, s * 1.1); }
            case "play" -> { tri(g, cx - s * 1.5, cy, s * 1.1, s * 1.3); g.fill(new Rectangle2D.Double(cx + s * .35, cy - s * .65, s * .4, s * 1.3)); g.fill(new Rectangle2D.Double(cx + s * 1.05, cy - s * .65, s * .4, s * 1.3));
                g.setStroke(new BasicStroke((float) (s * .16))); g.draw(new Line2D.Double(cx - s * .05, cy + s * .7, cx + s * .15, cy - s * .7)); }
            case "eject" -> { Path2D p = new Path2D.Double(); p.moveTo(cx - s, cy + s * .15); p.lineTo(cx + s, cy + s * .15); p.lineTo(cx, cy - s * .9); p.closePath(); g.fill(p); g.fill(new Rectangle2D.Double(cx - s, cy + s * .45, 2 * s, s * .4)); }
            default -> { }
        }
    }
    /** triangle with the vertical side at x and the tip at x + len */
    static void tri(Graphics2D g, double x, double cy, double len, double hgt) {
        Path2D p = new Path2D.Double();
        p.moveTo(x, cy - hgt / 2); p.lineTo(x, cy + hgt / 2); p.lineTo(x + len, cy); p.closePath();
        g.fill(p);
    }

    final class Knob extends W {
        final Ctl c; final double cx, cy, d; final int kind;       // 0 small grey, 1 EQ (silver rim), 2 black
        double sy, sv; boolean drag;
        Knob(Face f, String key, double x, double y, double d, String cls, double def, DoubleConsumer fn) {
            this.key = key; cx = x; cy = y; this.d = d; kind = cls.equals("k-eq") ? 1 : cls.equals("k-blk") ? 2 : 0;
            box(x, y, d + 6, d + 6); round = true;
            c = new Ctl(key, def, fn);
            App.ctl.put(key, c); App.regAbs(key, this, () -> c.v, v -> c.set(v), def); App.inits.add(() -> c.set(def));
            f.ws.add(this);
            f.deco.add(g -> {                                              // scale marks around the knob
                g.setColor(C(0xc8c8c8)); g.setStroke(new BasicStroke(d > 30 ? 1.1f : .8f));
                for (int i = 0; i <= 10; i++) { double a = Math.toRadians(-135 + 27 * i); g.draw(new Line2D.Double(x + Math.sin(a) * (d / 2 + 1.6), y - Math.cos(a) * (d / 2 + 1.6), x + Math.sin(a) * (d / 2 + 4.6), y - Math.cos(a) * (d / 2 + 4.6))); }
            });
        }
        @Override long sig() { return Double.doubleToLongBits(c.v) * 31 + (down ? 1 : 0); }
        @Override void paint(Graphics2D g) {
            double r = d / 2;
            g.setColor(rgba(0, .55)); g.fill(new Ellipse2D.Double(cx - r, cy - r + 1.5, d, d));
            if (kind == 1) g.setPaint(new RadialGradientPaint(new Point2D.Double(cx, cy), (float) r, new float[] {0f, .5f, .51f, .57f, .59f, .68f, 1f}, new Color[] {C(0x19191a), C(0x19191a), C(0x060606), C(0x060606), C(0xd2d2d4), C(0xf4f4f4), C(0x8c8c8e)}));
            else if (kind == 2) g.setPaint(rad(cx, cy, r, .5, .3, new float[] {0f, .65f, 1f}, C(0x3a3a3c), C(0x111111), C(0)));
            else g.setPaint(rad(cx, cy, r, .5, .3, S3, C(0x4c4c4f), C(0x1d1d1f), C(0x0b0b0c)));
            g.fill(new Ellipse2D.Double(cx - r, cy - r, d, d));
            AffineTransform t = g.getTransform();
            g.rotate(Math.toRadians(-135 + c.v * 270), cx, cy);
            g.setColor(Color.WHITE);
            g.fill(new RoundRectangle2D.Double(cx - 1, cy - r + (kind == 1 ? 1 : 1.5), 2, d * (kind == 1 ? .46 : .42), 1, 1));
            g.setTransform(t);
        }
        @Override void press(double px, double py, MouseEvent e) { sy = e.getYOnScreen(); sv = c.v; drag = true; }
        @Override void drag(double px, double py, MouseEvent e) { if (drag) c.set(sv + (sy - e.getYOnScreen()) / (e.isShiftDown() ? 600.0 : 150.0)); }
        @Override void release(double px, double py, MouseEvent e) { drag = false; }
        @Override void dbl() { c.set(c.def); }
        @Override void wheel(int sign, MouseEvent e) { c.set(c.v - sign * 0.03); }
    }

    /** fader: chf = channel fader, xf = crossfader, tempo = CDJ tempo slider */
    final class Slider extends W {
        final Ctl c; final boolean vert, inv; final double capLen, span, snap; final String cls;
        double off; boolean drag;
        Slider(Face f, String key, double x, double y, double w, double h, boolean vert, double capLen, boolean inv, double def, double snap, String cls, DoubleConsumer fn) {
            this.key = key; this.x = x; this.y = y; this.w = w; this.h = h; this.vert = vert; this.inv = inv; this.capLen = capLen; this.snap = snap; this.cls = cls;
            span = (vert ? h : w) - capLen;
            c = new Ctl(key, def, fn);
            App.ctl.put(key, c); App.regAbs(key, this, () -> c.v, v -> c.set(v), def); App.inits.add(() -> c.set(def));
            f.ws.add(this);
            f.deco.add(g -> {
                if (cls.equals("tempo")) {
                    g.setPaint(new LinearGradientPaint((float) x, 0, (float) (x + w), 0, new float[] {0f, .5f, 1f}, new Color[] {C(0x0c0c0c), C(0x1b1b1d), C(0x0c0c0c)}));
                    g.fill(new RoundRectangle2D.Double(x, y, w, h, 6, 6));
                    g.setColor(C(0x3a3a3c)); g.setStroke(new BasicStroke(1f)); g.draw(new RoundRectangle2D.Double(x + .5, y + .5, w - 1, h - 1, 6, 6));
                    g.setColor(rgba(0x555555, .8)); g.setStroke(new BasicStroke(.9f));
                    for (double yy = y + 14; yy <= y + h - 14; yy += 6.2) g.draw(new Line2D.Double(x + 5, yy, x + w - 5, yy));
                }
                if (cls.equals("chf")) {
                    g.setColor(C(0x9a9a9a)); g.setStroke(new BasicStroke(.9f));
                    for (double yy = y + 13; yy <= y + h - 13; yy += 10.7) { g.draw(new Line2D.Double(x + 3, yy, x + 10, yy)); g.draw(new Line2D.Double(x + w - 10, yy, x + w - 3, yy)); }
                }
                double sw = cls.equals("tempo") ? 4 : 5;
                Shape slot = vert ? new RoundRectangle2D.Double(x + w / 2 - sw / 2, y + 5, sw, h - 10, 3, 3) : new RoundRectangle2D.Double(x + 5, y + h / 2 - 2.5, w - 10, 5, 3, 3);
                g.setColor(C(0x343436)); g.setStroke(new BasicStroke(2f)); g.draw(slot);
                g.setColor(Color.BLACK); g.fill(slot);
            });
        }
        double capPos() { return (inv ? 1 - c.v : c.v) * span; }
        @Override long sig() { return Double.doubleToLongBits(c.v) * 31 + (down ? 1 : 0); }
        @Override double[] box() { return new double[] {x - 8, y - 8, w + 16, h + 16}; }
        @Override void paint(Graphics2D g) {
            double p = capPos();
            if (cls.equals("xf")) {
                double cx = x + p, cy = y + h / 2 - 18;
                g.setColor(rgba(0, .6)); g.fill(new RoundRectangle2D.Double(cx, cy + 3, 15, 36, 3, 3));
                g.setPaint(new LinearGradientPaint((float) cx, 0, (float) (cx + 15), 0, new float[] {0f, .36f, .43f, .57f, .64f, 1f}, new Color[] {C(0x444444), C(0x161616), C(0xfafafa), C(0xfafafa), C(0x161616), C(0x3a3a3a)}));
                g.fill(new RoundRectangle2D.Double(cx, cy, 15, 36, 3, 3));
            } else if (cls.equals("chf")) {
                double cx = x + w / 2 - 16, cy = y + p;
                g.setColor(rgba(0, .6)); g.fill(new RoundRectangle2D.Double(cx, cy + 3, 32, 18, 3, 3));
                g.setPaint(new LinearGradientPaint(0, (float) cy, 0, (float) (cy + 18), new float[] {0f, .38f, .43f, .57f, .62f, 1f}, new Color[] {C(0x444444), C(0x161616), C(0xfafafa), C(0xfafafa), C(0x161616), C(0x3a3a3a)}));
                g.fill(new RoundRectangle2D.Double(cx, cy, 32, 18, 3, 3));
            } else {
                double cx = x + w / 2 - 15, cy = y + p;
                g.setColor(rgba(0, .6)); g.fill(new RoundRectangle2D.Double(cx, cy + 3, 30, 28, 3, 3));
                g.setPaint(new LinearGradientPaint(0, (float) cy, 0, (float) (cy + 28), new float[] {0f, .14f, .30f, .45f, .48f, .52f, .56f, .75f, .90f, 1f},
                    new Color[] {C(0x8f9296), C(0xf2f3f5), C(0xb9bcc0), C(0xf5f5f5), C(0x1b1b1b), C(0x1b1b1b), C(0xe7e8ea), C(0x9a9da1), C(0xe9eaec), C(0x6d7074)}));
                g.fill(new RoundRectangle2D.Double(cx, cy, 30, 28, 3, 3));
            }
        }
        private void move(double px, double py) {
            double f = App.clamp01(((vert ? py - y : px - x) - off - capLen / 2) / span), v = inv ? 1 - f : f;
            if (snap > 0 && Math.abs(v - c.def) < snap) v = c.def;
            c.set(v);
        }
        @Override void press(double px, double py, MouseEvent e) {
            drag = true;
            double q = (vert ? py - y : px - x), p = capPos();
            off = q >= p && q <= p + capLen ? q - (p + capLen / 2) : 0;
            move(px, py);
        }
        @Override void drag(double px, double py, MouseEvent e) { if (drag) move(px, py); }
        @Override void release(double px, double py, MouseEvent e) { drag = false; }
        @Override void dbl() { c.set(c.def); }
        @Override void wheel(int sign, MouseEvent e) { c.set(c.v - sign * 0.02 * (vert ? (inv ? 1 : -1) : 1)); }
    }

    /** slide switch with 2 or 3 positions */
    final class Switch extends W {
        final Sw s;
        Switch(Face f, String key, double x, double y, int n, int def, IntConsumer fn, double w) {
            this.key = key;
            box(x, y, w, 10);
            s = new Sw(key, n, def, fn);
            App.sws.put(key, s); App.regSel(key, this, () -> n, false, null, () -> s.v, v -> s.set((int) Math.round(v))); App.inits.add(() -> s.set(def));
            f.ws.add(this);
        }
        @Override long sig() { return s.v * 2L + (down ? 1 : 0); }
        @Override void paint(Graphics2D g) {
            g.setColor(C(0x040404)); g.fill(new RoundRectangle2D.Double(x, y, w, h, 3, 3));
            g.setColor(C(0x555555)); g.setStroke(new BasicStroke(1f)); g.draw(new RoundRectangle2D.Double(x + .5, y + .5, w - 1, h - 1, 3, 3));
            double kx = x + 2 + s.v / (double) (s.n - 1) * (w - 14);
            g.setPaint(new GradientPaint(0, (float) (y + 2), C(0xf4f4f4), 0, (float) (y + 8), C(0x8b8b8b)));
            g.fill(new RoundRectangle2D.Double(kx, y + 2, 10, 6, 2, 2));
        }
        @Override void press(double px, double py, MouseEvent e) {
            int v = (int) App.clamp(Math.floor((px - x) / w * s.n), 0, s.n - 1);
            if (s.n == 2) v = s.v != 0 ? 0 : 1;
            s.set(v);
        }
        @Override void wheel(int sign, MouseEvent e) { s.set(s.v - sign); }
    }

    /** rotary selector with printed positions */
    final class Selector extends W {
        final Sw s; final double cx, cy, d, a0, a1, rx, ry; final String[] labels;
        double sy; int sv; boolean moved, drag;
        Selector(Face f, String key, double x, double y, double d, String[] labels, int def, double a0, double a1, double rx, double ry, IntConsumer fn) {
            this.key = key; cx = x; cy = y; this.d = d; this.labels = labels; this.a0 = a0; this.a1 = a1; this.rx = rx; this.ry = ry;
            box(x, y, d + 4, d + 4); round = true;
            int n = labels.length;
            s = new Sw(key, n, def, fn);
            App.sws.put(key, s); App.regSel(key, this, () -> n, false, labels, () -> s.v, v -> s.set((int) Math.round(v))); App.inits.add(() -> s.set(def, true));
            f.ws.add(this);
        }
        double ang(int i) { return a0 + (a1 - a0) * i / (labels.length - 1); }
        @Override long sig() { return s.v * 2L + (down ? 1 : 0); }
        @Override double[] box() { double p = Math.max(Math.max(rx, ry), d / 2) + 14; return new double[] {cx - p, cy - p, 2 * p, 2 * p}; }
        @Override void paint(Graphics2D g) {
            Font f = F(4.8, Font.BOLD);
            for (int i = 0; i < labels.length; i++) {
                double a = Math.toRadians(ang(i)), sn = Math.sin(a);
                text(g, labels[i], cx + sn * rx, cy - Math.cos(a) * ry, f, i == s.v ? HL : SILK, Math.abs(sn) < 0.08 ? 0 : sn < 0 ? 1 : -1);
            }
            double r = d / 2;
            g.setColor(rgba(0, .55)); g.fill(new Ellipse2D.Double(cx - r, cy - r + 1.5, d, d));
            g.setPaint(rad(cx, cy, r, .5, .3, S3, C(0x55555a), C(0x19191b), C(0x050505)));
            g.fill(new Ellipse2D.Double(cx - r, cy - r, d, d));
            AffineTransform t = g.getTransform();
            g.rotate(Math.toRadians(ang(s.v)), cx, cy);
            g.setColor(Color.WHITE); g.fill(new RoundRectangle2D.Double(cx - 1.5, cy - r + 1.5, 3, d * .5, 1, 1));
            g.setTransform(t);
        }
        @Override void press(double px, double py, MouseEvent e) { sy = e.getYOnScreen(); sv = s.v; moved = false; drag = true; }
        @Override void drag(double px, double py, MouseEvent e) {
            if (!drag) return;
            int i = (int) App.clamp(sv + Math.round((sy - e.getYOnScreen()) / 9.0), 0, s.n - 1);
            if (i != s.v) { moved = true; s.set(i); }
        }
        @Override void release(double px, double py, MouseEvent e) {
            if (drag && !moved) s.set((s.v + (px < cx || e.isShiftDown() ? -1 : 1) + s.n) % s.n);
            drag = false;
        }
        @Override void wheel(int sign, MouseEvent e) { s.set(s.v - sign); }
    }

    /** push button; the look is chosen by the style name (the names are the CSS classes of the HTML panel) */
    final class Btn extends W {
        final String style; final double cx, cy; String label = "", icon; double fs;
        Consumer<MouseEvent> fn; Runnable hDown, hUp;
        BooleanSupplier on = () -> false, blinkOn = () -> false, off = () -> false, rec = () -> false;
        char led; boolean held;
        Btn(Face f, String style, double x, double y, String label, String key) {
            this.style = style; cx = x; cy = y; this.key = key; this.label = label == null ? "" : label;
            switch (style) {
                case "cue" -> { box(x, y, 44, 17); fs = 7; }
                case "cfx" -> { box(x, y, 30, 15); fs = 4.6; }
                case "fs" -> { box(x, y, 13, 13); round = true; fs = 6.5; }
                case "rb" -> { box(x, y, 14, 14); round = true; fs = 6; }
                case "amb", "sv" -> { box(x, y, 26, 26); round = true; fs = 7; }
                case "big" -> { box(x, y, 58, 58); round = true; fs = 9; }
                case "hot" -> { box(x, y, 28, 24); fs = 10; }
                case "sq" -> { box(x, y, 28, 16); fs = 5.5; }
                case "tap" -> { box(x, y, 30, 30); round = true; fs = 7; }
                case "fxon" -> { box(x, y, 34, 34); round = true; }
                case "lim" -> { box(x, y, 40, 15); fs = 6; }
                default -> { box(x, y, 22, 13); fs = 7; }                      // beat
            }
            f.ws.add(this);
        }
        Btn size(double bw, double bh) { box(cx, cy, bw, bh); return this; }
        Btn d(double dia) { box(cx, cy, dia, dia); return this; }
        Btn on(BooleanSupplier b) { on = b; return this; }
        Btn ic(String n) { icon = n; return this; }
        Btn led(char c) { led = c; return this; }
        private void rr(Graphics2D g, int c0, int c1, int ring, double rw) {
            if (rw > 0) { g.setColor(C(ring)); g.fill(new RoundRectangle2D.Double(x - rw, y - rw, w + 2 * rw, h + 2 * rw, 4 + rw, 4 + rw)); }
            g.setColor(Color.BLACK); g.fill(new RoundRectangle2D.Double(x - .7, y - .7, w + 1.4, h + 1.4, 4, 4));
            g.setPaint(new GradientPaint(0, (float) y, C(c0), 0, (float) (y + h), C(c1)));
            g.fill(new RoundRectangle2D.Double(x, y, w, h, 3.5, 3.5));
            g.setColor(rgba(0xffffff, .16)); g.setStroke(new BasicStroke(.6f)); g.draw(new Line2D.Double(x + 1.5, y + .6, x + w - 1.5, y + .6));
        }
        private void circ(Graphics2D g, double ring, int ringCol, float[] st, Color... c) {
            double r = w / 2;
            if (ring > 0) { g.setColor(Color.BLACK); g.fill(new Ellipse2D.Double(cx - r - ring - 1, cy - r - ring - 1, w + 2 * ring + 2, w + 2 * ring + 2)); g.setColor(C(ringCol)); g.fill(new Ellipse2D.Double(cx - r - ring, cy - r - ring, w + 2 * ring, w + 2 * ring)); }
            g.setColor(Color.BLACK); g.fill(new Ellipse2D.Double(cx - r - .8, cy - r - .8, w + 1.6, w + 1.6));
            g.setPaint(rad(cx, cy, r, .4, .3, st, c));
            g.fill(new Ellipse2D.Double(cx - r, cy - r, w, w));
        }
        @Override long sig() {
            boolean o = on.getAsBoolean(), b = blinkOn.getAsBoolean();
            long t = b || (o && (style.equals("cfx") || style.equals("fxon"))) ? clock(20) : 0;          // blinking lamps
            return (o ? 1 : 0) | (b ? 2 : 0) | (off.getAsBoolean() ? 4 : 0) | (rec.getAsBoolean() ? 8 : 0) | (down ? 16 : 0) | (held ? 32 : 0)
                | (style.equals("lim") && App.limGr > 0.3 ? 64 : 0) | ((long) (label.hashCode() & 0xffff) << 8) | (t << 24);
        }
        @Override void paint(Graphics2D g) {
            boolean o = on.getAsBoolean(), bl = blinkOn.getAsBoolean() && blink(500);
            Color tc = SILK;
            switch (style) {
                case "cue" -> { if (o) { glow(g, cx, cy, w * .75, 0xff8a17); rr(g, 0xffc163, 0xff8a17, 0, 0); tc = C(0x2a1200); } else { rr(g, 0xb8651b, 0x8a4610, 0, 0); tc = C(0x3a1c00); } }
                case "lim" -> { if (o) { boolean hit = App.limGr > 0.3; glow(g, cx, cy, w * .7, hit ? 0xff3b2a : 0x2fd04a); rr(g, hit ? 0xff8a6a : 0x6be07a, hit ? 0xd0301a : 0x1f9a34, 0, 0); } else rr(g, 0x2b2b2d, 0x111111, 0x3a3a3c, 1.2); }
                case "cfx" -> { if (o && !blink(1000)) { glow(g, cx, cy, w * .8, 0x2f7df6); rr(g, 0x7fb4ff, 0x2f7df6, 0, 0); tc = Color.WHITE; } else if (o) { rr(g, 0x3f6fc0, 0x1f4a9a, 0, 0); tc = Color.WHITE; } else { rr(g, 0x1d3f8a, 0x122a61, 0, 0); tc = C(0xbcd4ff); } }
                case "fs" -> { if (o) { glow(g, cx, cy, w, 0xff8a17); circ(g, 0, 0, S2, C(0xffd08a), C(0xff8a17)); } else circ(g, 0, 0, S2, C(0xc9792c), C(0x7a3d0c)); tc = C(0x3a1c00); }
                case "rb" -> {
                    circ(g, 1.2, 0x333333, new float[] {0f, .7f, 1f}, C(0x4a4a4d), C(0x141415), C(0x101010));
                    if (led != 0) {
                        int offC = led == 'g' ? 0x0c3a12 : led == 'o' ? 0x3a2208 : 0x3a0c0c, onC = led == 'g' ? 0x42ff5a : led == 'o' ? 0xff9a1f : 0xff3b2a;
                        double lr = w * .19;
                        if (o) glow(g, cx, cy, lr * 3, onC);
                        g.setColor(C(o ? onC : offC)); g.fill(new Ellipse2D.Double(cx - lr, cy - lr, 2 * lr, 2 * lr));
                    }
                    tc = C(0xdddddd);
                }
                case "amb" -> {
                    boolean dim = off.getAsBoolean() || bl;
                    if (!dim) glow(g, cx, cy, w * .95, 0xff9a1f);
                    if (dim) circ(g, 2.4, 0x2a2a2c, new float[] {0f, .6f, 1f}, C(0xc98a3a), C(0x8a4e0a), C(0x4a2803));
                    else circ(g, 2.4, 0x2a2a2c, new float[] {0f, .55f, 1f}, C(0xffdc9a), C(0xff9a1f), C(0xb55a05));
                }
                case "sv" -> { circ(g, 0, 0, new float[] {0f, .45f, 1f}, Color.WHITE, C(0xbfc2c6), C(0x6a6d71)); tc = C(0x333333); }
                case "big" -> {
                    boolean p = label.isEmpty();
                    boolean lit = blinkOn.getAsBoolean() ? blink(800) : o;
                    int ring = p ? (lit ? 0x3be052 : 0x12501d) : (lit ? 0xff6a1f : 0x7a2f0e);
                    if (lit) glow(g, cx, cy, w * .85, ring);
                    circ(g, 6, ring, new float[] {0f, .42f, 1f}, Color.WHITE, C(0xc3c6ca), C(0x70737a));
                    tc = C(0x444444);
                }
                case "hot" -> {
                    if (rec.getAsBoolean()) { glow(g, cx, cy, w * .8, 0xff6a1f); rr(g, 0xd4581a, 0x8a2f08, 0x3a3a3c, 1.6); tc = C(0xffd2b0); }
                    else if (o) { glow(g, cx, cy, w * .8, 0x2fd04a); rr(g, 0x2c8a3a, 0x125a1e, 0x3a3a3c, 1.6); tc = C(0xb9ffc2); }
                    else { rr(g, 0x2b2b2d, 0x111111, 0x3a3a3c, 1.6); tc = C(0x5a5a5a); }
                }
                case "sq" -> { if (o) glow(g, cx, cy, w * .7, 0xff3b2a); rr(g, 0x333333, 0x111111, o ? 0xff3b2a : 0x333333, 1.6); tc = C(0xdddddd); }
                case "tap" -> { glow(g, cx, cy, w * .85, 0x2fd04a); circ(g, 2.4, 0x1fae3a, new float[] {0f, .7f, 1f}, C(0x3a3a3c), C(0x0c0c0c), C(0x080808)); tc = C(0xccffee); }
                case "fxon" -> {
                    if (o && !blink(600)) { glow(g, cx, cy, w, 0xffa01f); circ(g, 2.4, 0x2c2c2e, new float[] {0f, .5f, 1f}, C(0xfff0c9), C(0xffb01f), C(0xd06a00)); }
                    else circ(g, 2.4, 0x2c2c2e, new float[] {0f, .6f, 1f}, C(0xd99a4a), C(0x9a5a0a), C(0x4a2803));
                }
                default -> { rr(g, 0x333333, 0x0f0f0f, 0x2c2c2e, 1.6); tc = C(0xdddddd); }
            }
            if (icon != null) icon(g, icon, cx, cy, style.equals("big") ? 7 : style.equals("sv") ? 4.4 : Math.min(w, h) * .3, tc);
            else if (!label.isEmpty()) text(g, label, cx, cy, F(fs, Font.BOLD), tc, 0);
            if (down) { g.setColor(rgba(0xffffff, .22)); g.fill(round ? new Ellipse2D.Double(x, y, w, h) : new RoundRectangle2D.Double(x, y, w, h, 3.5, 3.5)); }
        }
        @Override void press(double px, double py, MouseEvent e) {
            if (hDown != null) { held = true; App.safe(hDown, key); }
            else if (fn != null) App.safe(() -> fn.accept(e), key == null ? style : key);
        }
        @Override void release(double px, double py, MouseEvent e) { if (held) { held = false; App.safe(hUp, key); } }
    }
    Btn btn(Face f, String style, double x, double y, String label, Consumer<MouseEvent> fn, String key) {
        Btn b = new Btn(f, style, x, y, label, key);
        b.fn = fn;
        if (key != null) { Runnable r = () -> App.safe(() -> fn.accept(null), key); App.acts.put(key, r); App.regBtn(key, b, r); }
        return b;
    }
    Btn holdBtn(Face f, String style, double x, double y, String label, Runnable dn, Runnable up, String key) {
        Btn b = new Btn(f, style, x, y, label, key);
        b.hDown = dn; b.hUp = up;
        App.acts.put(key, () -> { App.safe(dn, key); EN.later(30, () -> App.safe(up, key)); });
        App.regHold(key, b, () -> App.safe(dn, key), () -> App.safe(up, key));
        return b;
    }

    /* ---------------------------------------------------------------- fixed print */
    static void lb(Face f, double x, double y, String t, String cls) {
        double size = 6.5; int align = 0, style = Font.BOLD; Color col = SILK; boolean boxed = false, upper = true;
        for (String c : cls.split(" ")) {
            switch (c) {
                case "s4" -> size = 4.8; case "s5" -> size = 5.6; case "s8" -> size = 8; case "s9" -> size = 9;
                case "l" -> align = -1; case "r" -> align = 1; case "dim" -> col = DIM; case "boxed" -> boxed = true;
                case "logo" -> { size = 30; style = Font.BOLD | Font.ITALIC; col = C(0xcfcfd2); upper = false; }
                case "num" -> { size = 17; style = Font.BOLD | Font.ITALIC; col = C(0xe4e4e4); }
                case "mp3" -> { size = 12; style = Font.BOLD | Font.ITALIC; col = C(0xdddddd); upper = false; }
                default -> { }
            }
        }
        final String s = upper ? t.toUpperCase() : t;
        final double sz = size; final int al = align, st = style; final Color cc = col; final boolean bx = boxed;
        f.deco.add(g -> {
            Font fn = F(sz, st);
            if (bx) {
                double w = textW(g, s, fn) + 6, h = sz * 1.15 + 2;
                g.setColor(cc); g.setStroke(new BasicStroke(.7f)); g.draw(new RoundRectangle2D.Double(x - w / 2, y - h / 2, w, h, 2, 2));
            }
            if (st != Font.BOLD && sz > 20) text(g, s, x, y + 1, fn, Color.BLACK, al);
            text(g, s, x, y, fn, cc, al);
        });
    }
    static void lb(Face f, double x, double y, String t) { lb(f, x, y, t, ""); }
    static void hline(Face f, double x, double y, double w, int col) { f.deco.add(g -> { g.setColor(C(col)); g.fill(new Rectangle2D.Double(x, y, w, 1)); }); }
    static void vline(Face f, double x, double y, double h) { f.deco.add(g -> { g.setColor(LINE); g.fill(new Rectangle2D.Double(x, y, 1, h)); }); }
    static void plate(Face f, double x, double y, double w, double h, boolean dark) {
        f.deco.add(g -> {
            if (dark) g.setColor(C(0x0b0b0c)); else g.setPaint(new GradientPaint(0, (float) y, C(0x1f1f20), 0, (float) (y + h), C(0x18181a)));
            g.fill(new RoundRectangle2D.Double(x, y, w, h, 3, 3));
            g.setColor(C(0x303033)); g.setStroke(new BasicStroke(1f)); g.draw(new RoundRectangle2D.Double(x + .5, y + .5, w - 1, h - 1, 3, 3));
        });
    }
    static void frame(Face f, double x, double y, double w, double h, int col) {
        f.deco.add(g -> { g.setColor(C(col)); g.setStroke(new BasicStroke(1f)); g.draw(new RoundRectangle2D.Double(x + .5, y + .5, w - 1, h - 1, 5, 5)); });
    }
    static void screw(Face f, double x, double y) {
        f.deco.add(g -> { g.setColor(Color.BLACK); g.fill(new Ellipse2D.Double(x - 1, y - 1, 9, 9)); g.setPaint(rad(x + 3.5, y + 3.5, 3.5, .35, .3, S2, C(0x888888), C(0x222222))); g.fill(new Ellipse2D.Double(x, y, 7, 7)); });
    }
    static void jack(Face f, double x, double y, double d) {
        f.deco.add(g -> {
            double r = d / 2;
            g.setColor(Color.BLACK); g.fill(new Ellipse2D.Double(x - r - 1, y - r - 1, d + 2, d + 2));
            g.setPaint(new RadialGradientPaint(new Point2D.Double(x, y), (float) r, new float[] {0f, .28f, .30f, .42f, .44f, .70f, .72f, 1f}, new Color[] {C(0), C(0), C(0x6a6a6c), C(0x6a6a6c), C(0x1a1a1a), C(0x1a1a1a), C(0x555555), C(0x555555)}));
            g.fill(new Ellipse2D.Double(x - r, y - r, d, d));
        });
    }
    static void dot(Face f, double x, double y, BooleanSupplier on) {
        f.dyn.add(new Dyn(x - 9, y - 9, 18, 18, () -> on.getAsBoolean() ? 1 : 0, g -> {
            boolean o = on.getAsBoolean();
            if (o) glow(g, x, y, 8, 0xff3b2a);
            g.setColor(Color.BLACK); g.fill(new Ellipse2D.Double(x - 3.3, y - 3.3, 6.6, 6.6));
            g.setColor(C(o ? 0xff3b2a : 0x3a0c0c)); g.fill(new Ellipse2D.Double(x - 2.5, y - 2.5, 5, 5));
        }));
    }
    static final int[] SEG = {0x27d43c, 0x27d43c, 0x27d43c, 0x27d43c, 0x27d43c, 0x27d43c, 0x27d43c, 0x27d43c, 0x27d43c, 0xffa51f, 0xffa51f, 0xffa51f, 0xff2b2b, 0xff2b2b, 0xff2b2b};
    static void meter(Face f, double x, double y, App.Meter m) {
        f.dyn.add(new Dyn(x - 1, y - 1, 8, 182, () -> m.k, g -> {
            for (int j = 0; j < 15; j++) {
                g.setColor(j < m.k ? C(SEG[j]) : rgba(SEG[j], .17));
                g.fill(new Rectangle2D.Double(x, y + 180 - 12 * j - 9, 6, 9));
            }
        }));
    }

    /* ================= the rig ================= */
    final Face[] faces = {new Face(true), new Face(false), new Face(true)};
    double scale = 1; int ox;
    boolean built;
    private W cap; private Face capFace;

    Rig() {
        Set<String> fam = Set.of(java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
        for (String n : new String[] {"Arial", "Liberation Sans", "DejaVu Sans"}) if (fam.contains(n)) { sans = n; break; }
        for (String n : new String[] {"Courier New", "Liberation Mono", "DejaVu Sans Mono"}) if (fam.contains(n)) { mono = n; break; }
        setOpaque(true);
        setFocusable(false);
        MouseAdapter ma = new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { onPress(e); }
            @Override public void mouseDragged(MouseEvent e) { if (cap != null) { double[] p = local(e, capFace); cap.drag(p[0], p[1], e); tick(); } }
            @Override public void mouseReleased(MouseEvent e) { if (cap != null) { double[] p = local(e, capFace); cap.down = false; cap.release(p[0], p[1], e); cap = null; tick(); } }
            @Override public void mouseWheelMoved(MouseWheelEvent e) {
                Object[] h = find(e);
                if (h == null || Midi.learnMode) return;
                int sgn = (int) Math.signum(e.getPreciseWheelRotation());
                if (sgn != 0) ((W) h[1]).wheel(sgn, e);
                tick();
            }
        };
        addMouseListener(ma); addMouseMotionListener(ma); addMouseWheelListener(ma);
    }
    private double[] local(MouseEvent e, Face f) {
        int i = f == faces[0] ? 0 : f == faces[1] ? 1 : 2;
        return new double[] {(e.getX() - ox) / scale - i * (FW + GAP), e.getY() / scale};
    }
    /** {face, widget} under the mouse */
    private Object[] find(MouseEvent e) {
        if (!built) return null;
        for (Face f : faces) {
            double[] p = local(e, f);
            if (p[0] < 0 || p[0] > FW || p[1] < 0 || p[1] > FH) continue;
            for (int i = f.ws.size() - 1; i >= 0; i--) if (f.ws.get(i).hit(p[0], p[1])) return new Object[] {f, f.ws.get(i)};
        }
        return null;
    }
    private void onPress(MouseEvent e) {
        Object[] h = find(e);
        if (h == null || e.getButton() != MouseEvent.BUTTON1) return;
        Face f = (Face) h[0];
        W w = (W) h[1];
        if (w.key != null && Midi.pickLearn(w.key)) { all = true; tick(); return; }
        double[] p = local(e, f);
        if (e.getClickCount() == 2) App.safe(w::dbl, "dbl");
        cap = w; capFace = f; w.down = true;
        w.press(p[0], p[1], e);
        tick();
    }
    /** for the automated checks: centre of a control in component pixels (null = no such control) */
    java.awt.Point centreOf(String key) {
        for (int i = 0; i < 3; i++) for (W w : faces[i].ws) if (key.equals(w.key)) return new java.awt.Point(faceX(i) + (int) Math.round((w.x + w.w / 2) * scale), (int) Math.round((w.y + w.h / 2) * scale));
        return null;
    }
    @Override public Dimension getPreferredSize() { return new Dimension(TOTAL, FH); }
    static int heightFor(int width) { return (int) Math.round(FH * Math.min(1.6, width / (double) TOTAL)); }
    @Override public void setBounds(int x, int y, int w, int h) {
        super.setBounds(x, y, w, h);
        scale = Math.max(0.2, Math.min(1.6, Math.min(w / (double) TOTAL, h / (double) FH)));
        ox = (int) Math.round((w - TOTAL * scale) / 2);
    }
    /** left edge and width (pixels) of face i: the bars under the rig line up with the faces */
    int faceX(int i) { return ox + (int) Math.round(i * (FW + GAP) * scale); }
    int faceW() { return (int) Math.round(FW * scale); }

    @Override protected void paintComponent(Graphics g0) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setColor(C(0x060607)); g.fillRect(0, 0, getWidth(), getHeight());
        hints(g);
        if (!built) {
            text(g, "Подключение к звуковому движку…", getWidth() / 2.0, getHeight() / 2.0, F(16, Font.BOLD), DIM, 0);
            g.dispose();
            return;
        }
        double dev = g.getTransform().getScaleX(), ps = scale * dev;
        setCursor(Cursor.getPredefinedCursor(Midi.learnMode ? Cursor.CROSSHAIR_CURSOR : Cursor.DEFAULT_CURSOR));
        Set<String> mapped = Midi.learnMode ? Midi.mappedKeys() : null;
        Rectangle cb = g.getClipBounds();
        if (cb == null) cb = new Rectangle(0, 0, getWidth(), getHeight());
        long pt0 = System.nanoTime();
        boolean whole = cb.width > getWidth() / 2;
        for (int i = 0; i < 3; i++) {
            Face f = faces[i];
            if (!cb.intersects(faceX(i), 0, faceW(), (int) Math.ceil(FH * scale))) continue;
            if (f.bg == null || f.bgScale != ps) {
                f.bg = new BufferedImage((int) Math.ceil(FW * ps), (int) Math.ceil(FH * ps), BufferedImage.TYPE_INT_ARGB);
                f.bgScale = ps;
                Graphics2D b = f.bg.createGraphics();
                hints(b); b.scale(ps, ps);
                faceBase(b, f);
                for (Consumer<Graphics2D> d : f.deco) d.accept(b);
                b.dispose();
            }
            Graphics2D q = (Graphics2D) g.create();
            q.translate(faceX(i), 0);
            AffineTransform t = q.getTransform();
            q.scale(1 / dev, 1 / dev);
            q.drawImage(f.bg, 0, 0, null);
            q.setTransform(t);
            q.scale(scale, scale);
            q.clip(new Rectangle2D.Double(0, 0, FW, FH));
            // the clip in face units: parts outside of it are not painted at all
            Rectangle2D lc = new Rectangle2D.Double((cb.x - faceX(i)) / scale - 1, cb.y / scale - 1, cb.width / scale + 2, cb.height / scale + 2);
            for (Dyn d : f.dyn) if (lc.intersects(d.box[0], d.box[1], d.box[2], d.box[3])) d.p.accept(q);
            for (W w : f.ws) {
                double[] b = w.box();
                if (!lc.intersects(b[0], b[1], b[2], b[3])) continue;
                w.paint(q);
                if (w.key != null && w.key.equals(Midi.learnTarget)) { q.setColor(blink(500) ? HL : Color.WHITE); q.setStroke(new BasicStroke(1.6f)); q.draw(w.outline()); }
                else if (mapped != null && w.key != null && mapped.contains(w.key)) { q.setColor(rgba(0x35e04a, .8)); q.setStroke(new BasicStroke(.8f)); q.draw(w.outline()); }
            }
            q.dispose();
        }
        g.dispose();
        if (whole) { long dt = System.nanoTime() - pt0; fullNs = dt; nextAt = Math.max(nextAt, System.nanoTime() + Math.min(dt * 2, 250_000_000L)); }
    }
    long fullNs;
    /** set to paint the whole rig at the next tick */
    boolean all = true;
    private long learnClock;
    private void paintBox(int face, double[] b) {
        int x0 = faceX(face) + (int) Math.floor(b[0] * scale) - 1, y0 = (int) Math.floor(b[1] * scale) - 1;
        paintImmediately(x0, y0, (int) Math.ceil(b[2] * scale) + 3, (int) Math.ceil(b[3] * scale) + 3);
    }
    /**
     * Paints again only the controls and displays whose picture changed (called about 30 times a second and after every
     * mouse event). A full repaint of the rig costs many times more than these few small pieces.
     */
    void tick() {
        if (!built || !isShowing() || frozen) return;
        long t0 = System.nanoTime();
        if (t0 < nextAt) return;                    // slow graphics: the picture is refreshed less often, the controls stay responsive
        try { tick0(); }
        finally {
            long dt = System.nanoTime() - t0;
            perfNs += dt; perfN++; if (dt > perfMax) perfMax = dt;
            nextAt = System.nanoTime() + Math.min(dt * 2, 250_000_000L);          // painting may take at most a third of the time
        }
    }
    /** painting statistics (shown by the test port) and the earliest time of the next refresh */
    long perfNs, perfN, perfMax, nextAt;
    /** test port only: no refresh of the picture (checks of the sound under an emulator with very slow graphics) */
    boolean frozen;
    private void tick0() {
        if (Midi.learnMode || Midi.learnTarget != null) { long c = clock(8); if (c != learnClock) { learnClock = c; all = true; } }       // learn mode: outlines blink
        else if (learnClock != 0) { learnClock = 0; all = true; }
        for (int i = 0; i < 3; i++) {
            Face f = faces[i];
            for (Dyn d : f.dyn) { long v = d.sig.getAsLong(); if (v != d.last) { d.last = v; if (!all) paintBox(i, d.box); } }
            for (W w : f.ws) {
                long v = w.sig();
                if (w instanceof Jog jg) { long r = jg.ringSig(); if (r != jg.lastRing) { jg.lastRing = r; w.last = v; if (!all) paintBox(i, w.box()); continue; } if (v != w.last) { w.last = v; if (!all) paintBox(i, jg.centre()); } continue; }
                if (v != w.last) { w.last = v; if (!all) paintBox(i, w.box()); }
            }
        }
        if (all) { all = false; repaint(); }
    }
    static void hints(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
    }
    static void faceBase(Graphics2D g, Face f) {
        Shape s;
        if (f.cdj) {
            Path2D p = new Path2D.Double();
            p.moveTo(30, .5); p.lineTo(FW - 30, .5); p.quadTo(FW - .5, .5, FW - .5, 30); p.lineTo(FW - .5, FH - 16); p.quadTo(FW - .5, FH - .5, FW - 16, FH - .5);
            p.lineTo(16, FH - .5); p.quadTo(.5, FH - .5, .5, FH - 16); p.lineTo(.5, 30); p.quadTo(.5, .5, 30, .5); p.closePath();
            s = p;
            g.setPaint(new LinearGradientPaint(0, 0, 0, FH, new float[] {0f, .35f, 1f}, new Color[] {C(0x262628), C(0x1b1b1d), C(0x151516)}));
        } else {
            s = new RoundRectangle2D.Double(.5, .5, FW - 1, FH - 1, 10, 10);
            g.setPaint(new LinearGradientPaint(0, 0, 0, FH, new float[] {0f, .3f, 1f}, new Color[] {C(0x1c1c1d), C(0x131314), C(0x0f0f10)}));
        }
        g.fill(s);
        g.setColor(C(f.cdj ? 0x0b0b0b : 0x070707)); g.setStroke(new BasicStroke(4f)); Shape old = g.getClip(); g.clip(s); g.draw(s); g.setClip(old);
        g.setColor(C(f.cdj ? 0x444447 : 0x3a3a3c)); g.setStroke(new BasicStroke(1f)); g.draw(s);
    }

    /* ================= DJM-800 ================= */
    static final String[] MSCALE = {"OVER", "10", "7", "4", "2", "1", "0", "-1", "-2", "-3", "-5", "-7", "-10", "-15", "-24"};
    void buildDJM() {
        Face m = faces[1];
        for (int[] s : new int[][] {{6, 6}, {547, 6}, {6, 643}, {547, 643}}) screw(m, s[0], s[1]);
        lb(m, 252, 18, "Pioneer", "logo");
        lb(m, 510, 22, "PROFESSIONAL MIXER", "s4"); lb(m, 510, 38, "DJM-800", "s9 boxed"); lb(m, 522, 7, "POWER", "s4 dim");
        for (int x : new int[] {100, 176, 252, 328, 404, 462}) vline(m, x, 34, x == 100 || x >= 404 ? 616 : 526);
        hline(m, 100, 292, 362, 0x3b3b3d); hline(m, 100, 560, 304, 0x3b3b3d);
        String[][] inL = {{"CD/\nDIGITAL", "LINE"}, {"CD/\nDIGITAL", "PHONO"}, {"LINE/\nDIGITAL", "PHONO"}, {"LINE/\nDIGITAL", "PHONO"}};
        for (int ii = 0; ii < 4; ii++) {
            final int i = ii, n = i + 1;
            final double x0 = 100 + 76 * i, cx = x0 + 38, kx = cx + 9;
            final Strip d = App.STRIPS[i];
            lb(m, cx - 17, 45, inL[i][0], "s4"); lb(m, cx + 19, 45, inL[i][1], "s4"); new Switch(m, "in" + n, cx, 58, 2, 0, null, 26);
            meter(m, x0 + 8, 92, App.meters[i]);
            for (int j = 0; j < 15; j++) if (j % 2 == 0 || j == 14) lb(m, x0 + 17, 97 + j * 12, MSCALE[j], "s4 dim l");
            lb(m, kx, 78, "TRIM"); new Knob(m, "trim" + n, kx, 99, 24, "k-sm", .5, v -> App.smooth(d.trim.gain, Math.pow(v * 2, 1.6)));
            lb(m, kx, 124, "HI"); new Knob(m, "hi" + n, kx, 150, 34, "k-eq", .5, v -> App.smooth(d.eqHigh.gain, App.eqDb(v)));
            lb(m, kx, 180, "MID"); new Knob(m, "mid" + n, kx, 206, 34, "k-eq", .5, v -> App.smooth(d.eqMid.gain, App.eqDb(v)));
            lb(m, kx, 236, "LOW"); new Knob(m, "low" + n, kx, 262, 34, "k-eq", .5, v -> App.smooth(d.eqLow.gain, App.eqDb(v)));
            lb(m, x0 + 29, 172, "-26", "s4 dim"); lb(m, x0 + 66, 172, "+6", "s4 dim");
            lb(m, x0 + 69, 285, String.valueOf(n), "num");
            dot(m, x0 + 13, 304, () -> App.colorActive[i]);
            lb(m, cx, 302, "COLOR"); new Knob(m, "color" + n, cx, 327, 26, "k-blk", .5, v -> App.applyColor(d, v));
            lb(m, x0 + 13, 345, "LOW", "s4"); lb(m, x0 + 63, 345, "HI", "s4");
            btn(m, "cue", cx, 366, "CUE", e -> App.setCue(i, !App.cueOn[i]), "cue" + n).on(() -> App.cueOn[i]);
            plate(m, x0 + 8, 382, 60, 142, false);
            String[] fl = {"10", "8", "6", "4", "2", "0"};
            for (int j = 0; j < 6; j++) lb(m, x0 + 38 + 22, 399 + j * 21.4, fl[j], "s4 dim");
            new Slider(m, "fader" + n, cx - 24, 386, 48, 134, true, 18, true, i < 2 ? .8 : 0, 0, "chf", v -> App.setFader(i, v));
            new Switch(m, "assign" + n, cx, 538, 3, App.assign[i], v -> { App.assign[i] = v; App.updateXf(); }, 34);
            lb(m, cx - 15, 549, "A", "s5"); lb(m, cx, 549, "THRU", "s4"); lb(m, cx + 15, 549, "B", "s5");
        }
        lb(m, 252, 567, "CROSS FADER ASSIGN", "s5");
        plate(m, 150, 578, 204, 66, false);
        lb(m, 168, 611, "‹A", "s9"); lb(m, 336, 611, "B›", "s9");
        new Slider(m, "xf", 184, 588, 136, 46, false, 15, false, .5, 0, "xf", v -> App.updateXf());
        /* ---- mic / left ---- */
        lb(m, 50, 20, "MIC", "s8"); hline(m, 6, 28, 88, 0x3b3b3d); lb(m, 26, 37, "MIC 1", "s5"); lb(m, 74, 37, "MIC 2", "s5");
        jack(m, 26, 66, 34); jack(m, 74, 66, 20);
        new Knob(m, "mic1", 34, 112, 22, "k-sm", .6, v -> App.smooth(App.micIn.gain, v * v * 2.2)); lb(m, 52, 112, "MIC 1\nLEVEL", "s4 l");
        new Knob(m, "mic2", 34, 146, 22, "k-sm", 0, null); lb(m, 52, 146, "MIC 2\nLEVEL", "s4 l");
        new Knob(m, "micHi", 38, 186, 20, "k-sm", .5, v -> App.smooth(App.micHi.gain, (v - .5) * 24)); lb(m, 56, 186, "HI", "s4 l");
        new Knob(m, "micLow", 38, 220, 20, "k-sm", .5, v -> App.smooth(App.micLo.gain, (v - .5) * 24)); lb(m, 56, 220, "LOW", "s4 l"); lb(m, 80, 203, "EQ", "s5");
        m.deco.add(g -> { g.setColor(C(0x9a9a9a)); g.setStroke(new BasicStroke(1f)); Path2D p = new Path2D.Double(); p.moveTo(68, 184.5); p.lineTo(72.5, 184.5); p.lineTo(72.5, 221.5); p.lineTo(68, 221.5); g.draw(p); });
        lb(m, 38, 246, "MIC", "s5"); dot(m, 82, 254, () -> App.micMode > 0);
        new Switch(m, "micSw", 40, 260, 3, 0, App::setMic, 40); lb(m, 22, 272, "OFF", "s4"); lb(m, 40, 272, "ON", "s4"); lb(m, 60, 275, "TALK\nOVER", "s4");
        plate(m, 5, 288, 90, 72, true);
        lb(m, 50, 324, "SOUND COLOR FX", "s5");
        Object[][] cf = {{"harmonic", "HARMONIC", 30, 302}, {"sweep", "SWEEP", 70, 302}, {"crush", "CRUSH", 30, 346}, {"filter", "FILTER", 70, 346}};
        for (Object[] c : cf) {
            String id = (String) c[0];
            btn(m, "cfx", (Integer) c[2], (Integer) c[3], (String) c[1], e -> App.setColorMode(id), "color_" + id).on(() -> id.equals(App.colorMode));
        }
        plate(m, 5, 366, 90, 38, true); lb(m, 50, 376, "FADER START", "s5");
        for (int ii = 0; ii < 4; ii++) {
            final int i = ii;
            btn(m, "fs", 20 + i * 20, 392, String.valueOf(i + 1), e -> { App.fs[i] = !App.fs[i]; App.log("Fader Start CH" + (i + 1) + ": " + (App.fs[i] ? "ON" : "OFF")); }, "fs" + (i + 1)).on(() -> App.fs[i]);
        }
        hline(m, 6, 412, 88, 0x3b3b3d); lb(m, 50, 420, "HEADPHONES", "s5");
        lb(m, 34, 432, "MONO SPLIT", "s4"); lb(m, 72, 432, "STEREO", "s4"); new Switch(m, "hpMode", 50, 443, 2, 1, null, 30);
        lb(m, 46, 460, "MIXING", "s5"); new Knob(m, "hpMix", 46, 484, 26, "k-sm", .5, v -> { App.smooth(App.hpCue.gain, Math.cos(v * Math.PI / 2)); App.smooth(App.hpMaster.gain, Math.sin(v * Math.PI / 2)); });
        lb(m, 24, 505, "CUE", "s4"); lb(m, 70, 505, "MASTER", "s4");
        lb(m, 46, 520, "LEVEL", "s5"); new Knob(m, "hpLevel", 46, 544, 26, "k-sm", .6, v -> App.smooth(App.hpLevel.gain, v * v * 2)); lb(m, 30, 565, "-∞", "s4"); lb(m, 62, 565, "0", "s4");
        lb(m, 46, 590, "PHONES", "s5"); jack(m, 46, 616, 26);
        /* ---- master ---- */
        lb(m, 433, 42, "MASTER\nLEVEL", "s5"); new Knob(m, "master", 433, 68, 24, "k-sm", .7, v -> App.smooth(App.master.gain, Math.pow(v / 0.7, 2) * 0.85));
        meter(m, 414, 92, App.mL); meter(m, 446, 92, App.mR); lb(m, 417, 280, "L", "s4"); lb(m, 449, 280, "R", "s4");
        for (int j = 0; j < 15; j++) lb(m, 433, 97 + j * 12, MSCALE[j], "s4 dim");
        lb(m, 433, 280, "dB", "s4 dim");
        lb(m, 433, 301, "BALANCE", "s5"); new Knob(m, "balance", 433, 326, 24, "k-sm", .5, v -> App.smooth(App.bal.pan, (v - .5) * 2)); lb(m, 416, 345, "L", "s4"); lb(m, 450, 345, "R", "s4");
        btn(m, "cue", 433, 366, "CUE", e -> { App.mcue = !App.mcue; App.smooth(App.masterCue.gain, App.mcue ? 1 : 0); }, "cueMaster").on(() -> App.mcue).size(40, 17);
        lb(m, 420, 392, "MONO", "s4"); lb(m, 447, 392, "STEREO", "s4"); new Switch(m, "mono", 433, 403, 2, 1, null, 30);
        hline(m, 404, 420, 58, 0x3b3b3d); lb(m, 433, 432, "BOOTH MONITOR", "s4"); new Knob(m, "booth", 433, 458, 24, "k-sm", .5, null);
        hline(m, 404, 486, 58, 0x3b3b3d); lb(m, 433, 496, "CH FADER", "s5");
        new Switch(m, "chCurve", 433, 510, 3, 1, v -> { App.chCurve = v; for (int i = 0; i < 4; i++) { Ctl c = App.ctl.get("fader" + (i + 1)); if (c != null) App.setFader(i, c.v); } }, 34);
        curves(m, 433, 522, 0);
        lb(m, 433, 548, "CROSS FADER", "s5"); new Switch(m, "xfCurve", 433, 562, 3, 1, v -> { App.xfCurve = v; App.updateXf(); }, 34);
        curves(m, 433, 574, 1);
        /* ---- master limiter (new in version 12): after MASTER LEVEL and BALANCE, before the outputs and the recording ---- */
        hline(m, 404, 586, 58, 0x3b3b3d); lb(m, 433, 595, "MASTER LIMITER", "s4");
        btn(m, "lim", 433, 610, "", e -> { App.setLimiter(!App.limOn); Dev.save(); Dev.devUi(); App.log("Master Limiter: " + (App.limOn ? "ON (потолок " + App.f1(App.limDb) + " dBFS)" : "OFF")); }, "limiter").on(() -> App.limOn);
        lb(m, 413, 627, "GR", "s4 dim");
        final double[] grTh = {0.3, 1, 2, 3, 4.5, 6, 9, 12};
        m.ws.add(new W() {                                                 // lamp text and gain-reduction bar: painted above the button
            { x = 408; y = 600; w = 50; h = 44; }
            @Override boolean hit(double px, double py) { return false; }
            @Override long sig() { return (App.limOn ? 1 : 0) + 2 * Math.round(App.limGr * 10); }
            @Override double[] box() { return new double[] {x, y, w, h}; }
            @Override void paint(Graphics2D g) {
                text(g, App.limOn ? "ON" : "OFF", 433, 610, F(6, Font.BOLD), App.limOn ? C(0x06200a) : C(0x8a8a8a), 0);
                for (int j = 0; j < 8; j++) {
                    boolean lit = App.limOn && App.limGr >= grTh[j];
                    int col = j < 3 ? 0x27d43c : j < 6 ? 0xffa51f : 0xff2b2b;
                    g.setColor(lit ? C(col) : rgba(col, .17));
                    g.fill(new Rectangle2D.Double(419 + j * 4.6, 624, 3.6, 6));
                }
                text(g, App.limOn ? (App.limGr >= 0.05 ? "-" + App.f1(App.limGr) + " dB" : "0.0 dB") : "bypass", 433, 639, F(4.8, Font.BOLD), App.limOn && App.limGr >= 0.3 ? HL : DIM, 0);
            }
        });
        /* ---- beat effects ---- */
        m.deco.add(g -> {
            g.setColor(Color.BLACK); g.fill(new RoundRectangle2D.Double(466, 56, 90, 162, 8, 8));
            g.setPaint(new LinearGradientPaint(468, 58, 520, 150, new float[] {0f, .4f, 1f}, new Color[] {C(0x0a0c12), C(0), C(0)}));
            g.fill(new RoundRectangle2D.Double(468, 58, 86, 158, 6, 6));
            g.setColor(C(0x4a5a78)); g.setStroke(new BasicStroke(1f)); g.draw(new RoundRectangle2D.Double(468.5, 58.5, 85, 157, 6, 6));
            boxedTxt(g, "EFFECT SELECT", 474, 67, 5, C(0x9fb6e6));
            boxedTxt(g, "CH. SELECT", 474, 96, 5, C(0x9fb6e6));
        });
        m.dyn.add(new Dyn(470, 60, 82, 154, () -> clock(15), this::fxDisplay));
        lb(m, 510, 232, "BEAT", "s5"); btn(m, "beat", 486, 232, "", e -> App.fxBeatStep(-1), "fxBeatDn").ic("left"); btn(m, "beat", 534, 232, "", e -> App.fxBeatStep(1), "fxBeatUp").ic("right");
        lb(m, 482, 252, "AUTO/TAP", "s4"); lb(m, 538, 252, "MIDI\nSTART/STOP", "s4");
        btn(m, "rb", 482, 266, "", e -> { App.fxAuto = !App.fxAuto; App.fxRetime(); }, "fxAuto").d(11);
        btn(m, "rb", 538, 268, "", e -> Midi.startStop(), "midiStart").d(11);
        btn(m, "tap", 510, 294, "TAP", e -> App.fxTap(), "fxTap");
        btn(m, "cue", 510, 332, "CUE", e -> App.fxCue = !App.fxCue, "fxCue").on(() -> App.fxCue).size(32, 14);
        hline(m, 462, 347, 98, 0x3b3b3d); lb(m, 510, 356, "BEAT EFFECTS", "s5");
        String[] fxNames = new String[App.FX_LIST.length];
        for (int i = 0; i < fxNames.length; i++) fxNames[i] = App.FX_LIST[i][0];
        new Selector(m, "fxSel", 510, 409, 24, fxNames, 0, -150, 150, 22, 39, i -> { App.fxType = i; App.applyFx(); });
        new Selector(m, "fxChSel", 510, 472, 22, App.FX_CH, 0, -125, 125, 22, 23, i -> { App.fxCh = i; App.applyFx(); });
        lb(m, 510, 502, "TIME", "s5"); new Knob(m, "fxTime", 510, 522, 24, "k-blk", .5, v -> { App.fxTimeMul = Math.pow(2, (v - .5) * 2); App.fxRetime(); });
        lb(m, 510, 546, "LEVEL/DEPTH", "s5"); new Knob(m, "fxDepth", 510, 566, 24, "k-sm", .6, v -> { App.fxDepthV = v; App.fxDepth(); }); lb(m, 490, 584, "MIN", "s4"); lb(m, 530, 584, "MAX", "s4");
        lb(m, 510, 598, "ON/OFF", "s5");
        btn(m, "fxon", 510, 624, "", e -> { App.fxOn = !App.fxOn; App.applyFx(); App.log("Beat FX " + (App.fxOn ? "ON" : "OFF") + ": " + App.FX_LIST[App.fxType][0] + " → " + App.FX_CH[App.fxCh]); }, "fxOn").on(() -> App.fxOn);
    }
    /** little drawings of the fader curves under the CH FADER / CROSS FADER switches */
    private static void curves(Face m, double cx, double y, int kind) {
        m.deco.add(g -> {
            g.setColor(DIM); g.setStroke(new BasicStroke(.7f));
            for (int k = -1; k <= 1; k++) {
                double x = cx + k * 11 - 3.5, b = y + 2.5, t = y - 2.5;
                Path2D p = new Path2D.Double();
                if (kind == 0) { p.moveTo(x, b); if (k < 0) p.quadTo(x + 6, b, x + 7, t); else if (k == 0) p.quadTo(x + 4.5, b - 1, x + 7, t); else p.lineTo(x + 7, t); }
                else if (k < 0) { p.moveTo(x, t); p.lineTo(x + 1, t); p.lineTo(x + 1.2, b); p.moveTo(x + 7, t); p.lineTo(x + 6, t); p.lineTo(x + 5.8, b); }
                else if (k == 0) { p.moveTo(x, t); p.lineTo(x + 7, b); p.moveTo(x, b); p.lineTo(x + 7, t); }
                else { p.moveTo(x, b); p.quadTo(x + 3.5, t - 4, x + 7, b); }
                g.draw(p);
            }
        });
    }
    private static void boxedTxt(Graphics2D g, String s, double x, double y, double size, Color c) {
        Font f = F(size, Font.BOLD);
        double w = textW(g, s, f) + 6;
        g.setColor(c); g.setStroke(new BasicStroke(.6f)); g.draw(new RoundRectangle2D.Double(x, y - size * .75, w, size * 1.5, 3, 3));
        text(g, s, x + 3, y, f, c, -1);
    }
    private void fxDisplay(Graphics2D g) {
        Shape old = g.getClip();
        g.clip(new Rectangle2D.Double(470, 60, 82, 154));
        text(g, App.FX_LIST[App.fxType][0], 474, 81, FM(13.5), Color.WHITE, -1);
        String[][] rows = {{"1", "2", "3", "4"}, {"MIC", "A", "B", "MST"}};
        int r0 = App.fxCh / 4, i0 = App.fxCh % 4;
        for (int r = 0; r < 2; r++) for (int i = 0; i < 4; i++) {
            double x = 474 + i * 19, y = 104 + r * 11.5;
            if (r0 == r && i0 == i) { g.setColor(rgba(0xff3b2a, .3)); g.fill(new RoundRectangle2D.Double(x - 1, y - 1, 19, 11, 3, 3)); g.setColor(C(0xff3b2a)); g.setStroke(new BasicStroke(.9f)); g.draw(new RoundRectangle2D.Double(x, y, 17, 9, 2, 2)); }
            text(g, rows[r][i], x + 8.5, y + 4.6, F(6.5, Font.BOLD), Color.WHITE, 0);
        }
        double bpm = App.fxBpmNow();
        text(g, App.fxAuto ? "AUTO" : "TAP", 474, 138, F(5, Font.BOLD), C(0xff4a3a), -1);
        text(g, "BPM", 548, 140, F(5.5, Font.BOLD), C(0xdddddd), 1);
        text(g, bpm < 100 ? App.f1(bpm) : String.valueOf(Math.round(bpm)), 535, 137, FM(17), Color.WHITE, 1);
        text(g, "ms", 548, 159, F(5.5, Font.BOLD), C(0xdddddd), 1);
        text(g, String.valueOf(Math.round(App.fxTimeSec() * 1000)), 538, 156, FM(17), Color.WHITE, 1);
        for (int i = 0; i < 7; i++) {
            boolean o = i == App.fxBeat;
            if (o) glow(g, 474 + i * 11.1 + 4.5, 175.5, 9, 0xff3b2a);
            g.setColor(C(o ? 0xff3b2a : 0x2a2a2a)); g.fill(new Rectangle2D.Double(474 + i * 11.1, 173, 9, 5));
        }
        text(g, App.BEAT_L[App.fxBeat] + " BEAT", 511, 185, F(5, Font.BOLD), C(0xbbbbbb), 0);
        text(g, App.fxOn ? "FX ON" : "FX OFF", 511, 200, F(5, Font.BOLD), App.fxOn ? HL : C(0x555555), 0);
        g.setClip(old);
    }

    /* ================= CDJ-1000MK3 ================= */
    static final double JX = 280, JY = 340, JR = 190;
    /** jog wheel: mouse, mouse wheel, MIDI (turn / touch) */
    final class Jog extends W {
        final Deck d; boolean jd, jHeld; double la, lt, jt; String mode = ""; Timer jtm;
        Jog(Face f, Deck d) {
            this.d = d; key = "jog" + d.id; x = 90; y = 150; w = 380; h = 380; round = true;
            f.ws.add(this);
            App.regJog(key, this, this::turn);
            App.regHold("jogTouch" + d.id, null, () -> {
                jHeld = true; stopTm();
                if (d.buffer != null && d.vinyl && !jd) { d.scratchOn = true; d.scratchVel = 0; d.scratchLast = EN.nowMs(); d.touch = true; }
            }, () -> { jHeld = false; jogRelease(); });
        }
        void stopTm() { if (jtm != null) { jtm.stop(); jtm = null; } }
        void jogRelease() {
            if (jd || jHeld) return;
            d.touch = false;
            if (d.scratchOn) { d.scratchOn = false; d.scratchVel = 0; if (d.playing && d.vinyl && d.startT > 0.03) d.env = 0; App.resync(d); }
        }
        void turn(double fr) {
            if (d.buffer == null || jd) return;
            double now = EN.nowMs(), ang = fr * 2 * Math.PI, dtm = App.clamp((now - jt) / 1000, 0.004, 0.06);
            jt = now;
            d.jogAngle += ang;
            double vel = App.clamp(ang / dtm / 3.49, -6, 6);
            if ((d.vinyl && jHeld) || !d.playing) {
                if (!d.scratchOn) { d.scratchOn = true; d.scratchVel = 0; }
                d.touch = true; d.scratchVel = d.scratchVel * 0.5 + vel * 0.5; d.scratchLast = now;
                stopTm();
                if (!jHeld) jtm = EN.later(140, this::jogRelease);
            } else App.jogBend(d, vel);
        }
        @Override void press(double px, double py, MouseEvent e) {
            if (d.buffer == null) return;
            double rn = Math.hypot(px - JX, py - JY) / JR;
            jd = true; la = Math.atan2(py - JY, px - JX); lt = EN.nowMs();
            mode = ((d.vinyl && rn < 0.8) || !d.playing) ? "scratch" : "bend";
            if (mode.equals("scratch")) { d.scratchOn = true; d.scratchVel = 0; d.scratchLast = lt; d.touch = rn < 0.8; }
        }
        @Override void drag(double px, double py, MouseEvent e) {
            if (!jd) return;
            double a = Math.atan2(py - JY, px - JX), dl = a - la;
            if (dl > Math.PI) dl -= 2 * Math.PI;
            if (dl < -Math.PI) dl += 2 * Math.PI;
            la = a;
            double now = EN.nowMs(), dtm = Math.max(0.004, (now - lt) / 1000);
            lt = now; d.jogAngle += dl;
            double vel = App.clamp(dl / dtm / 3.49, -6, 6);
            if (mode.equals("scratch")) { d.scratchVel = d.scratchVel * 0.45 + vel * 0.55; d.scratchLast = now; }
            else App.jogBend(d, vel);
        }
        @Override void release(double px, double py, MouseEvent e) {
            if (!jd) return;
            jd = false; d.touch = false;
            if (mode.equals("scratch")) { d.scratchOn = false; d.scratchVel = 0; if (d.playing && d.vinyl && d.startT > 0.03) d.env = 0; App.resync(d); }
        }
        @Override void wheel(int sign, MouseEvent e) {
            if (d.buffer == null) return;
            int k = -sign;
            d.jogAngle += k * 0.12;
            if (d.playing) { d.bend = App.clamp(k * 2 * d.jogSens, -0.6, 0.6); d.bendLast = EN.nowMs(); } else App.seek(d, d.pos + k * 0.05);   // one notch = the wheel at 2 units of speed, without acceleration
        }
        long lastRing = Long.MIN_VALUE;
        /** the centre display (position marker): changes all the time while the deck runs */
        @Override long sig() {
            double tp = 2 * Math.PI, ang = (d.pos * (100.0 / 3) / 60 * tp) % tp, cueAng = (d.cue * (100.0 / 3) / 60 * tp) % tp;
            return Math.round(ang * 240 / tp) | (Math.round(cueAng * 240 / tp) << 10) | (d.touch || d.scratchOn ? 1L << 20 : 0) | (d.vinyl ? 1L << 21 : 0) | (d.buffer != null ? 1L << 22 : 0);
        }
        /** the outer ring with the finger dimples: turns only when the user turns the jog */
        long ringSig() { return Math.round(d.jogAngle * 300); }
        @Override double[] box() { return new double[] {x - 2, y - 2, w + 4, h + 4}; }
        double[] centre() { return new double[] {JX - 77, JY - 77, 154, 154}; }
        @Override void paint(Graphics2D g) {
            Rectangle2D clip = g.getClip() == null ? new Rectangle2D.Double(0, 0, FW, FH) : g.getClip().getBounds2D();
            boolean onlyCentre = new Rectangle2D.Double(JX - 78, JY - 78, 156, 156).contains(clip);
            /* rotating outer ring: finger dimples */
            for (int i = 0; i < 24 && !onlyCentre; i++) {
                double a = d.jogAngle + Math.toRadians(i * 15), sx = JX + Math.sin(a) * 171, sy = JY - Math.cos(a) * 171;
                if (!clip.intersects(sx - 17, sy - 17, 34, 34)) continue;
                g.setPaint(rad(sx, sy, 15.5, .42, .36, S3, C(0x060606), C(0x19191b), C(0x303033)));
                g.fill(new Ellipse2D.Double(sx - 15.5, sy - 15.5, 31, 31));
                double b = a + Math.toRadians(7.5), tx = JX + Math.sin(b) * 180, ty = JY - Math.cos(b) * 180;
                g.setColor(C(0x050505)); g.fill(new Ellipse2D.Double(tx - 3, ty - 3, 6, 6));
            }
            /* centre display (drawn in a 296-unit space, shown at half size) */
            if (!clip.intersects(JX - 76, JY - 76, 152, 152)) return;
            AffineTransform t = g.getTransform();
            g.translate(JX - 74, JY - 74); g.scale(.5, .5);
            final double c = 148;
            boolean has = d.buffer != null;
            g.setColor(C(0x030304)); g.fill(new Ellipse2D.Double(0, 0, 296, 296));
            double ang = (d.pos * (100.0 / 3) / 60 * 2 * Math.PI) % (2 * Math.PI), cueAng = (d.cue * (100.0 / 3) / 60 * 2 * Math.PI) % (2 * Math.PI);
            g.setStroke(new BasicStroke(2.2f));
            final int NN = 120;
            for (int i = 0; i < NN; i++) {
                double rel = i / (double) NN, a = ang - rel * 2 * Math.PI - Math.PI / 2;
                boolean lit = has && rel < 0.78;
                g.setColor(lit ? rgba(0xffffff, 0.95 - rel * 0.45) : rgba(0xffffff, .07));
                g.draw(new Line2D.Double(c + Math.cos(a) * 84, c + Math.sin(a) * 84, c + Math.cos(a) * 128, c + Math.sin(a) * 128));
            }
            if (has) { double a = cueAng - Math.PI / 2; g.setColor(C(0xff2a2a)); g.setStroke(new BasicStroke(5f)); g.draw(new Line2D.Double(c + Math.cos(a) * 120, c + Math.sin(a) * 120, c + Math.cos(a) * 136, c + Math.sin(a) * 136)); }
            g.setColor(d.touch || d.scratchOn ? Color.WHITE : C(0x55607a)); g.setStroke(new BasicStroke(3f)); g.draw(new Ellipse2D.Double(c - 62, c - 62, 124, 124));
            g.setColor(C(0xcfd6ee)); g.setStroke(new BasicStroke(5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {10f, 7f}, 0f)); g.draw(new Ellipse2D.Double(c - 50, c - 50, 100, 100));
            g.setColor(d.vinyl ? C(0x2f6fe0) : C(0x3a3a3e)); g.fill(new Ellipse2D.Double(c - 38, c - 38, 76, 76));
            text(g, d.vinyl ? "Vinyl" : "CDJ", c, c + 1, F(22, Font.BOLD | Font.ITALIC), Color.WHITE, 0);
            g.setTransform(t);
        }
    }
    /** fixed part of the jog: ring, silver rim, platter */
    private static void jogBase(Graphics2D g) {
        final double cx = JX, cy = JY;
        g.setColor(rgba(0, .7)); g.fill(new Ellipse2D.Double(cx - 196, cy - 190, 392, 392));
        g.setColor(C(0x2c2c2e)); g.fill(new Ellipse2D.Double(cx - 194, cy - 194, 388, 388));
        g.setColor(C(0x050505)); g.fill(new Ellipse2D.Double(cx - 192, cy - 192, 384, 384));
        g.setPaint(new RadialGradientPaint(new Point2D.Double(cx, cy), 190f, new float[] {0f, .76f, .80f, .92f, 1f}, new Color[] {C(0x111111), C(0x111111), C(0x232325), C(0x1a1a1c), C(0x0c0c0d)}));
        g.fill(new Ellipse2D.Double(cx - 190, cy - 190, 380, 380));
        g.setColor(rgba(0, .6)); g.fill(new Ellipse2D.Double(cx - 157, cy - 157, 314, 314));
        conic(g, cx, cy, 154, 30, new float[] {0f, .12f, .25f, .38f, .50f, .62f, .75f, .88f, 1f}, new int[] {0xf4f4f6, 0x8a8c90, 0xe9e9eb, 0x77797d, 0xf4f4f6, 0x8a8c90, 0xe9e9eb, 0x77797d, 0xf4f4f6});
        conic(g, cx, cy, 150, 20, new float[] {0f, .09f, .22f, .46f, .58f, .72f, 1f}, new int[] {0x1b1b1d, 0x3a3a3e, 0x19191b, 0x19191b, 0x38383c, 0x19191b, 0x1b1b1d});
        g.setPaint(new RadialGradientPaint(new Point2D.Double(cx, cy), 150f, new float[] {0f, .8f, 1f}, new Color[] {rgba(0, 0), rgba(0, .12), rgba(0, .6)}));
        g.fill(new Ellipse2D.Double(cx - 150, cy - 150, 300, 300));
        g.setColor(rgba(0xffffff, .035)); g.setStroke(new BasicStroke(1f));
        for (double r = 78; r < 150; r += 3) g.draw(new Ellipse2D.Double(cx - r, cy - r, 2 * r, 2 * r));
        g.setColor(C(0x2a2a2c)); g.fill(new Ellipse2D.Double(cx - 77, cy - 77, 154, 154));
        g.setColor(C(0x050505)); g.fill(new Ellipse2D.Double(cx - 76, cy - 76, 152, 152));
    }
    /** conic gradient (as in CSS: angle 0 = up, clockwise), drawn as thin wedges */
    private static void conic(Graphics2D g, double cx, double cy, double r, double fromDeg, float[] st, int[] col) {
        final int N = 360;
        for (int i = 0; i < N; i++) {
            double p = i / (double) N;
            int k = 0;
            while (k < st.length - 2 && p > st[k + 1]) k++;
            double q = App.clamp01((p - st[k]) / (st[k + 1] - st[k]));
            int a = col[k], b = col[k + 1];
            int rr = (int) Math.round(((a >> 16) & 255) * (1 - q) + ((b >> 16) & 255) * q), gg = (int) Math.round(((a >> 8) & 255) * (1 - q) + ((b >> 8) & 255) * q), bb = (int) Math.round((a & 255) * (1 - q) + (b & 255) * q);
            g.setColor(new Color(rr, gg, bb));
            g.fill(new Arc2D.Double(cx - r, cy - r, 2 * r, 2 * r, 90 - fromDeg - p * 360 - 1.3, 1.3, Arc2D.PIE));
        }
    }

    void buildCDJ(int fi, Deck d) {
        final Face f = faces[fi];
        final String id = d.id;
        /* display panel */
        f.deco.add(g -> {
            double[][] pt = {{0, 0}, {1, 0}, {1, .64}, {.84, 1}, {.16, 1}, {0, .64}};
            Path2D o = new Path2D.Double(), in = new Path2D.Double();
            for (int i = 0; i < 6; i++) { double x = 77 + pt[i][0] * 406, y = 23 + pt[i][1] * 192; if (i == 0) o.moveTo(x, y); else o.lineTo(x, y); }
            o.closePath();
            for (int i = 0; i < 6; i++) { double x = 78 + pt[i][0] * 404, y = 24 + pt[i][1] * 190; if (i == 0) in.moveTo(x, y); else in.lineTo(x, y); }
            in.closePath();
            g.setColor(C(0x4a4a4c)); g.fill(o);
            g.setPaint(new GradientPaint(0, 24, C(0x0e0e0f), 0, 214, C(0x050505))); g.fill(in);
        });
        /* jog first: the buttons that were added later lie above it (the same order as in the HTML panel) */
        f.deco.add(Rig::jogBase);
        new Jog(f, d);
        lb(f, 238, 12, "POWER — OFF / ON", "s4 dim");
        f.deco.add(g -> { Font a = F(6, Font.BOLD), b = F(13, Font.BOLD); double wa = textW(g, "COMPACT DISC PLAYER", a), wb = textW(g, "CDJ-1000MK3", b), x = 378 - (wa + 5 + wb) / 2; text(g, "COMPACT DISC PLAYER", x, 15, a, SILK, -1); text(g, "CDJ-1000MK3", x + wa + 5, 14, b, SILK, -1); });
        lb(f, 520, 11, "UNLOCK · LOCK", "s4"); new Switch(f, "lock" + id, 520, 25, 2, 0, null, 26); lb(f, 538, 44, "EJECT", "s5");
        btn(f, "rb", 520, 72, "", e -> { if (d.playing) { App.log("Deck " + id + ": остановите воспроизведение перед EJECT"); return; } App.unload(d); }, "eject" + id).d(32).ic("eject");
        /* hot cue */
        lb(f, 39, 20, "HOT CUE", "s8"); frame(f, 19, 30, 40, 182, 0x9a9a9a);
        String[] abc = {"A", "B", "C"};
        for (int ii = 0; ii < 3; ii++) {
            final int i = ii;
            Btn b = btn(f, "hot", 39, 52 + i * 46, abc[i], e -> {
                if (d.buffer == null) return;
                if (d.recMode || (e != null && e.isShiftDown())) { d.hot[i] = d.pos; App.log("Deck " + id + " HOT CUE " + abc[i] + " = " + App.f2(d.pos) + "s"); }
                else if (!Double.isNaN(d.hot[i])) { App.seek(d, d.hot[i]); App.play(d); }
                else App.log("HOT CUE " + abc[i] + " пуст — включите REC MODE и нажмите " + abc[i]);
            }, "hot" + id + abc[i]);
            b.on = () -> !d.recMode && !Double.isNaN(d.hot[i]); b.rec = () -> d.recMode;
        }
        lb(f, 39, 178, "REC MODE", "s5"); btn(f, "sq", 39, 195, "", e -> d.recMode = !d.recMode, "recMode" + id).on(() -> d.recMode).size(22, 20);
        /* display + panel buttons */
        lb(f, 108, 36, "TIME MODE\n/AUTO CUE", "s4"); btn(f, "rb", 108, 53, "", e -> d.timeRemain = !d.timeRemain, "timeMode" + id).d(11);
        lb(f, 108, 71, "TEXT MODE", "s4"); btn(f, "rb", 108, 84, "", e -> d.textMode = !d.textMode, "textMode" + id).d(11);
        f.deco.add(g -> { g.setColor(Color.BLACK); g.fill(new RoundRectangle2D.Double(140, 36, 272, 64, 4, 4)); g.setColor(C(0x1c1c1e)); g.setStroke(new BasicStroke(1f)); g.draw(new RoundRectangle2D.Double(140.5, 36.5, 271, 63, 4, 4)); });
        f.dyn.add(new Dyn(140, 36, 272, 64, () -> clock(d.playing || d.scan != 0 || d.scratchOn ? 25 : 6), g -> vfd(g, d)));
        W vw = new W() {
            @Override void paint(Graphics2D g) { }
            @Override void press(double px, double py, MouseEvent e) { if (d.buffer != null) App.seek(d, App.clamp01((px - x) / w) * d.buffer.duration); }
        };
        vw.x = 181; vw.y = 75; vw.w = 158; vw.h = 22; f.ws.add(vw);
        lb(f, 450, 31, "CUE/LOOP", "s4 boxed"); lb(f, 450, 42, "MEMORY", "s4");
        btn(f, "rb", 450, 55, "", e -> { if (d.buffer == null) return; d.mem.add(d.pos); java.util.Collections.sort(d.mem); App.log("Deck " + id + " MEMORY cue " + App.f2(d.pos) + "s (" + d.mem.size() + ")"); }, "memory" + id).d(11);
        lb(f, 450, 73, "DELETE", "s4");
        btn(f, "rb", 450, 86, "", e -> {
            if (d.mem.isEmpty()) return;
            int bi = 0; double bd = 1e9;
            for (int i = 0; i < d.mem.size(); i++) { double q = Math.abs(d.mem.get(i) - d.pos); if (q < bd) { bd = q; bi = i; } }
            d.mem.remove(bi); App.log("Deck " + id + " memory cue удалён");
        }, "delete" + id).d(11);
        lb(f, 108, 105, "REALTIME CUE\nIN", "s4");
        Btn bin = btn(f, "amb", 108, 130, "", e -> App.loopInSet(d), "loopIn" + id); bin.blinkOn = () -> d.loopOn; bin.off = () -> d.buffer == null;
        lb(f, 170, 109, "OUT", "s5");
        Btn bout = btn(f, "amb", 170, 130, "", e -> App.loopOutSet(d), "loopOut" + id); bout.blinkOn = () -> d.loopOn; bout.off = () -> d.buffer == null || Double.isNaN(d.loopIn);
        hline(f, 124, 130, 30, 0xaaaaaa); hline(f, 186, 130, 14, 0xaaaaaa); lb(f, 213, 130, "LOOP", "s5"); hline(f, 226, 130, 16, 0xaaaaaa);
        lb(f, 258, 109, "RELOOP/EXIT", "s5"); btn(f, "rb", 258, 130, "", e -> App.reloop(d), "reloop" + id).d(22).led('o').on(() -> d.loopOn || (!Double.isNaN(d.loopIn) && !Double.isNaN(d.loopOut)));
        lb(f, 108, 152, "IN ADJUST", "s4 boxed"); lb(f, 170, 152, "OUT ADJUST", "s4 boxed");
        lb(f, 344, 113, "MP3 FOLDER SEARCH", "s4");
        btn(f, "rb", 328, 130, "", e -> App.stepTrack(d, Integer.MIN_VALUE), "folderPrev" + id).d(15).ic("left"); btn(f, "rb", 360, 130, "", e -> App.stepTrack(d, Integer.MAX_VALUE), "folderNext" + id).d(15).ic("right");
        hline(f, 338, 130, 12, 0xaaaaaa);
        lb(f, 435, 113, "CALL", "s4");
        btn(f, "rb", 419, 130, "", e -> App.memCall(d, -1), "callPrev" + id).d(15).ic("left"); btn(f, "rb", 451, 130, "", e -> App.memCall(d, 1), "callNext" + id).d(15).ic("right");
        hline(f, 429, 130, 12, 0xaaaaaa);
        lb(f, 140, 178, "MP3", "mp3");
        /* 12.3: two jog settings instead of JOG ADJUST (the key "jogAdj" stays, so MIDI bindings made before still reach the knob) */
        lb(f, 424, 152, "JOG SENS", "s4"); new Knob(f, "jogAdj" + id, 424, 172, 18, "k-sm", .5, x -> { d.jogSens = App.jogSensOf(x); App.jogSave(); });
        new Knob(f, "jogAcc" + id, 466, 197, 18, "k-sm", 1 / 3.0, x -> { d.jogAcc = App.jogAccOf(x); App.jogSave(); }); lb(f, 466, 216, "JOG ACCEL", "s4");
        lb(f, 521, 101, "VINYL SPEED ADJUST", "s4"); frame(f, 497, 108, 48, 108, 0x9a9a9a);
        lb(f, 521, 116, "TOUCH/BRAKE", "s4"); new Knob(f, "brake" + id, 521, 137, 18, "k-sm", 0, x -> d.brake = x * 3);
        lb(f, 521, 166, "RELEASE/START", "s4"); new Knob(f, "start" + id, 521, 188, 18, "k-sm", 0, x -> d.startT = x * 3);
        /* left transport */
        lb(f, 54, 231, "DIRECTION", "s5");
        Runnable rev = () -> { d.reverse = !d.reverse; if (d.reverse && d.buffer != null && d.pos <= 0.01) d.pos = d.buffer.duration - 0.01; App.resync(d); };
        W dir = new W() {
            @Override long sig() { return d.reverse ? 1 : 0; }
            @Override void paint(Graphics2D g) {
                g.setColor(Color.BLACK); g.fill(new RoundRectangle2D.Double(19, 241, 70, 32, 5, 5));
                g.setColor(C(0x2a2a2c)); g.fill(new RoundRectangle2D.Double(20, 242, 68, 30, 4, 4));
                double ly = d.reverse ? 251 : 245, lh = d.reverse ? 18 : 24;
                g.setPaint(new LinearGradientPaint(0, (float) ly, 0, (float) (ly + lh), new float[] {0f, .45f, 1f}, new Color[] {C(0x0a0a0a), C(0x2b2b2d), C(0x050505)}));
                g.fill(new RoundRectangle2D.Double(23, ly, 26, lh, 3, 3));
                text(g, "FWD", 63, 249.5, F(6.5, Font.BOLD), d.reverse ? C(0x888888) : C(0xeeeeee), 0);
                if (d.reverse) glow(g, 63, 262.5, 16, 0xff2a2a);
                g.setColor(d.reverse ? C(0xff2a2a) : C(0x2a0808)); g.fill(new RoundRectangle2D.Double(54, 258, 18, 9.5, 2, 2));
                text(g, "REV", 63, 262.6, F(6.5, Font.BOLD), d.reverse ? Color.WHITE : C(0x5a1a1a), 0);
            }
            @Override void press(double px, double py, MouseEvent e) { App.safe(rev, key); }
        };
        dir.key = "reverse" + id; dir.x = 20; dir.y = 242; dir.w = 68; dir.h = 30; f.ws.add(dir);
        App.acts.put(dir.key, rev); App.regBtn(dir.key, dir, () -> App.safe(rev, "reverse" + id));
        lb(f, 47, 316, "TRACK SEARCH", "s5"); pill(f, 47, 345);
        btn(f, "sv", 30, 345, "", e -> App.stepTrack(d, -1), "trackPrev" + id).ic("prev"); btn(f, "sv", 64, 345, "", e -> App.stepTrack(d, 1), "trackNext" + id).ic("next");
        lb(f, 47, 386, "SEARCH", "s5"); pill(f, 47, 415);
        holdBtn(f, "sv", 30, 415, "", () -> { if (d.buffer != null) d.scan = -1; }, () -> { d.scan = 0; App.resync(d); }, "searchRw" + id).ic("rw");
        holdBtn(f, "sv", 64, 415, "", () -> { if (d.buffer != null) d.scan = 1; }, () -> { d.scan = 0; App.resync(d); }, "searchFf" + id).ic("ff");
        Btn cue = holdBtn(f, "big", 47, 488, "CUE", () -> App.cueDown(d), () -> App.cueUp(d), "cue" + id);
        cue.on = () -> d.buffer != null && (d.playing || Math.abs(d.pos - d.cue) < 0.02);
        cue.blinkOn = () -> d.buffer != null && !d.playing && Math.abs(d.pos - d.cue) >= 0.02;
        lb(f, 47, 531, "PLAY/PAUSE", "s5");
        Btn play = btn(f, "big", 47, 572, "", e -> App.toggle(d), "play" + id).ic("play");
        play.on = () -> d.playing; play.blinkOn = () -> d.buffer != null && !d.playing;
        lb(f, 138, 496, "−\nREV", "s5"); lb(f, 422, 496, "+\nFWD", "s5");
        /* right */
        lb(f, 506, 231, "JOG MODE", "s5");
        f.deco.add(g -> { g.setColor(Color.BLACK); g.fill(new RoundRectangle2D.Double(471, 239, 72, 36, 5, 5)); g.setColor(C(0x232325)); g.fill(new RoundRectangle2D.Double(472, 240, 70, 34, 4, 4)); });
        f.dyn.add(new Dyn(470, 238, 74, 38, () -> d.vinyl ? 1 : 0, g -> {
            if (d.vinyl) glow(g, 490, 249, 20, 0x2f7df6);
            g.setColor(d.vinyl ? C(0x2f7df6) : C(0x111111)); g.fill(new RoundRectangle2D.Double(476, 244, 28, 10, 2, 2));
            text(g, "VINYL", 490, 249.2, F(6, Font.BOLD), d.vinyl ? Color.WHITE : C(0x555555), 0);
            g.setColor(!d.vinyl ? C(0xeeeeee) : C(0x111111)); g.fill(new RoundRectangle2D.Double(476, 259, 28, 10, 2, 2));
            text(g, "CDJ", 490, 264.2, F(6, Font.BOLD), !d.vinyl ? Color.BLACK : C(0x555555), 0);
        }));
        btn(f, "sq", 522, 257, "SELECT", e -> d.vinyl = !d.vinyl, "jogMode" + id);
        lb(f, 520, 289, "TEMPO", "s5"); lb(f, 520, 297, "±6/±10/±16/WIDE", "s4");
        btn(f, "rb", 520, 311, "", e -> {
            int[] R = {6, 10, 16, 100};
            int k = 0;
            for (int i = 0; i < 4; i++) if (R[i] == d.tempoRange) k = i;
            d.tempoRange = R[(k + 1) % 4];
            App.log("Deck " + id + " TEMPO range ±" + (d.tempoRange == 100 ? "WIDE (100%)" : d.tempoRange + "%"));
        }, "tempoRange" + id).d(13);
        lb(f, 520, 328, "MASTER\nTEMPO", "s4");
        btn(f, "rb", 520, 347, "", e -> { d.masterTempo = !d.masterTempo; if (d.masterTempo) App.log("MASTER TEMPO: индикация включена (time-stretch не реализован — тональность меняется вместе с темпом)"); }, "masterTempo" + id).d(13).led('r').on(() -> d.masterTempo);
        frame(f, 499, 368, 44, 222, 0x3a3a3c);
        new Slider(f, "tempo" + id, 503, 372, 36, 214, true, 28, false, .5, .012, "tempo", x -> d.tempoV = (x - .5) * 2);
        lb(f, 494, 381, "−", "s8"); lb(f, 494, 577, "+", "s8"); lb(f, 493, 479, "0", "s5"); hline(f, 480, 479, 9, 0xaaaaaa);
        lb(f, 466, 461, "TEMPO\nRESET", "s4"); btn(f, "rb", 466, 479, "", e -> d.tempoReset = !d.tempoReset, "tempoReset" + id).d(13).led('g').on(() -> d.tempoReset);
        lb(f, 521, 598, "TEMPO", "s5");
        lb(f, 280, 572, "Pioneer", "logo");
        f.deco.add(g -> {
            g.setColor(C(0x111111)); g.fill(new RoundRectangle2D.Double(149, 603, 262, 60, 14, 14));
            g.setPaint(new GradientPaint(0, 604, C(0x3a3a3d), 0, 656, C(0x2a2a2c))); g.fill(new RoundRectangle2D.Double(150, 604, 260, 60, 12, 12));
            g.setPaint(new GradientPaint(0, 622, C(0x111111), 0, 644, C(0))); g.fill(new RoundRectangle2D.Double(164, 622, 232, 22, 6, 6));
            g.setColor(rgba(0xffffff, .12)); g.fill(new Rectangle2D.Double(168, 644, 224, .8));
        });
    }
    private static void pill(Face f, double x, double y) {
        f.deco.add(g -> { g.setColor(C(0x111111)); g.fill(new RoundRectangle2D.Double(x - 37.8, y - 20.8, 75.6, 41.6, 41.6, 41.6)); g.setColor(C(0x39393c)); g.fill(new RoundRectangle2D.Double(x - 37, y - 20, 74, 40, 40, 40)); });
    }
    private static void badge(Graphics2D g, String s, double x, double y, double w, boolean on, int onC, int offC) {
        Color c = C(on ? onC : offC);
        g.setColor(c); g.setStroke(new BasicStroke(.6f)); g.draw(new Rectangle2D.Double(x, y, w, 6));
        text(g, s, x + w / 2, y + 3.1, F(4.5, Font.BOLD), c, 0);
    }
    /** the fluorescent display of the player: track, time, tempo, text line, waveform, BPM */
    private static void vfd(Graphics2D g, Deck d) {
        boolean has = d.buffer != null;
        double dur = has ? d.buffer.duration : 0;
        Color W0 = C(0xf4f6ff), L0 = C(0xcfd6ff);
        Shape old = g.getClip();
        g.clip(new Rectangle2D.Double(142, 38, 268, 60));
        text(g, "TRACK", 147, 44, F(4.8, Font.BOLD), L0, -1);
        text(g, has ? String.format("%02d", Math.max(1, d.trackNo)) : "--", 147, 57, FM(17), W0, -1);
        if (d.timeRemain) { g.setColor(C(0xff4a3a)); g.setStroke(new BasicStroke(.6f)); g.draw(new Rectangle2D.Double(175, 48, 24, 7)); text(g, "REMAIN", 187, 51.6, F(5, Font.BOLD), C(0xff4a3a), 0); }
        double t = Math.max(0, d.timeRemain ? dur - d.pos : d.pos);
        String mmss = String.format("%02d:%02d.", (int) (t / 60), (int) (t % 60)), ff = String.format("%02d", (int) ((t % 1) * 75));
        Font fb = FM(21), fsm = FM(13);
        double wf = textW(g, ff, fsm), x1 = 338;
        text(g, ff, x1, 57.5, fsm, W0, 1);
        text(g, mmss, x1 - wf, 55, fb, W0, 1);
        text(g, "TEMPO", 405, 44, F(4.8, Font.BOLD), L0, 1);
        double p = App.effPitch(d);
        text(g, (p >= 0 ? "+" : "") + (d.tempoRange == 100 ? App.f1(p) : App.f2(p)) + "%", 405, 57, FM(14), W0, 1);
        String line = d.pending != null ? "LOADING  " + d.pending.name.toUpperCase() : has ? (d.textMode ? App.fmt(dur) + "  " + Math.round(d.buffer.sampleRate) + "Hz  " + d.buffer.channels + "ch" : d.name.toUpperCase()) : "NO DISC";
        text(g, line, 147, 70, FM(7), C(0xdfe6ff), -1);
        badge(g, "A.CUE", 147, 76, 30, true, 0xff4a3a, 0x3a1010); badge(g, "MEMORY", 147, 83, 30, !d.mem.isEmpty(), 0xff4a3a, 0x3a1010); badge(g, "LOOP", 147, 90, 30, d.loopOn, 0xff4a3a, 0x3a1010);
        /* waveform (316 x 44 units, shown at half size) */
        if (has && d.peaks != null && d.peaks.length > 0) {
            AffineTransform tr = g.getTransform();
            g.translate(181, 75); g.scale(.5, .5);
            float[] pk = d.peaks;                                   // 15.3: the copy that the deck took from the waveform file
            final int N = 100;
            double fpos = d.pos / dur, mx = 0.05;
            for (float v : pk) if (v > mx) mx = v;
            for (int i = 0; i < N; i++) {
                double m = 0;
                int s = i * pk.length / N, e = (i + 1) * pk.length / N;
                for (int k = s; k < e; k++) if (pk[k] > m) m = pk[k];
                int lv = (int) Math.max(1, Math.round(m / mx * 7));
                boolean past = i / (double) N <= fpos;
                g.setColor(past ? Color.WHITE : C(0x7c86a8));
                for (int q = 0; q < lv; q++) g.fill(new Rectangle2D.Double(8 + i * 3, 26 - q * 4, 2, 3));
                g.setColor(past ? C(0xff4a3a) : C(0x3b1512)); g.fill(new Rectangle2D.Double(8 + i * 3, 34, 2, 4));
            }
            g.setColor(C(0xff2a2a)); g.fill(new Rectangle2D.Double(8 + d.cue / dur * 300 - 1, 40, 3, 4));
            g.setColor(C(0x35e04a));
            for (double h : d.hot) if (!Double.isNaN(h)) g.fill(new Rectangle2D.Double(8 + h / dur * 300 - 1, 40, 3, 4));
            g.setTransform(tr);
        }
        g.setColor(C(0xe8ecff)); g.setStroke(new BasicStroke(.7f)); g.draw(new Rectangle2D.Double(343, 77, 38, 17));
        text(g, has && d.bpm > 0 ? App.f1(d.bpm * App.rateFactor(d)) : "---", 379, 83, FM(11), W0, 1);
        text(g, "BPM", 379, 90.5, F(4.8, Font.BOLD), L0, 1);
        String rng = d.tempoRange == 100 ? "WIDE" : "±" + d.tempoRange;
        g.setColor(C(0x7ad06a)); g.fill(new Rectangle2D.Double(385, 77.5, 20, 6.5)); text(g, rng, 395, 80.9, F(5, Font.BOLD), Color.BLACK, 0);
        badge(g, "MT", 388, 87, 14, d.masterTempo, 0xff4a3a, 0x3a1010);
        g.setClip(old);
    }

    /** builds all controls (after the audio graph exists) */
    void build() {
        buildCDJ(0, App.A);
        buildDJM();
        buildCDJ(2, App.B);
        built = true;
        repaint();
    }

    /* ================= overview waveform under each player ================= */
    static BufferedImage waveImg(Deck d) {
        BufferedImage im = new BufferedImage(1120, 92, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = im.createGraphics();
        float[] p = d.peaks;
        g.setColor(Color.BLACK); g.fillRect(0, 0, 1120, 92);
        double mx = 0.05;
        for (float v : p) if (v > mx) mx = v;
        g.setColor(C(d.id.equals("A") ? 0x58a6ff : 0xff9a4a));
        double step = 1120.0 / Math.max(1, p.length);
        for (int x = 0; x < p.length; x++) { double h = Math.max(1, p[x] / mx * 84); g.fill(new Rectangle2D.Double(x * step, 46 - h / 2, Math.max(1, step * .75), h)); }
        g.dispose();
        return im;
    }
    static final class Wave extends JComponent {
        final Deck d;
        Wave(Deck d) {
            this.d = d;
            setPreferredSize(new Dimension(560, 46));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter ma = new MouseAdapter() {
                boolean dragOk;
                @Override public void mousePressed(MouseEvent e) { dragOk = !Midi.pickLearn("needle" + d.id); if (dragOk) go(e); }
                @Override public void mouseDragged(MouseEvent e) { if (dragOk) go(e); }
                void go(MouseEvent e) { if (d.buffer != null) App.seek(d, App.clamp01(e.getX() / (double) getWidth()) * d.buffer.duration); }
            };
            addMouseListener(ma); addMouseMotionListener(ma);
            App.regAbs("needle" + d.id, this, () -> d.buffer != null ? d.pos / d.buffer.duration : 0, v -> { if (d.buffer != null) App.seek(d, App.clamp01(v) * d.buffer.duration); }, 0);
        }
        @Override protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            int W = getWidth(), H = getHeight();
            g.setColor(Color.BLACK); g.fillRect(0, 0, W, H);
            hints(g);
            if (d.buffer != null && d.peaks != null) {
                if (d.waveImg == null) d.waveImg = waveImg(d);
                g.drawImage(d.waveImg, 0, 0, W, H, null);
                g.scale(W / 1120.0, H / 92.0);
                double dur = d.buffer.duration, k = 1120 / dur;
                if (!Double.isNaN(d.loopIn) && !Double.isNaN(d.loopOut)) { g.setColor(rgba(0xff9a1f, d.loopOn ? .35 : .14)); g.fill(new Rectangle2D.Double(d.loopIn * k, 0, (d.loopOut - d.loopIn) * k, 92)); }
                g.setColor(C(0xff2a2a)); Path2D p = new Path2D.Double(); p.moveTo(d.cue * k - 7, 92); p.lineTo(d.cue * k + 7, 92); p.lineTo(d.cue * k, 78); p.closePath(); g.fill(p);
                for (int i = 0; i < 3; i++) if (!Double.isNaN(d.hot[i])) { g.setColor(C(0x35e04a)); g.fill(new Rectangle2D.Double(d.hot[i] * k - 1, 0, 3, 92)); text(g, "ABC".substring(i, i + 1), d.hot[i] * k + 5, 10, F(16, Font.BOLD), C(0x35e04a), -1); }
                g.setColor(C(0xff6a6a)); for (double mt : d.mem) g.fill(new Rectangle2D.Double(mt * k - 1, 0, 2, 14));
                g.setColor(rgba(0, .45)); g.fill(new Rectangle2D.Double(0, 0, d.pos * k, 92));
                g.setColor(Color.WHITE); g.fill(new Rectangle2D.Double(d.pos * k - 1, 0, 3, 92));
            } else {
                text(g, "Library → " + d.id + "   (или кнопка DEMO вверху)", 12, H / 2.0, UI.font(13f, Font.PLAIN), C(0x555555), -1);
            }
            g.dispose();
        }
    }
}
