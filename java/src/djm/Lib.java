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
    static Path file;                                       // 15.3: collection.json (see "the files" below)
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
        boolean analyse = t.stale || changed(t) || t.buffer.an < 2       // 12.5: a library of 12.4 has no key and loudness yet
            || (t.wave < 0 && t.buffer.peaks.length == 0);               // 15.3: its waveform is not in the waveform file
        EN.upload(t.file, analyse, buf -> {
            if (analyse) { boolean old = t.buffer.an < 2; analysed(t, buf); if (old) t.name = Track.nameOf(t.file, buf); dirty(t); }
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
        keepWave(t);
    }
    static void stamp(Track t) { if (t.file != null) { t.size = t.file.length(); t.mtime = t.file.lastModified(); t.stale = false; t.missing = false; t.line = null; t.hay = null; } }
    /** 15.3: a new track of the collection got its file: date and size, the index of the paths, the waveform */
    static void filed(Track t) { stamp(t); byPath.put(t.file.getPath(), t); keepWave(t); }
    /** what the library file says about the track is out of date (name, tags, tempo ... changed) */
    static void dirty(Track t) { t.line = null; t.hay = null; save(); }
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
            if (t.buffer.an < 2) { analysed(t, buf); t.name = Track.nameOf(t.file, buf); dirty(t); }
            fillDone++; save(); App.libChanged.run();
            fillNext(l, i + 1);
        }, err -> { App.log("Анализ не удался «" + t.name + "»: " + err); fillNext(l, i + 1); });
    }

    /* ---------------------------------------------------------------- 15.3: are the files still there
       At a start every track is asked once. During a session the program learns that a file is gone only when it
       needs it; this asks again for all tracks, on a thread of its own (50 000 files, perhaps on a slow disk). */
    static boolean verifying;
    static void verify() {
        if (verifying) return;
        List<Track> ts = new ArrayList<>();
        for (Track t : App.library) if (t.file != null) ts.add(t);
        if (ts.isEmpty()) return;
        int n = ts.size();
        File[] f = new File[n]; long[] size = new long[n], mtime = new long[n];
        for (int i = 0; i < n; i++) { Track t = ts.get(i); f[i] = t.file; size[i] = t.size; mtime[i] = t.mtime; }
        verifying = true;
        App.log("Проверка файлов: " + n + " …");
        App.libChanged.run();
        Thread th = new Thread(() -> {
            boolean[] gone = new boolean[n], other = new boolean[n];
            for (int i = 0; i < n; i++) {
                try {
                    java.nio.file.attribute.BasicFileAttributes at = Files.readAttributes(f[i].toPath(), java.nio.file.attribute.BasicFileAttributes.class);
                    gone[i] = !at.isRegularFile();
                    other[i] = !gone[i] && (at.size() != size[i] || at.lastModifiedTime().toMillis() != mtime[i]) && (f[i].length() != size[i] || f[i].lastModified() != mtime[i]);
                } catch (IOException | RuntimeException e) { gone[i] = !f[i].isFile(); }
            }
            javax.swing.SwingUtilities.invokeLater(() -> {
                int g = 0, o = 0;
                for (int i = 0; i < n; i++) {
                    Track t = ts.get(i);
                    if (t.file != f[i] || t.size != size[i] || t.mtime != mtime[i]) continue;      // the track was analysed again in the meantime
                    t.missing = gone[i];
                    if (other[i]) t.stale = true;
                    if (t.missing) g++; else if (t.stale) o++;
                }
                verifying = false;
                App.log("Проверка файлов завершена: не найдено " + g + ", изменено " + o + ", всего " + n);
                App.libChanged.run();
            });
        }, "library-verify");
        th.setDaemon(true);
        th.start();
    }

    /* ---------------------------------------------------------------- collection */
    static String key(File f) { try { return f.getCanonicalPath(); } catch (IOException e) { return f.getAbsolutePath(); } }
    private static final Map<String, Track> byPath = new HashMap<>();      // 15.3: path -> track, so that a known file is found without a walk through the collection
    static Track find(File f) { return byPath.get(key(f)); }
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
    /** the tracks left the collection: out of every playlist, of the path index, of the waveform file, of the engine */
    static void forget(java.util.Collection<Track> ts) {
        Set<Track> set = ts instanceof Set<Track> x ? x : java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        if (set != ts) set.addAll(ts);
        for (Playlist p : playlists) p.tracks.removeAll(set);
        for (Track t : set) {
            if (t.file != null && byPath.get(t.file.getPath()) == t) byPath.remove(t.file.getPath());
            if (t.wave >= 0) { used.clear(t.wave); t.wave = -1; }
            if (!busy(t)) release(t);
        }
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
        // 15.3: sets instead of a walk through the lists for every track (thousands of tracks at once)
        Set<Track> in = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()), all = in;
        in.addAll(p.tracks);
        if (ts.size() > 4) { all = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()); all.addAll(App.library); }
        for (Track t : ts) if (t != null && (all == in ? App.library.contains(t) : all.contains(t)) && in.add(t)) { p.tracks.add(t); n++; }
        if (n > 0) changed();
        return n;
    }
    static void remove(Playlist p, List<Track> ts) {
        if (p == null) return;
        Set<Track> set = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        set.addAll(ts);
        if (p.tracks.removeAll(set)) changed();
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

    /* ---------------------------------------------------------------- 15.3: the files
       Up to 12.5 the collection was one text file, library.json, with 560 numbers of waveform per track, built as one
       string in memory and written on the event thread after every change. With 10 000 tracks the window stood still
       for more than a second at every change; with 20 000 the string did not fit into the memory of the program and
       nothing was saved any more. Now:

       collection.json   one line of text per track (what the library knows about it, without the waveform) and one
                         line per playlist. Playlists name their tracks by the number ("id") that a track gets when it
                         comes into the collection - not by the path, so that a file can later be found again at
                         another place without losing its playlists. The whole is still one JSON text.
       collection.wave   the waveforms: one record of fixed size per track (the id of the track + 560 values of 16 bits,
                         the same thousandths as before). One record is read when a deck needs it; the waveforms are
                         not held in memory.
       library.json      the file of 12.4 / 12.5. It is read once, when there is no collection.json yet, and is never
                         changed: the older version keeps working with it.

       The line of a track is made when the track changes and is kept; saving = handing the lines to a writer thread,
       which writes a new file next to the old one and then puts it in its place. The file of the last session stays
       as collection.json.bak. */
    static long rev;                                        // goes up with every change that the lists of the browser may show
    static long nextId = 1;
    static Path waveFile, oldFile, bakFile;
    static final int WAVE_N = 560;
    private static final int WAVE_HEAD = 16, WAVE_REC = 8 + WAVE_N * 2;
    private static final byte[] WAVE_MAGIC = "MRDWAVE1".getBytes(StandardCharsets.US_ASCII);
    private static final float[] NONE = new float[0];
    private static java.nio.channels.FileChannel waves;
    private static final java.util.BitSet used = new java.util.BitSet();     // records of the waveform file that belong to a track
    private static boolean waveErr, dirty, bakDone;

    private static java.nio.channels.FileChannel waves() throws IOException {
        if (waves != null) return waves;
        if (waveFile.getParent() != null) Files.createDirectories(waveFile.getParent());
        java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(waveFile, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE);
        java.nio.ByteBuffer h = java.nio.ByteBuffer.allocate(WAVE_HEAD);
        boolean ok = false;
        if (c.size() >= WAVE_HEAD) {
            while (h.hasRemaining() && c.read(h, h.position()) > 0) { /* the head of the file */ }
            h.flip();
            byte[] m = new byte[8];
            if (h.remaining() == WAVE_HEAD) { h.get(m); ok = java.util.Arrays.equals(m, WAVE_MAGIC) && h.getInt() == WAVE_N; }
        }
        if (!ok) {                                           // new file, or not a waveform file: start it again (the tracks are analysed when they are loaded)
            c.truncate(0);
            h.clear(); h.put(WAVE_MAGIC).putInt(WAVE_N).putInt(0).flip();
            long at = 0;
            while (h.hasRemaining()) at += c.write(h, at);
        }
        waves = c;
        return c;
    }
    /** puts the waveform of the track into the waveform file and lets go of the copy in memory */
    static void keepWave(Track t) {
        if (t.file == null || t.buffer == null || t.buffer.peaks.length == 0 || waveFile == null) return;
        try {
            java.nio.channels.FileChannel c = waves();
            int slot = t.wave >= 0 ? t.wave : used.nextClearBit(0);
            float[] p = t.buffer.peaks;
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(WAVE_REC);
            b.putLong(t.id);
            for (int i = 0; i < WAVE_N; i++) {
                float v;
                if (p.length == WAVE_N) v = p[i];
                else {                                       // another number of points (a file made by hand): the highest of the stretch
                    int a = (int) ((long) i * p.length / WAVE_N), e = Math.max(a + 1, (int) ((long) (i + 1) * p.length / WAVE_N));
                    v = 0;
                    for (int k = a; k < e && k < p.length; k++) v = Math.max(v, p[k]);
                }
                b.putShort((short) Math.max(0, Math.min(65535, Math.round(v * 1000))));
            }
            b.flip();
            long at = WAVE_HEAD + (long) slot * WAVE_REC;
            while (b.hasRemaining()) at += c.write(b, at);
            used.set(slot);
            t.wave = slot; t.buffer.peaks = NONE; t.line = null;
        } catch (IOException | RuntimeException e) {
            if (!waveErr) { waveErr = true; App.log("(!) Файл волновых форм не записан: " + e.getMessage() + ". Формы остаются в памяти до конца сеанса."); }
        }
    }
    /** the waveform of the track (560 values 0..1); empty when there is none */
    static float[] peaks(Track t) {
        if (t.buffer == null) return NONE;
        if (t.wave < 0) return t.buffer.peaks;
        try {
            java.nio.channels.FileChannel c = waves();
            java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(WAVE_REC);
            long at = WAVE_HEAD + (long) t.wave * WAVE_REC;
            while (b.hasRemaining()) { int n = c.read(b, at + b.position()); if (n <= 0) break; }
            b.flip();
            if (b.remaining() == WAVE_REC && b.getLong() == t.id) {
                float[] p = new float[WAVE_N];
                for (int i = 0; i < WAVE_N; i++) p[i] = (b.getShort() & 0xffff) / 1000f;
                return p;
            }
        } catch (IOException | RuntimeException e) { /* as if there were no waveform */ }
        // the record is not the one of this track (the program stopped between the two files): analysed again at the next load
        used.clear(t.wave); t.wave = -1; t.line = null; save();
        return t.buffer.peaks;
    }

    static void save() {
        dirty = true;
        if (!loaded || file == null) return;
        if (timer == null) { timer = new Timer(400, e -> flush()); timer.setRepeats(false); }
        timer.restart();
    }
    /** the line of the track in collection.json */
    private static String line(Track t) {
        EN.Buf b = t.buffer;
        return Json.str(Json.o("id", (double) t.id, "path", t.file.getPath(), "size", (double) t.size, "mtime", (double) t.mtime, "name", t.name, "bpm", t.bpm, "dur", b.duration,
            "sr", b.sampleRate, "ch", (double) b.channels, "cue", b.cue, "wave", (double) t.wave,
            "an", (double) b.an, "key", b.key, "cam", b.camelot, "keyConf", b.keyConf,
            "lufs", Double.isNaN(b.lufs) ? null : (Object) b.lufs, "peakDb", Double.isNaN(b.peakDb) ? null : (Object) b.peakDb, "added", (double) t.added, "tags", b.tags));
    }
    /** what is written: lines that do not change any more, so that another thread can write them */
    private record Snap(String head, String[] tracks, String[] lists) {}
    private static Snap snap() {
        ArrayList<String> ts = new ArrayList<>(App.library.size());
        for (Track t : App.library) {
            if (t.file == null || t.buffer == null) continue;
            if (t.line == null) t.line = line(t);
            ts.add(t.line);
        }
        String[] ls = new String[playlists.size()];
        for (int i = 0; i < ls.length; i++) {
            Playlist p = playlists.get(i);
            StringBuilder b = new StringBuilder(32 + p.tracks.size() * 7).append("{\"name\":").append(Json.str(p.name)).append(",\"tracks\":[");
            boolean first = true;
            for (Track t : p.tracks) if (t.file != null) { if (!first) b.append(','); first = false; b.append(t.id); }
            ls[i] = b.append("]}").toString();
        }
        String head = Json.str(Json.o("v", 2.0, "app", App.VERSION, "nextId", (double) nextId, "view", view == null ? "" : view.name, "count", (double) ts.size()));
        return new Snap(head.substring(0, head.length() - 1) + ",\"tracks\":[", ts.toArray(new String[0]), ls);
    }
    /* the writer thread: takes the newest state that waits, writes it, tells the event thread when it failed */
    private static final Object io = new Object();
    private static Snap waitingSnap;
    private static boolean writing;
    private static Thread writer;
    private static String writeErr;
    static volatile int writes;                             // files written in this session (tests)
    private static void writeLoop() {
        for (;;) {
            Snap s;
            synchronized (io) {
                while (waitingSnap == null) { try { io.wait(); } catch (InterruptedException e) { return; } }
                s = waitingSnap; waitingSnap = null; writing = true;
            }
            String err = null;
            try { write(s); }
            catch (Throwable e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
            s = null;
            boolean healed;
            synchronized (io) { writing = false; healed = writeErr != null && err == null; writeErr = err; writes++; io.notifyAll(); }
            if (healed) javax.swing.SwingUtilities.invokeLater(() -> { App.log("Библиотека снова сохраняется"); App.libView.run(); });
            if (err != null) { String m = err; javax.swing.SwingUtilities.invokeLater(() -> { dirty = true; App.log("(!) Библиотека не сохранена: " + m); App.libChanged.run(); }); }
        }
    }
    private static void write(Snap s) throws IOException {
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (java.io.FileOutputStream fo = new java.io.FileOutputStream(tmp.toFile());
             java.io.Writer w = new java.io.BufferedWriter(new java.io.OutputStreamWriter(fo, StandardCharsets.UTF_8), 1 << 16)) {
            w.write(s.head); w.write('\n');
            for (int i = 0; i < s.tracks.length; i++) { w.write(s.tracks[i]); if (i + 1 < s.tracks.length) w.write(','); w.write('\n'); }
            w.write("],\"playlists\":[\n");
            for (int i = 0; i < s.lists.length; i++) { w.write(s.lists[i]); if (i + 1 < s.lists.length) w.write(','); w.write('\n'); }
            w.write("]}\n");
            w.flush();
            fo.getFD().sync();
        }
        java.nio.channels.FileChannel c = waves;
        if (c != null) { try { c.force(false); } catch (IOException e) { /* the collection is still written */ } }
        if (!bakDone) {                                      // once per session: the file as the last session left it
            bakDone = true;
            if (Files.isRegularFile(file)) { try { Files.copy(file, bakFile, StandardCopyOption.REPLACE_EXISTING); } catch (IOException e) { /* no copy: the new file is written all the same */ } }
        }
        try { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
        catch (IOException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
    }
    /** hands the collection to the writer thread now; the event thread does not wait for the disk */
    static void flush() {
        if (timer != null) timer.stop();
        if (!loaded || file == null) return;
        if (!dirty && Files.isRegularFile(file)) return;
        dirty = false;
        Snap s = snap();
        synchronized (io) {
            waitingSnap = s;
            if (writer == null) { writer = new Thread(Lib::writeLoop, "library-writer"); writer.setDaemon(true); writer.start(); }
            io.notifyAll();
        }
    }
    /** writes what is not written yet and waits until it is on the disk (the window closes; tests). false = not written */
    static boolean flushWait(long ms) {
        flush();
        long end = System.currentTimeMillis() + ms;
        synchronized (io) {
            while (waitingSnap != null || writing) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) return false;
                try { io.wait(left); } catch (InterruptedException e) { return false; }
            }
            return writeErr == null;
        }
    }
    static boolean saving() { synchronized (io) { return waitingSnap != null || writing; } }
    static String saveError() { synchronized (io) { return writeErr; } }

    /** reads the collection of the last session: the tracks come back with their analysis, nothing is decoded.
     *  `old` = the place of library.json (12.4 / 12.5); the files of 15.3 lie next to it. */
    static void load(Path old) {
        oldFile = old;
        file = old == null ? null : old.resolveSibling("collection.json");
        waveFile = old == null ? null : old.resolveSibling("collection.wave");
        bakFile = old == null ? null : old.resolveSibling("collection.json.bak");
        budget = (long) Math.max(0, Json.num(Store.get("pcmMb"), 1024)) << 20;
        try {
            if (file != null && (Files.isRegularFile(file) || Files.isRegularFile(bakFile))) {
                String err = Files.isRegularFile(file) ? readNew(file) : "файла нет";
                if (err != null) {
                    Path bad = file.resolveSibling(file.getFileName() + ".bad");
                    if (Files.isRegularFile(file)) { try { Files.copy(file, bad, StandardCopyOption.REPLACE_EXISTING); } catch (IOException e) { /* the note below still tells the user */ } }
                    bakDone = true;                          // the copy of the session before is the good one now: it is not replaced by the broken file
                    String err2 = Files.isRegularFile(bakFile) ? readNew(bakFile) : "копии нет";
                    if (err2 == null) { App.log("(!) Файл библиотеки повреждён (" + err + "). Взята копия прошлого сеанса: " + bakFile.getFileName() + ". Повреждённый файл: " + bad); dirty = true; }
                    else if (Files.isRegularFile(oldFile) && importOld(oldFile)) { App.log("(!) Файл библиотеки повреждён (" + err + "), копия тоже. Библиотека взята из library.json прошлой версии. Повреждённый файл: " + bad); }
                    else App.log("(!) Файл библиотеки повреждён, библиотека пуста. Копия: " + bad);
                }
            } else if (oldFile != null && Files.isRegularFile(oldFile)) {
                if (importOld(oldFile)) App.log("Библиотека прошлой версии перенесена в новый формат (collection.json). Файл library.json оставлен без изменений.");
                else {
                    Path bad = oldFile.resolveSibling(oldFile.getFileName() + ".bad");
                    try { Files.copy(oldFile, bad, StandardCopyOption.REPLACE_EXISTING); } catch (IOException e) { /* the note below still tells the user */ }
                    App.log("(!) Файл библиотеки повреждён, библиотека пуста. Копия: " + bad);
                }
            }
        } catch (IOException | RuntimeException e) {
            App.log("(!) Библиотека не прочитана: " + e.getMessage());
        }
        loaded = true;
        rev++;
        if (!App.library.isEmpty() || !playlists.isEmpty()) {
            int gone = 0;
            for (Track t : App.library) if (t.missing) gone++;
            App.log("Библиотека: " + App.library.size() + " треков, плейлистов: " + playlists.size() + (gone > 0 ? ". Файлов не найдено: " + gone : "") + ". Анализ взят из памяти, треки декодируются при загрузке в деку.");
        }
        if (dirty) flush();
    }
    private static void reset() {
        App.library.removeIf(t -> t.file != null);
        playlists.clear(); byPath.clear(); used.clear(); view = null; nextId = 1;
    }
    /** one track out of its JSON object; null = not usable (no path, or the path is there already) */
    private static Track track(Map<String, Object> x) {
        String path = x == null ? "" : Json.str(x.get("path"), "");
        if (path.isEmpty()) return null;
        File pf = new File(path);
        path = pf.getPath();                                 // as this system writes it (a file made by hand may have other slashes)
        if (byPath.containsKey(path)) return null;
        Track t = new Track();
        t.file = pf;
        t.name = Json.str(x.get("name"), t.file.getName());
        t.size = (long) Json.num(x.get("size"), -1); t.mtime = (long) Json.num(x.get("mtime"), -1);
        t.bpm = Json.num(x.get("bpm"), 0);
        t.id = (long) Json.num(x.get("id"), 0); t.added = (long) Json.num(x.get("added"), 0);
        EN.Buf b = new EN.Buf();
        b.duration = Json.num(x.get("dur"), 0); b.sampleRate = Json.num(x.get("sr"), 44100); b.channels = Json.integer(x.get("ch"), 2); b.bpm = t.bpm; b.cue = Json.num(x.get("cue"), 0);
        b.an = Json.integer(x.get("an"), 0); b.key = Json.str(x.get("key"), ""); b.camelot = Json.str(x.get("cam"), ""); b.keyConf = Json.num(x.get("keyConf"), 0);
        b.lufs = Json.num(x.get("lufs"), Double.NaN); b.peakDb = Json.num(x.get("peakDb"), Double.NaN);
        Map<String, Object> tg = Json.obj(x.get("tags"));
        if (tg != null) b.tags.putAll(tg);
        t.buffer = b;
        t.wave = Json.integer(x.get("wave"), -1);
        if (t.wave >= 0) { if (used.get(t.wave)) t.wave = -1; else used.set(t.wave); }
        // is the file there, and is it the one that was analysed: one question to the disk per track (50 000 tracks at a start)
        try {
            java.nio.file.attribute.BasicFileAttributes at = Files.readAttributes(t.file.toPath(), java.nio.file.attribute.BasicFileAttributes.class);
            t.missing = !at.isRegularFile();
            t.stale = !t.missing && (at.size() != t.size || at.lastModifiedTime().toMillis() != t.mtime) && changed(t);
        } catch (IOException e) { t.missing = true; }
        catch (RuntimeException e) { t.missing = !t.file.isFile(); t.stale = !t.missing && changed(t); }
        byPath.put(path, t);
        App.library.add(t);
        return t;
    }
    /** collection.json, line by line. null = read; else what is wrong with the file (nothing of it is kept then) */
    private static String readNew(Path f) {
        reset();
        String err;
        try { err = readLines(f); }
        catch (IOException | RuntimeException e) { err = String.valueOf(e.getMessage() == null ? e : e.getMessage()); }
        if (err != null) {                                   // not the lines that this program writes (changed by hand?): as one JSON text
            reset();
            try { err = readWhole(f) ? null : err; }
            catch (IOException | RuntimeException | OutOfMemoryError e) { /* err stays */ }
        }
        if (err != null) reset();
        return err;
    }
    private static String readLines(Path f) throws IOException {
        Map<Long, Track> ids = new HashMap<>();
        long top = 0;
        try (java.io.BufferedReader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            String h = r.readLine();
            if (h == null || !h.endsWith(",\"tracks\":[")) return "нет начала";
            Map<String, Object> head = Json.obj(Json.tryParse(h + "]}"));
            if (head == null || Json.num(head.get("v"), 0) < 2) return "нет начала";
            int st = 0;
            String s, viewName = Json.str(head.get("view"), "");
            while ((s = r.readLine()) != null) {
                if (s.isEmpty()) continue;
                if (st == 0 && s.equals("],\"playlists\":[")) { st = 1; continue; }
                if (st == 1 && s.equals("]}")) { st = 2; continue; }
                if (st == 2) return "текст после конца";
                String one = s.charAt(s.length() - 1) == ',' ? s.substring(0, s.length() - 1) : s;
                Map<String, Object> x = Json.obj(Json.tryParse(one));
                if (x == null) return "строка не читается";
                if (st == 0) {
                    Track t = track(x);
                    if (t == null) continue;
                    if (t.id <= 0 || ids.containsKey(t.id)) t.id = 0;                 // gets a new number below
                    else { ids.put(t.id, t); top = Math.max(top, t.id); if (t.wave == Json.integer(x.get("wave"), -1)) t.line = one; }
                } else {
                    Playlist p = new Playlist(free(Json.str(x.get("name"), ""), null));
                    Set<Track> in = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                    for (Object q : Json.arr(x.get("tracks"))) { Track t = ids.get((long) Json.num(q, 0)); if (t != null && in.add(t)) p.tracks.add(t); }
                    playlists.add(p);
                }
            }
            if (st != 2) return "файл обрывается";
            nextId = Math.max(top + 1, (long) Json.num(head.get("nextId"), 1));
            for (Track t : App.library) if (t.file != null && t.id == 0) t.id = nextId++;
            view = byName(viewName);
        }
        return null;
    }
    private static boolean readWhole(Path f) throws IOException {
        Map<String, Object> m = Json.obj(Json.tryParse(Files.readString(f, StandardCharsets.UTF_8)));
        if (m == null || !(m.get("tracks") instanceof List<?>)) return false;
        Map<Long, Track> ids = new HashMap<>();
        long top = 0;
        for (Object o : Json.arr(m.get("tracks"))) {
            Track t = track(Json.obj(o));
            if (t == null) continue;
            if (t.id <= 0 || ids.containsKey(t.id)) t.id = 0; else { ids.put(t.id, t); top = Math.max(top, t.id); }
        }
        nextId = Math.max(top + 1, (long) Json.num(m.get("nextId"), 1));
        for (Track t : App.library) if (t.file != null && t.id == 0) t.id = nextId++;
        for (Object o : Json.arr(m.get("playlists"))) {
            Map<String, Object> x = Json.obj(o);
            if (x == null) continue;
            Playlist p = new Playlist(free(Json.str(x.get("name"), ""), null));
            Set<Track> in = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Object q : Json.arr(x.get("tracks"))) { Track t = ids.get((long) Json.num(q, 0)); if (t != null && in.add(t)) p.tracks.add(t); }
            playlists.add(p);
        }
        view = byName(Json.str(m.get("view"), ""));
        dirty = true;
        return true;
    }

    /* ---- library.json of 12.4 / 12.5 -> the collection. The file can have tens of megabytes (560 numbers per track),
       so it is not turned into one tree of objects: the tracks are taken out of the text one after another. ---- */
    private static boolean importOld(Path f) throws IOException {
        reset();
        byte[] d = Files.readAllBytes(f);
        try {
            Map<String, Object> rest = new HashMap<>();
            int p = ws(d, 0);
            if (p >= d.length || d[p] != '{') return false;
            p = ws(d, p + 1);
            while (d[p] != '}') {
                int e = skip(d, p);
                String key = Json.str(Json.tryParse(new String(d, p, e - p, StandardCharsets.UTF_8)), "");
                p = ws(d, e);
                if (d[p] != ':') return fail();
                p = ws(d, p + 1);
                if (key.equals("tracks") && d[p] == '[') {
                    p = ws(d, p + 1);
                    while (d[p] != ']') {
                        e = skip(d, p);
                        Map<String, Object> x = Json.obj(Json.tryParse(new String(d, p, e - p, StandardCharsets.UTF_8)));
                        if (x == null) return fail();
                        Track t = track(x);
                        if (t != null) {
                            t.id = nextId++; t.wave = -1;
                            List<Object> pk = Json.arr(x.get("peaks"));
                            t.buffer.peaks = new float[pk.size()];
                            for (int i = 0; i < t.buffer.peaks.length; i++) t.buffer.peaks[i] = (float) (Json.num(pk.get(i), 0) / 1000);
                            keepWave(t);
                        }
                        p = ws(d, e);
                        if (d[p] == ',') p = ws(d, p + 1); else if (d[p] != ']') return fail();
                    }
                    p++;
                } else {
                    e = skip(d, p);
                    rest.put(key, Json.tryParse(new String(d, p, e - p, StandardCharsets.UTF_8)));
                    p = e;
                }
                p = ws(d, p);
                if (d[p] == ',') p = ws(d, p + 1); else if (d[p] != '}') return fail();
            }
            for (Object o : Json.arr(rest.get("playlists"))) {
                Map<String, Object> x = Json.obj(o);
                if (x == null) continue;
                Playlist pl = new Playlist(free(Json.str(x.get("name"), ""), null));
                Set<Track> in = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
                for (Object q : Json.arr(x.get("tracks"))) { Track t = byPath.get(new File(String.valueOf(q)).getPath()); if (t != null && in.add(t)) pl.tracks.add(t); }
                playlists.add(pl);
            }
            view = byName(Json.str(rest.get("view"), ""));
            dirty = true;
            return true;
        } catch (IndexOutOfBoundsException e) {              // the text ends in the middle
            return fail();
        }
    }
    private static boolean fail() { reset(); return false; }
    private static int ws(byte[] d, int p) { while (p < d.length && (d[p] == ' ' || d[p] == '\n' || d[p] == '\r' || d[p] == '\t')) p++; return p; }
    /** the place after the JSON value that starts at p */
    private static int skip(byte[] d, int p) {
        byte c = d[p];
        if (c == '"') {
            for (p++; d[p] != '"'; p++) if (d[p] == '\\') p++;
            return p + 1;
        }
        if (c == '{' || c == '[') {
            int depth = 0;
            for (;; p++) {
                c = d[p];
                if (c == '"') { for (p++; d[p] != '"'; p++) if (d[p] == '\\') p++; }
                else if (c == '{' || c == '[') depth++;
                else if (c == '}' || c == ']') { if (--depth == 0) return p + 1; }
            }
        }
        while (p < d.length && d[p] != ',' && d[p] != '}' && d[p] != ']' && d[p] != ' ' && d[p] != '\n' && d[p] != '\r' && d[p] != '\t') p++;
        return p;
    }
    /** the window closes: everything on the disk, the waveform file closed */
    static void close() {
        flushWait(60000);
        try { if (waves != null) { waves.force(true); waves.close(); waves = null; } } catch (IOException e) { /* nothing more to do */ }
    }
}
