package djm;

import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.*;

/** 12.5.1: the start animation (the dancing robot) in a small window of its own, shown before the program window.
 *  The frames come from /djm/splash.png (tools/make_icon.py lays the frames of res/splash.gif out in a grid), so the
 *  picture is the same on every system and no GIF decoder is involved. The program is built while the animation runs;
 *  its window appears when the animation has played LOOPS times, or at once on a click. */
final class Splash {
    static final int FRAMES = 9, COLS = 3, FRAME_MS = 120, LOOPS = 2, PAD = 36;

    static JWindow win;
    private static BufferedImage sheet, back;
    private static Canvas canvas;
    private static int fw, fh, loops = LOOPS, paints, duringBuild;
    private static double k = 1;
    private static volatile int frame = -1;
    private static volatile long t0;
    private static volatile boolean on, ready, started;
    private static boolean skip;
    private static long builtMs;
    private static Runnable build, after;
    private static Timer timer;
    private static final Object LOCK = new Object();
    /** for the tests: how the animation ended ("time", "click", "" while it runs or when there was none) and how long it was shown */
    static String ended = "";
    static long shownMs;
    private static final java.util.List<Integer> seen = new java.util.ArrayList<>();

    /** Shows the animation and calls {@code build} as soon as its first frame is on the screen (so the window is never
     *  an empty box while the program is being built). Without a screen or without the picture: just calls build.
     *  The frames are drawn by a thread of their own, straight onto the window: the robot keeps dancing while the
     *  program is being built (which keeps the thread of the user interface busy for a good part of a second). */
    static void show(int nLoops, Runnable build) {
        Splash.build = build;
        try {
            if (GraphicsEnvironment.isHeadless()) throw new IllegalStateException("no screen");
            try (java.io.InputStream in = Splash.class.getResourceAsStream("/djm/splash.png")) { sheet = in == null ? null : ImageIO.read(in); }
            if (sheet == null) throw new IllegalStateException("no picture");
            fw = sheet.getWidth() / COLS;
            fh = sheet.getHeight() / ((FRAMES + COLS - 1) / COLS);
            loops = Math.max(1, nLoops);
            Rectangle scr = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration().getBounds();
            k = Math.min(1, Math.min((scr.width - 40.0) / (fw + 2 * PAD), (scr.height - 40.0) / (fh + 2 * PAD)));   // a very small screen: shrink
            int ww = (int) Math.round((fw + 2 * PAD) * k), wh = (int) Math.round((fh + 2 * PAD) * k);
            back = new BufferedImage(ww, wh, BufferedImage.TYPE_INT_RGB);
            canvas = new Canvas() {
                @Override public void paint(Graphics g) { draw(g); }          // the system asks for the picture (window shown, uncovered)
                @Override public void update(Graphics g) { draw(g); }         // no clearing first: no flicker
            };
            canvas.setBackground(Color.WHITE);
            canvas.addMouseListener(new MouseAdapter() { @Override public void mousePressed(MouseEvent e) { click(); } });
            canvas.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            win = new JWindow();
            win.getContentPane().setBackground(Color.WHITE);
            win.getContentPane().add(canvas, BorderLayout.CENTER);
            win.setSize(ww, wh);
            win.setLocation(scr.x + (scr.width - ww) / 2, scr.y + (scr.height - wh) / 2);
            t0 = System.currentTimeMillis();
            frame = 0;
            on = true;
            win.setVisible(true);
            Thread th = new Thread(Splash::run, "splash");
            th.setDaemon(true);
            th.start();
            timer = new Timer(20, e -> tick());
            timer.start();
        } catch (Throwable e) {                      // the animation must never stop the program from starting
            on = false;
            if (win != null) win.dispose();
            win = null;
            runBuild();
        }
    }

