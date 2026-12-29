package djm;

import djm.App.Track;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.Timer;

/** 12.4: what the library remembers and how much decoded sound it keeps.
 *
 *  1. The collection and the playlists are kept between starts in library.json (next to settings.json), together
 *     with the analysis of every track (BPM, length, first sound, waveform). A track that is known is not analysed again.
 *  2. Playlists: named lists of tracks of the collection.
 *  3. Decoded sound. Up to 12.3 every track of the library stayed decoded in the engine for the whole session:
 *     about 20 MB per minute of music (two channels of 32-bit floats), 100 MB for a five-minute track - a library of
 *     60 tracks took 6 GB, the computer started to swap and the sound device lost its stream. Now the engine holds
 *     the tracks on the decks plus the most recently used ones up to `budget` bytes; any other track is decoded again
 *     (without analysis) when it is loaded into a deck. */
final class Lib {
    private Lib() {}

    static final class Playlist {
        String name;
        final List<Track> tracks = new ArrayList<>();
        Playlist(String name) { this.name = name; }
    }
    static final List<Playlist> playlists = new ArrayList<>();
    static Playlist view;                                   // the list shown in the library; null = all tracks
    static final int[] BUDGETS = {256, 512, 1024, 2048, 4096};
    static long budget = 1024L << 20;                       // decoded sound kept in the engine, bytes
    static final Set<Track> live = new LinkedHashSet<>();   // tracks whose sound is in the engine now
    static Path file;
    private static long clock;
    private static Timer timer;
    private static boolean loaded;

    static final Set<String> EXT = Set.of("mp3", "wav", "flac", "ogg", "oga", "m4a", "mp4", "aac", "aif", "aiff");
    static boolean audio(File f) { String n = f.getName().toLowerCase(Locale.ROOT); int i = n.lastIndexOf('.'); return i >= 0 && EXT.contains(n.substring(i + 1)); }

    /* ---------------------------------------------------------------- decoded sound */
    static long bytes(Track t) { return t.buffer == null ? 0 : (long) (t.buffer.duration * t.buffer.sampleRate) * 8; }
    static long liveBytes() { long s = 0; for (Track t : live) s += bytes(t); return s; }
    static void touch(Track t) { t.used = ++clock; }
    static boolean busy(Track t) {
        return (App.A != null && (App.A.track == t || App.A.pending == t)) || (App.B != null && (App.B.track == t || App.B.pending == t)) || waiting.containsKey(t);
    }
    /** frees the sound of the tracks that were not used for the longest time until the budget holds; never a track on a deck */
    static void trim() {
        long total = liveBytes();
        if (total <= budget) return;
        List<Track> c = new ArrayList<>();
        for (Track t : live) if (t.file != null && !busy(t)) c.add(t);
        c.sort((a, b) -> Long.compare(a.used, b.used));
        for (Track t : c) {
            if (total <= budget) break;
            total -= bytes(t);
            release(t);
        }
    }
    static void release(Track t) {
        if (t.buffer != null && t.buffer.id != 0) { EN.free(t.buffer); t.buffer.id = 0; }
        live.remove(t);
    }
    static void setBudget(long bytes) { budget = Math.max(0, bytes); Store.set("pcmMb", (double) (budget >> 20)); trim(); App.libChanged.run(); }

