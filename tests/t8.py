# part 8 (12.5): HTML panel (the surface of the Android version) - key, loudness, tags; a whole folder at once.
# Starts its own engine (port 8831) because it must restart it.
import os, subprocess, shutil, time, json, urllib.request, sys
D = "/tmp/t8"; PORT = 8831; LIBDIR = D + "/data/panel-library"
os.environ["DJM_URL"] = "http://127.0.0.1:%d/" % PORT; os.environ["DJM_LIB"] = LIBDIR
BIN = os.environ.get("DJM_BIN", os.path.expanduser("~/.cache/rs/target-12.5/debug/djm800"))
shutil.rmtree(D, ignore_errors=True); os.makedirs(D + "/rec"); os.makedirs(D + "/folder/sub")
def engine():
    p = subprocess.Popen([BIN, "--null", "--no-ui", "--keep", "--port", str(PORT), "--rec-dir", D + "/rec", "--data-dir", D + "/data"], stdout=open(D + "/log", "a"), stderr=subprocess.STDOUT, cwd=D)
    for i in range(100):
        try: urllib.request.urlopen("http://127.0.0.1:%d/lib/info" % PORT, timeout=1).read(); return p
        except Exception: time.sleep(0.1)
    raise RuntimeError("engine did not start")
proc = engine()
from lib import *
try:
    t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
    READY = "typeof EN!=='undefined' && EN.open && typeof LIB!=='undefined' && LIB.ready && EN.stats"
    pg.wait_for_function(READY, timeout=15000); pg.click(".tab[data-tab=lib]"); w(200)
    stats = lambda: (w(150), ev("({tracks:EN.stats.tracks, analysed:EN.stats.analysed})"))[1]
    TR = "Object.fromEntries(library.map(t=>[t.file?t.file.name:t.name,{name:t.name,bpm:t.bpm,key:t.buffer.key,cam:t.buffer.camelot,lufs:t.buffer.lufs,peak:t.buffer.peakDb,tags:t.buffer.tags,an:t.buffer.an}]))"
    rowtext = lambda name: pg.locator("#library .libItem").nth(ev("libList().findIndex(t=>t.name===%s)" % json.dumps(name))).locator(".meta").inner_text()
    FILES = ["tagged.mp3", "tagged.flac", "tagged.m4a", "tagged.ogg", "wrongtag.mp3", "key-F#m.wav", "loud-20.wav", "loud-8.wav"]
    pg.set_input_files("#fileInput", [M + f for f in FILES]); pg.wait_for_function("library.length>=8", timeout=90000); w(500); X = ev(TR)
    a = X["tagged.mp3"]
    check("tags (MP3): title, artist (Cyrillic), album, genre, year, BPM, key", a["tags"].get("title") == "Night Drive" and a["tags"].get("artist") == "Тест Артист" and a["tags"].get("album") == "Album One" and a["tags"].get("year") == "2021" and a["tags"].get("bpm") == 128 and a["tags"].get("key") == "Am", str(a["tags"]))
    check("tags: tracks are named «artist — title»; without tags by the file name", [X[f]["name"] for f in FILES[:6]] == ["Тест Артист — Night Drive", "Flac Artist — Flac Song", "Mp4 Artist — Mp4 Song", "Ogg Artist — Ogg Song", "Wrong Tag", "key-F#m"], str([X[f]["name"] for f in FILES[:6]]))
    check("key: found from the sound (Am, F#m, Eb) in MP3, FLAC, M4A, OGG, WAV", [(X[f]["key"], X[f]["cam"]) for f in FILES[:6]] == [("Am", "8A"), ("F#m", "11A"), ("Eb", "5B"), ("Eb", "5B"), ("Am", "8A"), ("F#m", "11A")], str([(X[f]["key"], X[f]["cam"]) for f in FILES[:6]]))
    check("loudness: reference tones read -20.0 and -8.0 LUFS", abs(X["loud-20.wav"]["lufs"] + 20) < 0.11 and abs(X["loud-8.wav"]["lufs"] + 8) < 0.11, "%s %s" % (X["loud-20.wav"]["lufs"], X["loud-8.wav"]["lufs"]))
    r1 = rowtext("Тест Артист — Night Drive"); r2 = rowtext("Wrong Tag"); r3 = rowtext("loud-20")
    check("row: length, BPM, key (Camelot + name) and loudness are shown", "128 BPM" in r1 and "8A · Am" in r1 and "−18.0 LUFS" in r1 and "−20.0 LUFS" in r3, r1)
    check("row: tags that disagree with the analysis are shown beside it", "128 BPM (тег 64)" in r2 and "8A · Am (тег 9A)" in r2, r2)
    pg.fill("#searchLib", "11a"); w(100); s1 = ev("libList().map(t=>t.name)"); pg.fill("#searchLib", ""); w(100)
    check("search: a Camelot code finds the tracks of that key", sorted(s1) == ["Flac Artist — Flac Song", "key-F#m"], str(s1))
    check("no button «Анализ» while every track has the full analysis", pg.is_hidden("#libAnBtn"), "")
    # ---- a whole folder
    for f, to in (("key-Eb.wav", "b-song.wav"), ("key-Am.wav", "sub/a-song.wav"), ("kick126.flac", "sub/c-song.flac")): shutil.copy(M + f, D + "/folder/" + to)
    open(D + "/folder/cover.jpg", "wb").write(b"not music"); open(D + "/folder/sub/notes.txt", "w").write("x")
    check("folder: the button «+ ПАПКА» is there", pg.is_visible("#folderBtn") and pg.inner_text("#folderBtn") == "+ ПАПКА", "")
    with pg.expect_file_chooser() as fc: pg.click("#folderBtn")
    ch = fc.value; isdir = ev("document.getElementById('folderInput').webkitdirectory")
    try: ch.set_files(D + "/folder")
    except Exception as e: print("    (this browser driver cannot hand over a folder: %s) - the files of the folder are handed over instead" % str(e)[:80]); ch.set_files([D + "/folder/b-song.wav", D + "/folder/cover.jpg", D + "/folder/sub/a-song.wav", D + "/folder/sub/c-song.flac", D + "/folder/sub/notes.txt"])
    pg.wait_for_function("LIB.adding&&LIB.adding.total>=3", timeout=20000); prog = pg.inner_text("#libMem")
    pg.wait_for_function("library.length>=11&&!LIB.adding", timeout=60000); w(600); n = ev("library.map(t=>t.name)")
    check("folder: the progress is shown while the files come in («Добавление: n из 3») and goes away afterwards", "Добавление: " in prog and " из 3" in prog and "Добавление" not in pg.inner_text("#libMem"), prog)
    check("folder: the chooser asks for a folder; its sound files (also of sub-folders) arrive, other files are skipped", isdir and len(n) == 11 and set(n[8:]) == {"b-song", "a-song", "c-song"}, str(n[8:]))
    check("folder: the Android app is asked for its folder chooser when the page runs inside it", ev("(()=>{ let asked=0, opened=0; window.DJM={pickFolder(){asked++;}}; const fi=document.getElementById('fileInput'), c=fi.click; fi.click=()=>{opened++;}; document.getElementById('folderBtn').click(); fi.click=c; delete window.DJM; return [asked,opened]; })()") == [1, 1], "")
    # ---- restart with the library as it is
    ev("libFlush()"); w(400); before = ev(TR)
    proc.terminate(); proc.wait(10); proc = engine(); pg.reload(); pg.wait_for_function(READY, timeout=20000); pg.click(".tab[data-tab=lib]"); w(300); s = stats()
    check("restart: names, key, loudness and tags are back; nothing analysed or decoded", ev(TR) == before and s["analysed"] == 0 and s["tracks"] == 0, str(s))
    # ---- the library as 12.4 wrote it: no key / loudness / tags, names by file
    P = LIBDIR + "/panel.json"; S = json.load(open(P, encoding="utf-8"))
    for x in S["tracks"]:
        for k in ("an", "keyName", "cam", "keyConf", "lufs", "peakDb", "tags"): x.pop(k, None)
        x["name"] = x["file"]["name"].rsplit(".", 1)[0]
    proc.terminate(); proc.wait(10); json.dump(S, open(P, "w", encoding="utf-8")); proc = engine(); pg.reload(); pg.wait_for_function(READY, timeout=20000); pg.click(".tab[data-tab=lib]"); w(300)
    X = ev(TR); check("old library (12.4): tracks are there without key and loudness; the button says «Анализ: 11»", all(v["an"] == 0 and v["cam"] == "" and v["lufs"] is None for v in X.values()) and pg.inner_text("#libAnBtn") == "Анализ: 11" and pg.is_visible("#libAnBtn"), pg.inner_text("#libAnBtn"))
    ev("loadTrack(A, library.find(t=>t.file.name==='key-F#m.wav'))"); pg.wait_for_function("A.track&&!A.pending", timeout=30000); w(200); X = ev(TR); s = stats()
    check("old library: a track gets its key and loudness when it is loaded into a deck", X["key-F#m.wav"]["cam"] == "11A" and X["key-F#m.wav"]["lufs"] is not None and s["analysed"] == 1 and s["tracks"] == 1 and pg.inner_text("#libAnBtn") == "Анализ: 10", "%s %s" % (X["key-F#m.wav"], s))
    pg.click("#libAnBtn"); pg.wait_for_function("!LIB.filling && libLacking().length===0", timeout=90000); w(400); X = ev(TR); s = stats()
    check("old library: the button fills in the other ten; names come from the tags", X == before and pg.is_hidden("#libAnBtn"), str({k: v["name"] for k, v in X.items() if v != before.get(k)}))
    check("old library: eleven analyses, and the engine keeps no decoded sound for the button (only the deck track)", s["analysed"] == 11 and s["tracks"] == 1, str(s))
    S = json.load(open(P, encoding="utf-8")); check("file: key, loudness and tags of all 11 tracks are saved", len(S["tracks"]) == 11 and all(x.get("an") == 2 and "tags" in x and x.get("cam") is not None for x in S["tracks"]), "")
    pg.locator("#tab-lib").screenshot(path=D + "/library.png")
    t.done("PART 8")
finally:
    proc.terminate()
