# Java window, part 11 (15.3): a large library. The library is made by tests/gen_library.py (no analysis of N files);
# run through tests/jbig.sh N.  J11_PHASE=1 work with it, 2 = after a restart.
import sys, os, json, time, struct, subprocess; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
PHASE = int(os.environ.get("J11_PHASE", "1")); N = int(os.environ.get("J11_N", "20000")); T0 = time.time()
j = J(wait=240); check = j.check
assert j.wait(lambda: j.st()["ready"], 240, 0.2), "window not ready"
start = time.time() - T0
CFG = "/tmp/jt/cfg/"; R = {}
def timed(c, **kw):
    t = time.time(); r = j(c, **kw); return r, (time.time() - t) * 1000
def lag(sec=1.2):                       # the longest stand-still of the event thread since the last call, ms
    time.sleep(sec); return j("perf")["lagMaxMs"]
def col(b, c): i = b["cols"].index(c); return [r[i] for r in b["rows"]]
def rss():                               # memory of the Java process, MB (Linux)
    try:
        best = -1
        for pid in subprocess.check_output(["pgrep", "-f", "djm.Main"]).decode().split():
            try: best = max(best, int([l for l in open("/proc/%s/status" % pid) if l.startswith("VmRSS")][0].split()[1]) // 1024)
            except Exception: pass
        return best
    except Exception: return -1
K = int(os.environ.get("J11_SCALE", "1"))            # Wine: the same checks with longer limits

if PHASE == 0:              # only library.json of 12.5 is there (made with --old): it is taken over at this start
    import hashlib
    L = j("lib", brief=True); lg = "\n".join(j.st(log=40)["log"]); OLD = CFG + "library.json"
    check("old library: all %d tracks and 20 playlists are taken over at the first start" % N, L["n"] == N and L["playlists"] == 20 and "перенесена в новый формат" in lg, "%s" % L)
    check("old library: the start with the take-over stays below 60 s", start < 60 * K, "%.1f s" % start)
    f = j("flush"); S = json.load(open(CFG + "collection.json", encoding="utf-8"))
    check("old library: collection.json has every track and every playlist of 200 tracks", f["ok"] and len(S["tracks"]) == N and [len(p["tracks"]) for p in S["playlists"]] == [min(200, N)] * 20, str(len(S["tracks"])))
    # the waveforms, value for value: track k of library.json against the record in collection.wave
    import re
    raw = open(OLD, "rb").read(); h0 = hashlib.sha256(raw).hexdigest(); ok = True; W = open(CFG + "collection.wave", "rb")
    for k in (0, 1, N // 3, N - 1):
        t = S["tracks"][k]; m = re.search(rb'"path":"' + re.escape(t["path"].encode()) + rb'".*?"peaks":\[([0-9,]*)\]', raw)
        W.seek(16 + t["wave"] * 1128); rec = struct.unpack(">q560H", W.read(1128))
        ok = ok and rec[0] == t["id"] and list(rec[1:]) == [int(x) for x in m.group(1).split(b",")] and j("wave", i=k)["peaks"] == list(rec[1:])
    check("old library: the waveforms are the same numbers as in library.json", ok, "")
    b = j("browse", status="нужен анализ"); check("old library: tracks that 12.4 left without key and loudness are marked «нужен анализ»", b["n"] == len([i for i in range(N) if i % 97 == 0]), str(b["n"]))
    j("pl", do="create", name="После переноса"); j("flush")
    check("old library: library.json is not changed by the take-over or by later saves", hashlib.sha256(open(OLD, "rb").read()).hexdigest() == h0, "")
    print("   start with take-over %.1f s, library.json %.0f MB -> collection.json %.1f MB + collection.wave %.0f MB, heap %d MB, process %d MB" % (start, len(raw) / 1048576, os.path.getsize(CFG + "collection.json") / 1048576, os.path.getsize(CFG + "collection.wave") / 1048576, j("browse")["heapMb"], rss()))
    sys.exit(0 if j.done() else 1)

if PHASE == 1:
    L = j("lib", brief=True); R["start_s"] = round(start, 1)
    check("start: all %d tracks and the 20 playlists are there" % N, L["n"] == N and L["playlists"] == 20, str(L))
    check("start: the window is ready within 20 s", start < 20 * K, "%.1f s" % start)
    j("perf"); b = j("browse"); R["pass_ms"] = round(b["ms"], 1)
    check("list: one pass through the whole collection (no search) takes less than 100 ms", b["n"] == N and b["ms"] < 100 * K, "%.1f ms" % b["ms"])
    check("list: the count line tells the number of tracks", str(N) in b["count"], b["count"])
    # ---- search
    def hay(i):                                     # what the search looks through for track i of tests/gen_library.py (without the genre)
        f = "track%06d.wav" % i
        if i % 11 == 0: return ["track%06d" % i, f]
        a = ("артист %d" if i % 5 == 0 else "artist %d") % (i % 997)
        return [a + " — title %d" % i, "title %d" % i, a, "album %d" % (i % 2000), str(1990 + i % 35), f]
    def want(*words): return [i for i in range(N) if all(any(w in h for h in hay(i)) for w in words)]
    b, ms = timed("browse", q="title 1234", rows=N); R["search_ms"] = round(b["ms"], 1); wn = want("title", "1234")
    check("search: «title 1234» = the tracks that have both words somewhere (title, artist, album, year, file name)", b["n"] == len(wn) and col(b, "n") == [str(i + 1) for i in wn] and b["ms"] < 150 * K, "%d rows, %.1f ms (want %d)" % (b["n"], b["ms"], len(wn)))
    b = j("browse", q='"title 1234"', rows=N); wn = want("title 1234")
    check("search: in double quotes the words must stand together", 0 < b["n"] == len(wn) and all(x.startswith("Title 1234") for x in col(b, "title")), "%d (want %d)" % (b["n"], len(wn)))
    b = j("browse", q="артист deep", rows=N); gi = b["cols"].index("genre"); ai = b["cols"].index("artist")
    check("search: two words in different fields (Cyrillic artist + genre) must both be found", b["n"] > 0 and all("Артист" in r[ai] and "Deep" in r[gi] for r in b["rows"]), str(b["n"]))
    b = j("browse", q="album 1777 2012", rows=N); wn = want("album", "1777", "2012")
    check("search: album and year are searched too", 0 < b["n"] == len(wn), "%d (want %d)" % (b["n"], len(wn)))
    b = j("browse", q="set004"); check("search: a part of the path below the folder name is not searched, the file name is", b["n"] == 0 and j("browse", q="track000011.")["n"] == 1, str(b["n"]))
    j("browse", q="")
    # ---- typing: the event thread must not stand still
    j("perf")
    for s in ["t", "ti", "tit", "titl", "title", "title 9", "title 99", ""]: j("query", q=s)
    R["lag_typing_ms"] = round(lag()); check("search: typing eight letters never holds the window for 250 ms", R["lag_typing_ms"] < 250 * K, "%d ms" % R["lag_typing_ms"])
    # ---- order
    for c in ("title", "artist", "album", "dur", "bpm", "key", "genre", "lufs", "fmt", "status"):
        b = j("browse", sort=c, desc=False); R["sort_%s_ms" % c] = round(b["ms"])
    check("order: every column orders all %d tracks in less than 700 ms" % N, all(R["sort_%s_ms" % c] < 700 * K for c in ("title", "artist", "album", "dur", "bpm", "key", "genre", "lufs", "fmt", "status")), str({c: R["sort_%s_ms" % c] for c in ("title", "bpm", "key")}))
    b = j("browse", sort="bpm", desc=False, rows=300); v = [float(x.split()[0]) for x in col(b, "bpm")]
    check("order by BPM: ascending", v == sorted(v) and len(v) == 300 and b["heads"][b["cols"].index("bpm")].endswith("▲"), str(v[:5]))
    b = j("browse", sort="bpm", desc=True, rows=300); v = [float(x.split()[0]) for x in col(b, "bpm")]
    check("order by BPM: descending", v == sorted(v, reverse=True) and v[0] > 170, str(v[:5]))
    b = j("browse", sort="lufs", desc=False, rows=N); v = col(b, "lufs"); k = [x for x in v if x not in ("", "—")]
    check("order by loudness: tracks without a value come last", len(k) < N and all(x in ("", "—") for x in v[len(k):]) and [float(x.replace("−", "-")) for x in k] == sorted(float(x.replace("−", "-")) for x in k), "%d with a value" % len(k))
    b = j("browse", sort="", desc=False, rows=5); check("order: back to the order of the list", col(b, "n") == ["1", "2", "3", "4", "5"] and b["sort"] == "", str(col(b, "n")))
    # ---- filters
    b = j("browse", genre="Techno", rows=N); R["filter_ms"] = round(b["ms"], 1)
    check("filter: genre", 0 < b["n"] < N / 5 and set(col(b, "genre")) == {"Techno"} and ("Показано %d из %d" % (b["n"], N)) in b["count"], "%d %s" % (b["n"], b["count"]))
    n1 = b["n"]; b = j("browse", key="8A", bpmLo=120, bpmHi=130, rows=N)
    check("filter: genre + key + BPM from – to narrow together", 0 < b["n"] < n1 and all(x.startswith("8A") for x in col(b, "key")) and all(120 <= float(x.split()[0]) <= 130 for x in col(b, "bpm")), str(b["n"]))
    b = j("browse", genre="", key="", bpmLo=0, bpmHi=0, status="нужен анализ", rows=N); check("filter: analysis status", b["n"] == len([i for i in range(N) if i % 97 == 0]) and set(col(b, "status")) == {"нужен анализ"}, str(b["n"]))
    b = j("pl", press="fReset"); b = j("browse"); check("filter: «Сброс» shows everything again", b["n"] == N and b["status"] == "" and b["q"] == "", str(b["n"]))
    check("filter: the genre list offers the genres of the collection with their numbers", len(b["genres"]) == 13 and b["genres"][0] == "Все жанры" and any(g.startswith("Techno  (") for g in b["genres"]), str(b["genres"][:4]))
    # ---- a change: nothing may hold the window, the file is written by another thread
    j("perf"); r, ms = timed("pl", do="create", name="Большой список"); R["pl_create_ms"] = round(ms)
    R["lag_change_ms"] = round(lag(2.5)); check("change: a new playlist never holds the window for 300 ms (12.5: 1.2 s with 10 000 tracks)", R["lag_change_ms"] < 300 * K, "%d ms" % R["lag_change_ms"])
    r, ms = timed("pl", do="add", name="Большой список", tracks=list(range(0, N, 4))); R["pl_add_ms"] = round(ms)
    check("change: %d tracks into a playlist in one step, less than 1.5 s" % len(range(0, N, 4)), ms < 1500 * K, "%d ms" % ms)
    f, ms = timed("flush"); R["flush_ms"] = round(ms)
    check("save: the collection is on the disk, no error", f["ok"] and f["saveErr"] == "null", str(f))
    S = json.load(open(CFG + "collection.json", encoding="utf-8")); R["file_mb"] = round(os.path.getsize(CFG + "collection.json") / 1048576, 1)
    check("save: the file is one JSON text with all tracks and 21 playlists", len(S["tracks"]) == N and len(S["playlists"]) == 21 and S["playlists"][20]["name"] == "Большой список" and len(S["playlists"][20]["tracks"]) == len(range(0, N, 4)), "%d / %d" % (len(S["tracks"]), len(S["playlists"])))
    check("save: the file of the session before is kept as collection.json.bak", os.path.isfile(CFG + "collection.json.bak") and json.load(open(CFG + "collection.json.bak", encoding="utf-8"))["app"] == "gen_library", "")
    # ---- waveform of a track in the middle, read from the waveform file
    mid = N // 2 + 7; W = open(CFG + "collection.wave", "rb"); W.seek(16 + S["tracks"][mid]["wave"] * 1128); rec = struct.unpack(">q560H", W.read(1128))
    check("waveform: the deck gets the 560 values of the track from collection.wave", rec[0] == S["tracks"][mid]["id"] and j("wave", i=mid)["peaks"] == list(rec[1:]), str(rec[:4]))
    # ---- removal of many tracks at once
    j("browse", status="файл не найден"); gone0 = j("browse")["n"]
    j("browse", status="", q="title 3"); b = j("browse"); n3 = b["n"]; j("pl", rows=list(range(n3)))
    j("perf"); r, ms = timed("pl", press="del"); R["remove_ms"] = round(ms); R["removed"] = n3
    L = j("lib", brief=True); check("removal: %d found tracks leave the library in one step, less than 2 s" % n3, L["n"] == N - n3 and ms < 2000 * K, "%d ms, %d left" % (ms, L["n"]))
    j("browse", q=""); f = j("flush"); S = json.load(open(CFG + "collection.json", encoding="utf-8"))
    ids = {t["id"] for t in S["tracks"]}
    check("removal: the tracks are out of the file and out of every playlist", len(S["tracks"]) == N - n3 and all(set(p["tracks"]) <= ids for p in S["playlists"]), str(len(S["tracks"])))
    R["heap_mb"] = round(j("browse")["heapMb"]); R["rss_mb"] = rss()
    check("memory: the program holds the collection in less than 400 MB of its 512 MB", R["heap_mb"] < 400, "%d MB heap, %d MB of the process" % (R["heap_mb"], R["rss_mb"]))
    json.dump({"n": L["n"], "lists": [len(p["tracks"]) for p in S["playlists"]], "R": R}, open("/tmp/jt/j11.json", "w"))
    print("   " + json.dumps(R, ensure_ascii=False))
    sys.exit(0 if j.done() else 1)

before = json.load(open("/tmp/jt/j11.json")); L = j("lib", brief=True)
check("restart: the collection is back as it was left (%d tracks, 21 playlists)" % before["n"], L["n"] == before["n"] and L["playlists"] == 21, str(L))
P = j("pl", do="show", name="Большой список"); b = j("browse")
check("restart: the large playlist has its tracks", b["total"] == before["lists"][20] and b["n"] == b["total"], "%d" % b["total"])
check("restart: within 20 s", start < 20 * K, "%.1f s" % start)
print("   start %.1f s, heap %d MB, process %d MB" % (start, b["heapMb"], rss()))
sys.exit(0 if j.done() else 1)
