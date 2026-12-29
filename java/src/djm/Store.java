package djm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.Timer;

/** Settings of the program: one JSON file, %LOCALAPPDATA%\DJM800\settings.json on Windows, ~/Library/Application Support/DJM800/settings.json
 *  on macOS (the same folders as in the engine, main.rs). Written 0.3 s after the last change. */
final class Store {
    private Store() {}
    static Path file;
    static boolean fresh;          // no settings file yet (first start)
    private static Map<String, Object> data = new LinkedHashMap<>();
    private static Timer timer;

    static Path dir() {
        String la = System.getenv("LOCALAPPDATA");
        if (la != null && !la.isEmpty()) return Paths.get(la, "DJM800");
        if (App.MAC) return Paths.get(System.getProperty("user.home", "."), "Library", "Application Support", "DJM800");
        String xdg = System.getenv("XDG_CONFIG_HOME");
        return xdg != null && !xdg.isEmpty() ? Paths.get(xdg, "DJM800") : Paths.get(System.getProperty("user.home", "."), ".config", "DJM800");
    }
    static void init(String override) {
        file = override != null ? Paths.get(override) : dir().resolve("settings.json");
        fresh = !Files.isRegularFile(file);
        if (!fresh) {
            try {
                Map<String, Object> m = Json.obj(Json.tryParse(Files.readString(file, StandardCharsets.UTF_8)));
                if (m != null) data = m; else App.log("(!) Файл настроек повреждён, взяты настройки по умолчанию: " + file);
            } catch (IOException e) {
                App.log("(!) Настройки не прочитаны: " + e.getMessage());
            }
        }
    }
    static Object get(String k) { return data.get(k); }
    static void set(String k, Object v) {
        data.put(k, v);
        if (timer == null) { timer = new Timer(300, e -> flush()); timer.setRepeats(false); }
        timer.restart();
    }
    /** writes the file now (also called when the window closes) */
    static void flush() {
        if (timer != null) timer.stop();
        if (file == null) return;
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, Json.pretty(data), StandardCharsets.UTF_8);
            try { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) {
            App.log("(!) Настройки не сохранены: " + e.getMessage());
        }
    }
}