    private record Waiter(Runnable ok, Consumer<String> fail) {}
    private static final Map<Track, List<Waiter>> waiting = new HashMap<>();
    /** makes sure that the sound of the track is in the engine, then runs `ok` (at once when it is there already) */
    static void need(Track t, Runnable ok, Consumer<String> fail) {
        if (t.buffer.id != 0) { touch(t); ok.run(); return; }
        if (t.file == null) { fail.accept("у трека нет файла"); return; }
        List<Waiter> w = waiting.get(t);
        if (w != null) { w.add(new Waiter(ok, fail)); return; }
        w = new ArrayList<>();
        w.add(new Waiter(ok, fail));
        waiting.put(t, w);
        t.missing = !t.file.isFile();
        if (t.missing) { done(t, "файл не найден: " + t.file); return; }
        boolean analyse = t.stale || changed(t) || t.buffer.an < 2;      // 12.5: a library of 12.4 has no key and loudness yet
        EN.upload(t.file, analyse, buf -> {
            if (analyse) { boolean old = t.buffer.an < 2; analysed(t, buf); if (old) t.name = Track.nameOf(t.file, buf); save(); }
            t.buffer.id = buf.id;
            live.add(t); touch(t);
            done(t, null);
            trim();
            App.libChanged.run();
        }, err -> { t.missing = !t.file.isFile(); done(t, err); App.libChanged.run(); });
    }
    private static void done(Track t, String err) {
        List<Waiter> w = waiting.remove(t);
        if (w == null) return;
        for (Waiter x : w) { if (err == null) x.ok.run(); else x.fail.accept(err); }
    }
    /** takes the analysis that the engine made of the file */
    static void analysed(Track t, EN.Buf b) {
        int id = t.buffer == null ? 0 : t.buffer.id;
        if (t.buffer == null) t.buffer = new EN.Buf();
        t.buffer.duration = b.duration; t.buffer.sampleRate = b.sampleRate; t.buffer.channels = b.channels; t.buffer.bpm = b.bpm; t.buffer.cue = b.cue; t.buffer.peaks = b.peaks;
        t.buffer.key = b.key; t.buffer.camelot = b.camelot; t.buffer.keyConf = b.keyConf; t.buffer.lufs = b.lufs; t.buffer.peakDb = b.peakDb; t.buffer.tags = b.tags; t.buffer.an = b.an;
        t.buffer.id = id;
        t.bpm = b.bpm > 0 ? b.bpm : b.tagBpm();
        stamp(t);
    }
    static void stamp(Track t) { if (t.file != null) { t.size = t.file.length(); t.mtime = t.file.lastModified(); t.stale = false; t.missing = false; } }
    /** the file is not the one that was analysed (other size or date) */
    static boolean changed(Track t) { return t.file != null && t.file.isFile() && (t.file.length() != t.size || t.file.lastModified() != t.mtime); }

    /* ---------------------------------------------------------------- 12.5: key / loudness / tags for tracks that lack them */
    static boolean filling;
    static int fillDone, fillTotal;
    static List<Track> lacking() {
        List<Track> l = new ArrayList<>();
        for (Track t : App.library) if (t.file != null && t.buffer != null && t.buffer.an < 2 && !t.missing) l.add(t);
        return l;
    }
    /** analyses, one after another, the tracks that were added by 12.4 (no key, loudness, tags); the sound is not kept */
    static void fill() {
        if (filling) { filling = false; return; }                  // the button again = stop
        List<Track> l = lacking();
        if (l.isEmpty()) { App.log("У всех треков анализ полный"); return; }
        filling = true; fillDone = 0; fillTotal = l.size();
        App.log("Анализ тональности и громкости: треков " + l.size() + " …");
        fillNext(l, 0);
    }
    private static void fillNext(List<Track> l, int i) {
        if (!filling || i >= l.size()) { boolean all = i >= l.size(); filling = false; App.log(all ? "Анализ завершён: треков " + fillDone : "Анализ остановлен: готово " + fillDone + " из " + fillTotal); flush(); App.libChanged.run(); return; }
        Track t = l.get(i);
        if (!App.library.contains(t) || t.buffer.an >= 2) { fillNext(l, i + 1); return; }
        if (!t.file.isFile()) { t.missing = true; App.libChanged.run(); fillNext(l, i + 1); return; }
        EN.analyse(t.file, buf -> {
            if (t.buffer.an < 2) { analysed(t, buf); t.name = Track.nameOf(t.file, buf); }
            fillDone++; save(); App.libChanged.run();
            fillNext(l, i + 1);
        }, err -> { App.log("Анализ не удался «" + t.name + "»: " + err); fillNext(l, i + 1); });
    }

    /* ---------------------------------------------------------------- collection */
    static String key(File f) { try { return f.getCanonicalPath(); } catch (IOException e) { return f.getAbsolutePath(); } }
    static Track find(File f) {
        String k = key(f);
        for (Track t : App.library) if (t.file != null && k.equals(t.file.getPath())) return t;
        return null;
    }
    static List<Track> base() { return view == null ? App.library : view.tracks; }
    /** folders are replaced by the sound files inside them (sorted by name) */
    static List<File> expand(List<File> in) {
        List<File> out = new ArrayList<>();
        for (File f : in) walk(f, out, 0);
        return out;
    }
    private static void walk(File f, List<File> out, int depth) {
        if (f.isDirectory()) {
            if (depth > 8) return;
            File[] l = f.listFiles();
            if (l == null) return;
            java.util.Arrays.sort(l, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File x : l) if (x.isDirectory() || audio(x)) walk(x, out, depth + 1);
        } else out.add(f);
    }
    static void forget(Track t) {
        for (Playlist p : playlists) p.tracks.remove(t);
        if (!busy(t)) release(t);
        save();
    }

