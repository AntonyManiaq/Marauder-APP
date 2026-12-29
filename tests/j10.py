# Java window, part 10 (15.3): the music browser - columns, order, search, filters, what is kept, what happens to broken files
#   J10_PHASE=1  a new library       2  after a restart       3  collection.json cut in the middle       4  no usable file at all
import sys, os, json, shutil, time, struct; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
PHASE = int(os.environ.get("J10_PHASE", "1"))
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
SRC = "/tmp/media/"; LOC = "/tmp/jt/m10/"; SEEN = TP + "m10/"; CFG = "/tmp/jt/cfg/"
USUAL = ["n", "title", "artist", "album", "dur", "bpm", "key", "genre", "lufs", "fmt", "status", "deck"]
br = lambda **kw: j("browse", **kw)
def col(b, c): i = b["cols"].index(c); return [r[i] for r in b["rows"]]
def base(p): return p.replace("\\", "/").split("/")[-1]
def settle(n, t=120):
    ok = j.wait(lambda: j("lib", brief=True)["n"] >= n, t, 0.2); w(400); return ok
def logs(): return "\n".join(j.st(log=60)["log"])
def saved(): j("flush"); return json.load(open(CFG + "collection.json", encoding="utf-8"))

if PHASE == 1:
    shutil.rmtree(LOC, ignore_errors=True); os.makedirs(LOC)
    FILES = ["tagged.mp3", "tagged.flac", "tagged.m4a", "tagged.ogg", "wrongtag.mp3", "key-Am.wav", "key-Eb.wav", "key-F#m.wav", "kick126.wav", "loud-8.wav", "loud-20.wav", "sine1k.mp3", "lohi.wav"]
    for n in FILES: shutil.copy(SRC + n, LOC + n)
    b = br()
    check("columns: a new installation shows every field but the location", b["cols"] == USUAL and b["heads"] == ["#", "Название", "Исполнитель", "Альбом", "Длина", "BPM", "Тональность", "Жанр", "LUFS", "Формат", "Анализ", "Дека"], str(b["cols"]))
    j("add", files=[SEEN + n for n in FILES]); check("add: thirteen files arrive", settle(13), str(j("lib", brief=True)))
    j.wait(lambda: j.st()["A"]["name"] != "" and j.st()["B"]["name"] != "", 20); w(300)
    b = br(); row = {base(t["path"]): r for t, r in zip(j("lib")["lib"], b["rows"])}; c = b["cols"].index
    r = row["tagged.mp3"]
    check("fields: title, artist, album and genre of the tags stand in their own columns", [r[c("title")], r[c("artist")], r[c("album")], r[c("genre")]] == ["Night Drive", "Тест Артист", "Album One", "House"], str(r))
    check("fields: length, BPM, key, loudness, format and analysis status", r[c("dur")] == "00:24" and r[c("bpm")] == "128" and r[c("key")].startswith("8A") and r[c("lufs")].startswith("−1") and r[c("fmt")] == "MP3 · 160 kbps" and r[c("status")] == "готов", str(r))
    check("fields: a file without tags shows its file name as the title, the other tag fields stay empty", row["key-Am.wav"][c("title")] == "key-Am" and row["key-Am.wav"][c("artist")] == "" and row["key-Am.wav"][c("genre")] == "" and row["key-Am.wav"][c("fmt")].startswith("WAV · 1411"), str(row["key-Am.wav"]))
    check("fields: the two decks show in the last column", sorted(x.strip() for x in col(b, "deck") if x.strip()) == ["A", "B"], str(col(b, "deck")))
    # ---- column chooser
    b = br(show="path"); check("columns: the location can be switched on and comes at its usual place", b["cols"] == USUAL[:10] + ["path", "status", "deck"] and base(col(b, "path")[0]) == "tagged.mp3", str(b["cols"]))
    b = br(hide="album"); check("columns: a column can be switched off", "album" not in b["cols"] and len(b["cols"]) == 12, str(b["cols"]))
    b = br(cols=["title", "bpm", "key", "genre", "status"]); check("columns: any set in any order", b["cols"] == ["title", "bpm", "key", "genre", "status"] and len(b["rows"][0]) == 5, str(b["cols"]))
    b = br(cols=["n", "title", "artist", "genre", "bpm", "key", "lufs", "dur", "fmt", "status", "path"])
    # ---- order
    b = br(click="title"); t = col(b, "title")
    check("order: a click on «Название» orders A → Z without regard to capitals, the head shows ▲", t == sorted(t, key=str.lower) and b["sort"] == "title" and not b["desc"] and b["heads"][1] == "Название  ▲", str(t))
    b = br(click="title"); t2 = col(b, "title"); check("order: a second click turns it round (▼)", t2 == sorted(t, key=str.lower, reverse=True) and b["desc"] and b["heads"][1] == "Название  ▼", str(t2))
    b = br(click="title"); check("order: a third click gives the order of the list back", b["sort"] == "" and col(b, "n") == [str(i) for i in range(1, 14)], str(col(b, "n")))
    b = br(sort="genre"); g = col(b, "genre"); check("order by genre: tracks without a genre come last", g[:2] == ["House", "Techno"] and set(g[2:]) == {""}, str(g))
    b = br(sort="genre", desc=True); g = col(b, "genre"); check("order by genre, descending: … and still last", g[:2] == ["Techno", "House"] and set(g[2:]) == {""}, str(g))
    b = br(sort="key"); k = [x.split(" ")[0] for x in col(b, "key")]; num = lambda x: int(x[:-1]) * 2 + (x[-1] == "B")
    check("order by key: round the Camelot wheel (1A, 1B, 2A …)", [num(x) for x in k] == sorted(num(x) for x in k) and len(set(k)) >= 4, str(k))
    for cid in ("artist", "dur", "bpm", "lufs", "fmt", "path", "status", "deck"): b = br(sort=cid)
    b = br(sort="dur", desc=True); d = col(b, "dur"); check("order by length", d == sorted(d, reverse=True) and d[0] > d[-1], str(d))
    # ---- the selection and the cursor belong to tracks
    b = br(sort=""); names = b["names"]; pick = [names.index("key-Eb"), names.index("Wrong Tag")]
    j("pl", rows=pick); s0 = j("pl")["selected"]; b = br(click="bpm"); s1 = j("pl")["selected"]
    check("order: the selected tracks stay selected when the order changes", sorted(s0) == ["Wrong Tag", "key-Eb"] and sorted(s1) == sorted(s0) and b["names"][b["cursor"]] == "Wrong Tag", "%s -> %s, cursor %s" % (s0, s1, b["names"][b["cursor"]]))
    b = br(sort="title", desc=True); i = b["names"].index("lohi"); j("pl", rows=[i]); j("pl", press="toA"); ok = j.wait(lambda: j.st()["A"]["name"] == "lohi", 20)
    check("order: «→ Deck A» loads the track of the selected row of the ordered list", ok, j.st()["A"]["name"])
    b = br(sort="")
    # ---- search over all fields
    q = lambda s: sorted(br(q=s)["names"])
    check("search: genre (12.5 found nothing)", q("house") == ["Тест Артист — Night Drive"] and q("techno") == ["Mp4 Artist — Mp4 Song"], str(q("house")))
    check("search: album and year", q("album one") == ["Тест Артист — Night Drive"] and "Тест Артист — Night Drive" in q("2021"), str(q("album one")))
    check("search: artist in Cyrillic, small letters", q("тест артист") == ["Тест Артист — Night Drive"], str(q("тест артист")))
    check("search: file name", q("wrongtag") == ["Wrong Tag"] and len(q(".flac")) == 1, str(q("wrongtag")))
    check("search: several words must all be found; a key code is found as the key", q("artist song") == ["Flac Artist — Flac Song", "Mp4 Artist — Mp4 Song", "Ogg Artist — Ogg Song"] and "key-Am" in q("8a") and "loud-8" not in q("8a"), str(q("8a")))
    b = br(q="nothing like this"); check("search: nothing found -> an empty list and «Показано 0 из 13»", b["n"] == 0 and "Показано 0 из 13" in b["count"], b["count"])
    # ---- filters
    b = br(q="", genre="House"); check("filter: genre", b["names"] == ["Тест Артист — Night Drive"] and "Показано 1 из 13" in b["count"], str(b["names"]))
    b = br(genre="", key="8A"); check("filter: key", sorted(b["names"]) == ["Wrong Tag", "key-Am", "Тест Артист — Night Drive"], str(b["names"]))
    b = br(key="", bpmLo=125, bpmHi=127); check("filter: BPM from – to", b["names"] == ["kick126"], str(b["names"]))
    b = br(bpmLo=0, bpmHi=0, q="artist", genre="Techno"); check("filter + search together", b["names"] == ["Mp4 Artist — Mp4 Song"], str(b["names"]))
    check("filter: the genre list holds the genres of the library with their numbers", b["genres"] == ["Все жанры", "House  (1)", "Techno  (1)"], str(b["genres"]))
    j("pl", press="fReset"); b = br(); check("filter: «Сброс» clears search and filters", b["n"] == 13 and b["q"] == "" and b["genre"] == "", str(b["n"]))
    # ---- playlists and the order of the list
    j("pl", do="create", name="Сет"); j("pl", do="add", name="Сет", tracks=[names.index(x) for x in ("lohi", "key-Am", "kick126", "Wrong Tag")]); p = j("pl", do="show", name="Сет"); b = br()
    check("playlist: «#» is the place inside the playlist; ▲ ▼ work in the order of the list", p["shown"] == ["lohi", "key-Am", "kick126", "Wrong Tag"] and col(b, "n") == ["1", "2", "3", "4"] and b["upEnabled"], str(p["shown"]))
    b = br(sort="title"); check("playlist: ▲ ▼ are off while the list is ordered by a column …", not b["upEnabled"] and col(b, "n") == ["2", "3", "1", "4"], str(col(b, "n")))
    b = br(sort="", q="k"); check("playlist: … or searched", not b["upEnabled"], "")
    b = br(q=""); j("pl", rows=[2]); p = j("pl", press="up"); check("playlist: … and on again without them", br()["upEnabled"] and p["shown"] == ["lohi", "kick126", "key-Am", "Wrong Tag"], str(p["shown"]))
    j("pl", do="show", name="")
    # ---- a file that disappears
    os.remove(LOC + "loud-20.wav"); j("pl", press="verify"); ok = j.wait(lambda: "Проверка файлов завершена: не найдено 1, изменено 0, всего 13" in logs(), 10); b = br(status="файл не найден")
    check("missing file: «Проверить файлы» finds it; the track stays, its status says «файл не найден», the filter shows it", ok and b["names"] == ["loud-20"] and col(b, "status") == ["файл не найден"], str(b["names"]))
    br(status="")
    # ---- saving goes wrong and comes right again
    os.makedirs(CFG + "collection.json.tmp"); j("pl", do="create", name="Не сохранится"); ok = j.wait(lambda: br()["saveErr"] != "null", 10); b = br()
    check("save error: the count line and the log say that the library was not saved", ok and "(!)" in b["count"] and "Библиотека не сохранена" in logs(), b["count"])
    S0 = json.load(open(CFG + "collection.json", encoding="utf-8")); check("save error: the file of before is still whole", len(S0["tracks"]) == 13 and all(p["name"] != "Не сохранится" for p in S0["playlists"]), "")
    os.rmdir(CFG + "collection.json.tmp"); f = j("flush"); S = json.load(open(CFG + "collection.json", encoding="utf-8")); b = br()
    check("save error: the next save succeeds and the note goes away", f["ok"] and [p["name"] for p in S["playlists"]] == ["Сет", "Не сохранится"] and "(!)" not in b["count"], "%s %s" % (f, b["count"]))
    # ---- removal: asked first (the test answers yes), slots of the waveform file are used again
    keep = j("wave", i=names.index("kick126")); slot = j("lib")["lib"][names.index("sine1k")]["wave"]
    b = br(); j("pl", rows=[names.index("sine1k"), names.index("key-F#m")]); j("pl", press="del"); S = saved()
    check("removal: two tracks leave the library, the file and the playlists", len(S["tracks"]) == 11 and j("lib", brief=True)["n"] == 11 and not any(base(t["path"]) in ("sine1k.mp3", "key-F#m.wav") for t in S["tracks"]), str(len(S["tracks"])))
    shutil.copy(SRC + "sweep.wav", LOC + "sweep.wav"); j("add", files=[SEEN + "sweep.wav"]); settle(12); L = j("lib")["lib"]; nw = [t for t in L if t["name"] == "sweep"][0]
    check("waveform file: the new track takes a record that became free; the other tracks keep theirs", nw["wave"] in (slot, [t for t in S0["tracks"] if base(t["path"]) == "key-F#m.wav"][0]["wave"]) and nw["peaks"] == 560 and j("wave", i=[t["name"] for t in L].index("kick126")) == keep, str(nw["wave"]))
    # ---- a file that is replaced by another one (seen at the next start)
    shutil.copy(SRC + "sweep.wav", LOC + "lohi.wav")
    br(cols=["title", "artist", "bpm", "key", "genre", "status", "path"]); br(sort="bpm", desc=True); S = saved(); st = json.load(open(CFG + "settings.json", encoding="utf-8"))
    check("settings: columns and order are written to the settings file", [x[0] for x in st.get("libCols", [])] == ["title", "artist", "bpm", "key", "genre", "status", "path"] and st.get("libSort") == "bpm" and st.get("libDesc") is True, str(st.get("libCols")))
    json.dump({"names": [t["name"] for t in j("lib")["lib"]], "shown": br()["names"], "lists": j("pl")["lists"]}, open("/tmp/jt/j10.json", "w"), ensure_ascii=False)
    j("shot", path=TP + "j10-browser.png", scale=1)
    sys.exit(0 if j.done() else 1)

