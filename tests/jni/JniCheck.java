import com.djm800.app.Engine;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** Desktop-JVM check of the JNI border of the engine library (tests/jni1.sh). */
public class JniCheck {
    static int n, bad;
    static void check(String what, boolean ok, String note) { n++; if (!ok) bad++; System.out.println((ok ? "PASS " : "FAIL ") + what + (note.isEmpty() ? "" : " | " + note)); }
    static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection(); c.setConnectTimeout(3000); c.setReadTimeout(5000);
        try (InputStream in = c.getInputStream()) { return c.getResponseCode() + " " + new String(in.readAllBytes(), StandardCharsets.UTF_8); }
    }
    public static void main(String[] a) throws Exception {
        String dir = a[0];
        check("library loads", Engine.load(), Engine.loadError());
        String before = Engine.infoText();
        check("info before the start: version, no port", (before.contains("\"version\":\"12.") || before.contains("\"version\":\"15.")) && !before.contains("\"port\""), before);
        // names with Cyrillic and with a character outside the basic plane (Java's own string encoding would break it)
        Engine.devices("N|44100|128\nD|21|o|6|USB Звук 🎧 Pro\nD|22|i|2|USB Звук 🎧 Pro\n");
        int port = Engine.start("--port", "8880", "--data-dir", dir + "/данные", "--rec-dir", dir + "/rec");
        check("start returns the port", port >= 8880 && port < 8890, "" + port);
        check("a second start returns the same engine", Engine.start("--port", "8890") == port, "");
        String page = get("http://127.0.0.1:" + port + "/");
        check("the control surface is served on that port", page.startsWith("200 ") && page.contains("rigWrap"), page.length() + " bytes");
        check("the data folder with a non-Latin name got the log", new File(dir + "/данные/engine.log").length() > 0, "");
        String info = Engine.infoText();
        check("info after the start: port inside", info.contains("\"port\":" + port) && info.contains("\"reopened\":0"), info);
        System.out.println("PORT " + port);
        // the device list is checked from outside (tests/jni1.py talks to the engine), then this process is told to go on
        new BufferedReader(new InputStreamReader(System.in)).readLine();
        Engine.devices("N|48000|96\nD|30|o|2|Bluetooth\n");
        System.out.println("CHANGED");
        new BufferedReader(new InputStreamReader(System.in)).readLine();
        Engine.shutdown();
        check("shutdown returns", true, "");
        System.out.println(bad == 0 ? "JNI BORDER ALL PASS (" + n + " checks)" : "JNI BORDER HAS FAILURES: " + bad);
        System.out.flush();
        Runtime.getRuntime().halt(bad == 0 ? 0 : 1);
    }
}
