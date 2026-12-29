"""Makes a library of N tracks for tests of the browser, without analysing N files.

    python3 tests/gen_library.py N CFG_DIR [--old] [--files DIR SRC] [--lists K]

  CFG_DIR        where the program keeps its settings (collection.json / collection.wave are written there)
  --old          writes library.json the way 12.5 did (560 numbers of waveform per track, playlists by path) instead
  --files D SRC  every track gets a file of its own: a hard link to SRC inside D (no extra disk space).
                 Without it the paths do not exist and every track shows as "file not found".
  --lists K      K playlists of 200 tracks each (default 20)
  --seen PREFIX  the folder D as the tested program names it (Wine: Z:/tmp/jt/big)
The values are made from a fixed seed, so two runs give the same library.
"""
import json, os, sys, random
import numpy as np

a = sys.argv[1:]; N = int(a[0]); CFG = a[1]
OLD = "--old" in a
FILES = a[a.index("--files") + 1:a.index("--files") + 3] if "--files" in a else None
K = int(a[a.index("--lists") + 1]) if "--lists" in a else 20
random.seed(1); rng = np.random.default_rng(1)
GEN = ["House", "Deep House", "Tech House", "Techno", "Drum & Bass", "Trance", "Hip-Hop", "Disco", "Ambient", "Dubstep", "Поп", "Рок"]
KEYS = ["Abm", "B", "Ebm", "F#", "Bbm", "Db", "Fm", "Ab", "Cm", "Eb", "Gm", "Bb", "Dm", "F", "Am", "C", "Em", "G", "Bm", "D", "F#m", "A", "Dbm", "E"]
EXT = ["mp3", "flac", "wav", "m4a", "ogg", "aiff"]
os.makedirs(CFG, exist_ok=True)
if FILES:
    os.makedirs(FILES[0], exist_ok=True); st = os.stat(FILES[1]); size, mtime = st.st_size, int(st.st_mtime * 1000)
else:
    size, mtime = 7340032, 1700000000000
root = FILES[0] if FILES else "/no/such/music"
SEEN = a[a.index("--seen") + 1] if "--seen" in a else root

def track(i):
    ext = "wav" if FILES else EXT[i % len(EXT)]
    p = "%s/set%03d/track%06d.%s" % (root, i // 500, i, ext)
    if FILES:
        os.makedirs(os.path.dirname(p), exist_ok=True)
        if not os.path.exists(p): os.link(FILES[1], p)
        p = SEEN + p[len(root):]
        if "\\" in SEEN or SEEN[1:2] == ":": p = p.replace("/", "\\")
    n = random.randrange(1, 13); m = random.choice("AB"); artist = ("Артист %d" if i % 5 == 0 else "Artist %d") % (i % 997)
    tags = {"title": "Title %d" % i, "artist": artist, "album": "Album %d" % (i % 2000), "genre": GEN[random.randrange(len(GEN))], "year": str(1990 + i % 35)}
    if i % 11 == 0: tags = {}                                   # some files have no tags at all
    t = {"path": p, "size": size, "mtime": mtime, "name": (artist + " — Title %d" % i) if tags else "track%06d" % i, "bpm": round(random.uniform(80, 175), 1), "dur": random.randint(120, 480),
         "sr": 44100, "ch": 2, "cue": 0.1, "an": 2, "key": KEYS[(n - 1) * 2 + (m == "B")], "cam": "%d%s" % (n, m), "keyConf": 0.4, "lufs": round(random.uniform(-16, -6), 1), "peakDb": -0.3, "tags": tags}
    if i % 97 == 0: t["an"] = 0; t["key"] = t["cam"] = ""; t["lufs"] = t["peakDb"] = None; t["keyConf"] = 0      # as 12.4 left them
    return t

dump = lambda o: json.dumps(o, ensure_ascii=False, separators=(",", ":"))
picks = [sorted(random.sample(range(N), min(200, N))) for _ in range(K)]
if OLD:
    with open(CFG + "/library.json", "w", encoding="utf-8") as f:
        f.write('{"v":1,"tracks":[')
        paths = []
        for i in range(N):
            t = track(i); paths.append(t["path"]); t["peaks"] = [int(x) for x in rng.integers(0, 1001, 560)]
            f.write(("," if i else "") + dump(t))
        f.write('],"playlists":' + dump([{"name": "PL %d" % k, "tracks": [paths[i] for i in picks[k]]} for k in range(K)]) + ',"view":""}')
    for n in ("collection.json", "collection.json.bak", "collection.wave"):
        if os.path.exists(CFG + "/" + n): os.remove(CFG + "/" + n)
    out = CFG + "/library.json"
else:
    with open(CFG + "/collection.json", "w", encoding="utf-8") as f:
        f.write(dump({"v": 2, "app": "gen_library", "nextId": N + 1, "view": "", "count": N})[:-1] + ',"tracks":[\n')
        for i in range(N):
            t = track(i); t["id"] = i + 1; t["wave"] = i; t["added"] = 1790000000000 + i * 1000
            f.write(dump(t) + ("," if i + 1 < N else "") + "\n")
        f.write('],"playlists":[\n')
        for k in range(K): f.write(dump({"name": "PL %d" % k, "tracks": [i + 1 for i in picks[k]]}) + ("," if k + 1 < K else "") + "\n")
        f.write("]}\n")
    w = np.zeros(N, dtype=[("id", ">i8"), ("p", ">u2", (560,))])
    w["id"] = np.arange(1, N + 1); w["p"] = rng.integers(0, 1001, (N, 560))
    with open(CFG + "/collection.wave", "wb") as f:
        f.write(b"MRDWAVE1" + (560).to_bytes(4, "big") + bytes(4)); w.tofile(f)
    if os.path.exists(CFG + "/library.json"): os.remove(CFG + "/library.json")
    out = CFG + "/collection.json"
if not os.path.exists(CFG + "/settings.json"): json.dump({}, open(CFG + "/settings.json", "w"))
print("%d tracks, %s %.1f MB" % (N, os.path.basename(out), os.path.getsize(out) / 1048576))