    /** one frame, composed off the screen and put on it in one piece */
    private static void draw(Graphics screen) {
        synchronized (LOCK) {
            if (back == null || sheet == null) return;
            Graphics2D g = back.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, back.getWidth(), back.getHeight());
            g.setColor(new Color(0xc8c8c8));
            g.drawRect(0, 0, back.getWidth() - 1, back.getHeight() - 1);
            int f = Math.max(0, frame), sx = f % COLS * fw, sy = f / COLS * fh;
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int x = (int) Math.round(PAD * k), y = (int) Math.round(PAD * k), w = (int) Math.round(fw * k), h = (int) Math.round(fh * k);
            g.drawImage(sheet, x, y, x + w, y + h, sx, sy, sx + fw, sy + fh, null);
            g.dispose();
            screen.drawImage(back, 0, 0, null);
            paints++;
            if (seen.isEmpty() || seen.get(seen.size() - 1) != f) { if (seen.size() < 400) seen.add(f); if (!ready) duringBuild++; }
        }
    }

    /** the thread of the animation: draws the frame the clock asks for, whatever the rest of the program is doing */
    private static void run() {
        int shown = -1;
        while (on) {
            try {
                int f = started ? (int) ((System.currentTimeMillis() - t0) / FRAME_MS % FRAMES) : 0;
                Canvas c = canvas;
                if (c != null && c.isShowing() && (f != shown || !started)) {
                    frame = f;
                    Graphics g = c.getGraphics();
                    if (g != null) {
                        try { draw(g); } finally { g.dispose(); }
                        Toolkit.getDefaultToolkit().sync();
                        shown = f;
                        if (!started) {                              // first frame is out: the clock starts here, and the program is built
                            t0 = System.currentTimeMillis();
                            started = true;
                            SwingUtilities.invokeLater(Splash::runBuild);
                        }
                    }
                }
                Thread.sleep(10);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable e) {
                /* the window is going away: try again or end with it */
                try { Thread.sleep(20); } catch (InterruptedException e2) { return; }
            }
        }
    }

    private static void runBuild() {
        Runnable b = build;
        build = null;
        started = true;
        if (b != null) b.run();
    }

    private static void tick() {
        if (win == null) return;
        long t = System.currentTimeMillis() - t0;
        if (build != null && t > 600) runBuild();                         // nothing was drawn (should not happen): do not wait for it
        if (ready && (skip || t >= (long) loops * FRAMES * FRAME_MS)) finish(skip ? "click" : "time");
    }

    /** a click on the animation: the program window comes as soon as it is built */
    static void click() { skip = true; if (ready) finish("click"); }

    /** Called when the program window is built: {@code r} (which shows it) runs when the animation is over; at once if there is none. */
    static void then(Runnable r) {
        if (win == null) { r.run(); return; }
        after = r;
        builtMs = System.currentTimeMillis() - t0;
        ready = true;
        if (skip) finish("click");
    }

    private static void finish(String why) {
        if (win == null) return;
        if (timer != null) timer.stop();
        shownMs = System.currentTimeMillis() - t0;
        ended = why;
        Runnable r = after;
        after = null;
        if (r != null) r.run();                       // the program window first, then the animation goes: no moment without a window
        on = false;
        win.dispose();
        win = null;
        synchronized (LOCK) { sheet = null; back = null; canvas = null; }
    }

    /** for the tests */
    static Map<String, Object> state() {
        boolean vis = win != null && win.isVisible();
        java.util.List<Object> sn;
        synchronized (LOCK) { sn = new java.util.ArrayList<Object>(seen); }
        return Json.o("on", vis, "frame", frame, "frames", FRAMES, "frameMs", FRAME_MS, "loops", loops, "ready", ready, "ended", ended, "shownMs", shownMs,
            "ms", vis ? System.currentTimeMillis() - t0 : 0, "paints", paints, "seen", sn, "builtMs", builtMs, "duringBuild", duringBuild,
            "w", vis ? win.getWidth() : 0, "h", vis ? win.getHeight() : 0, "x", vis ? win.getX() : 0, "y", vis ? win.getY() : 0, "fw", fw, "fh", fh,
            "main", Main.frame != null && Main.frame.isVisible());
    }

    /** for the tests: the animation window as a picture */
    static boolean shot(String path) throws java.io.IOException {
        BufferedImage b = back;
        if (win == null || b == null) return false;
        BufferedImage im = new BufferedImage(b.getWidth(), b.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = im.createGraphics();
        draw(g);
        g.dispose();
        return ImageIO.write(im, "png", new java.io.File(path));
    }
}