before = json.load(open("/tmp/jt/j10.json"))
if PHASE == 2:
    b = br(); L = j("lib")["lib"]
    check("restart: the same tracks and playlists", [t["name"] for t in L] == before["names"] and j("pl")["lists"] == before["lists"], str(len(L)))
    check("restart: the chosen columns and the order are back", b["cols"] == ["title", "artist", "bpm", "key", "genre", "status", "path"] and b["sort"] == "bpm" and b["desc"] and b["names"] == before["shown"] and b["heads"][2] == "BPM  ▼", "%s %s" % (b["cols"], b["sort"]))
    st = {t["name"]: r for t, r in zip(L, br(sort="")["rows"])}; c = b["cols"].index("status")
    check("restart: the replaced file is marked «файл изменён», the deleted one «файл не найден», the rest «готов»", st["lohi"][c] == "файл изменён" and st["loud-20"][c] == "файл не найден" and st["kick126"][c] == "готов", str([st[x][c] for x in ("lohi", "loud-20", "kick126")]))
    check("restart: nothing was analysed for that", j("eng")["analysed"] == 0, str(j("eng")))
    i = [t["name"] for t in L].index("lohi"); j("load", deck="A", i=i); ok = j.wait(lambda: j("eng")["analysed"] == 1 and j.st()["A"]["name"] != "", 30); w(400); b = br(sort="")
    check("changed file: it is analysed again when it is loaded into a deck, then «готов»", ok and b["rows"][i][c] == "готов", str(b["rows"][i]))
    j("pl", do="create", name="Вторая сессия"); S = saved()
    check("backup: the file of the session before is kept as collection.json.bak", [p["name"] for p in json.load(open(CFG + "collection.json.bak", encoding="utf-8"))["playlists"]] == ["Сет", "Не сохранится"] and len(S["playlists"]) == 3, "")
    br(sort="bpm", desc=True)
    sys.exit(0 if j.done() else 1)