    /* ---------------------------------------------------------------- playlists */
    static Playlist byName(String name) { for (Playlist p : playlists) if (p.name.equals(name)) return p; return null; }
    private static String free(String want, Playlist self) {
        String base = want == null ? "" : want.trim();
        if (base.isEmpty()) base = "Плейлист";
        if (base.length() > 80) base = base.substring(0, 80);
        String n = base;
        for (int i = 2; ; i++) { Playlist p = byName(n); if (p == null || p == self) return n; n = base + " " + i; }
    }
    static Playlist create(String name) {
        Playlist p = new Playlist(free(name, null));
        playlists.add(p);
        App.log("Плейлист создан: " + p.name);
        changed();
        return p;
    }
    static void rename(Playlist p, String name) {
        if (p == null || !playlists.contains(p)) return;
        p.name = free(name, p);
        changed();
    }
    static void delete(Playlist p) {
        if (p == null || !playlists.remove(p)) return;
        if (view == p) { view = null; App.libSel = 0; }
        App.log("Плейлист удалён: " + p.name + " (треки остались в библиотеке)");
        changed();
    }
    /** returns how many tracks were new in the playlist */
    static int add(Playlist p, List<Track> ts) {
        if (p == null || !playlists.contains(p)) return 0;
        int n = 0;
        for (Track t : ts) if (t != null && App.library.contains(t) && !p.tracks.contains(t)) { p.tracks.add(t); n++; }
        if (n > 0) changed();
        return n;
    }
    static void remove(Playlist p, List<Track> ts) {
        if (p == null) return;
        if (p.tracks.removeAll(ts)) changed();
    }
    static void move(Playlist p, Track t, int dir) {
        if (p == null) return;
        int i = p.tracks.indexOf(t), k = i + dir;
        if (i < 0 || k < 0 || k >= p.tracks.size()) return;
        p.tracks.set(i, p.tracks.get(k)); p.tracks.set(k, t);
        if (view == p) App.libSel = k;
        changed();
    }
    static void show(Playlist p) {
        if (p != null && !playlists.contains(p)) p = null;
        if (view == p) return;
        view = p; App.libSel = 0;
        changed();
    }
    private static void changed() { save(); App.libChanged.run(); }