if PHASE == 3:              # tests/jrun_all.sh cut collection.json in the middle before this start
    L = j("lib")["lib"]; P = [p["name"] for p in j("pl")["lists"]]; lg = logs()
    check("broken file: the library comes from the copy of the session before", [t["name"] for t in L] == before["names"] and P == ["Сет", "Не сохранится"], "%d tracks, %s" % (len(L), P))
    check("broken file: the log says so and names the copy of the broken file", "повреждён" in lg and "collection.json.bak" in lg and os.path.isfile(CFG + "collection.json.bad"), lg[-300:])
    S = saved(); check("broken file: a whole collection.json is written again", len(S["tracks"]) == len(before["names"]) and len(S["playlists"]) == 2, "")
    i = [t["name"] for t in L].index("kick126"); check("broken file: the waveforms are still there", len(j("wave", i=i)["peaks"]) == 560 and max(j("wave", i=i)["peaks"]) > 50, "")
    sys.exit(0 if j.done() else 1)

if PHASE == 4:              # both files are not readable, there is no library.json either
    L = j("lib", brief=True); lg = logs()
    check("no usable file: the program starts with an empty library and says so", L["n"] == 0 and "библиотека пуста" in lg and os.path.isfile(CFG + "collection.json.bad"), lg[-300:])
    j("add", files=[SEEN + "kick126.wav"]); ok = settle(1); S = saved()
    check("no usable file: the library works again (a track is added and saved)", ok and len(S["tracks"]) == 1 and S["tracks"][0]["wave"] >= 0, "")
    sys.exit(0 if j.done() else 1)