    /* ---------------------------------------------------------------- the file */
    static void save() {
        if (!loaded || file == null) return;
        if (timer == null) { timer = new Timer(400, e -> flush()); timer.setRepeats(false); }
        timer.restart();
    }
    static Map<String, Object> json() {
        List<Object> ts = new ArrayList<>();
        for (Track t : App.library) {
            if (t.file == null || t.buffer == null) continue;
            List<Object> pk = new ArrayList<>(t.buffer.peaks.length);
            for (float v : t.buffer.peaks) pk.add((double) Math.round(v * 1000));
            ts.add(Json.o("path", t.file.getPath(), "size", (double) t.size, "mtime", (double) t.mtime, "name", t.name, "bpm", t.bpm, "dur", t.buffer.duration,
                "sr", t.buffer.sampleRate, "ch", (double) t.buffer.channels, "cue", t.buffer.cue, "peaks", pk,
                "an", (double) t.buffer.an, "key", t.buffer.key, "cam", t.buffer.camelot, "keyConf", t.buffer.keyConf,
                "lufs", Double.isNaN(t.buffer.lufs) ? null : (Object) t.buffer.lufs, "peakDb", Double.isNaN(t.buffer.peakDb) ? null : (Object) t.buffer.peakDb, "tags", t.buffer.tags));
        }
        List<Object> ps = new ArrayList<>();
        for (Playlist p : playlists) {
            List<Object> l = new ArrayList<>();
            for (Track t : p.tracks) if (t.file != null) l.add(t.file.getPath());
            ps.add(Json.o("name", p.name, "tracks", l));
        }
        return Json.o("v", 1.0, "tracks", ts, "playlists", ps, "view", view == null ? "" : view.name);
    }
    /** writes the file now (also when the window closes) */
    static void flush() {
        if (timer != null) timer.stop();
        if (!loaded || file == null) return;
        try {
            if (file.getParent() != null) Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, Json.str(json()), StandardCharsets.UTF_8);
            try { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
            catch (IOException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) {
            App.log("(!) Библиотека не сохранена: " + e.getMessage());
        }
    }
    /** reads library.json: the tracks come back with their analysis, nothing is decoded */
    static void load(Path f) {
        file = f;
        budget = (long) Math.max(0, Json.num(Store.get("pcmMb"), 1024)) << 20;
        try {
            if (f != null && Files.isRegularFile(f)) {
                Map<String, Object> m = Json.obj(Json.tryParse(Files.readString(f, StandardCharsets.UTF_8)));
                if (m == null) {
                    Path bad = f.resolveSibling(f.getFileName() + ".bad");
                    try { Files.copy(f, bad, StandardCopyOption.REPLACE_EXISTING); } catch (IOException e) { /* the note below still tells the user */ }
                    App.log("(!) Файл библиотеки повреждён, библиотека пуста. Копия: " + bad);
                } else read(m);
            }
        } catch (IOException | RuntimeException e) {
            App.log("(!) Библиотека не прочитана: " + e.getMessage());
        }
        loaded = true;
    }
    private static void read(Map<String, Object> m) {
        Map<String, Track> by = new HashMap<>();
        int gone = 0;
        for (Object o : Json.arr(m.get("tracks"))) {
            Map<String, Object> x = Json.obj(o);
            String path = x == null ? "" : Json.str(x.get("path"), "");
            if (path.isEmpty() || by.containsKey(path)) continue;
            Track t = new Track();
            t.file = new File(path);
            t.name = Json.str(x.get("name"), t.file.getName());
            t.size = (long) Json.num(x.get("size"), -1); t.mtime = (long) Json.num(x.get("mtime"), -1);
            t.bpm = Json.num(x.get("bpm"), 0);
            EN.Buf b = new EN.Buf();
            b.duration = Json.num(x.get("dur"), 0); b.sampleRate = Json.num(x.get("sr"), 44100); b.channels = Json.integer(x.get("ch"), 2); b.bpm = t.bpm; b.cue = Json.num(x.get("cue"), 0);
            List<Object> pk = Json.arr(x.get("peaks"));
            b.peaks = new float[pk.size()];
            for (int i = 0; i < b.peaks.length; i++) b.peaks[i] = (float) (Json.num(pk.get(i), 0) / 1000);
            b.an = Json.integer(x.get("an"), 0); b.key = Json.str(x.get("key"), ""); b.camelot = Json.str(x.get("cam"), ""); b.keyConf = Json.num(x.get("keyConf"), 0);
            b.lufs = Json.num(x.get("lufs"), Double.NaN); b.peakDb = Json.num(x.get("peakDb"), Double.NaN);
            Map<String, Object> tg = Json.obj(x.get("tags"));
            if (tg != null) b.tags.putAll(tg);
            t.buffer = b;
            t.missing = !t.file.isFile();
            t.stale = !t.missing && changed(t);
            if (t.missing) gone++;
            by.put(path, t);
            App.library.add(t);
        }
        for (Object o : Json.arr(m.get("playlists"))) {
            Map<String, Object> x = Json.obj(o);
            if (x == null) continue;
            Playlist p = new Playlist(free(Json.str(x.get("name"), ""), null));
            for (Object q : Json.arr(x.get("tracks"))) { Track t = by.get(String.valueOf(q)); if (t != null && !p.tracks.contains(t)) p.tracks.add(t); }
            playlists.add(p);
        }
        view = byName(Json.str(m.get("view"), ""));
        if (!App.library.isEmpty() || !playlists.isEmpty())
            App.log("Библиотека: " + App.library.size() + " треков, плейлистов: " + playlists.size() + (gone > 0 ? ". Файлов не найдено: " + gone : "") + ". Анализ взят из памяти, треки декодируются при загрузке в деку.");
    }
}
