# Java window, part 8 (12.5): key, loudness and tags in the library
#   J8_PHASE=1  a library as 12.4 wrote it (no key / loudness) is filled in by the button; new files with tags
#   J8_PHASE=2  restart: key, loudness and tags are kept, nothing is analysed again
import sys, os, json, shutil, time; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
PHASE = int(os.environ.get("J8_PHASE", "1"))
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
SRC = "/tmp/media/"; LOC = "/tmp/jt/m8/"; SEEN = TP + "m8/"
lib = lambda: j("lib"); eng = lambda: j("eng")
def by(name): return [t for t in lib()["lib"] if t["name"] == name][0]
def settle(n, t=120):
    ok = j.wait(lambda: len(lib()["lib"]) >= n, t, 0.2); w(300); return ok

if PHASE == 1:
    shutil.rmtree(LOC, ignore_errors=True); os.makedirs(LOC + "old")
    FILES = ["tagged.mp3", "tagged.flac", "tagged.m4a", "tagged.ogg", "wrongtag.mp3", "key-F#m.wav", "key-Eb.wav", "loud-20.wav", "loud-8.wav", "kick126.wav"]
    for n in FILES: shutil.copy(SRC + n, LOC + n)
    for n in ("key-Am.wav", "tagged.mp3", "loud-20.wav"): shutil.copy(SRC + n, LOC + "old/" + n)
    L = lib(); check("table: columns for key and loudness (15.3: one column per field)", L["cols"] == ["#", "Название", "Исполнитель", "Альбом", "Длина", "BPM", "Тональность", "Жанр", "LUFS", "Формат", "Анализ", "Дека"], str(L["cols"]))
    j("add", files=[SEEN + n for n in FILES]); check("add: ten files arrive", settle(10), str([t["name"] for t in lib()["lib"]]))
    T = {t["path"].replace("\\", "/").split("/")[-1]: t for t in lib()["lib"]}
    # ---- tags
    a = T["tagged.mp3"]
    check("tags (MP3, ID3v2): title, artist (Cyrillic), album, genre, year, BPM, key", a["tags"].get("title") == "Night Drive" and a["tags"].get("artist") == "Тест Артист" and a["tags"].get("album") == "Album One" and a["tags"].get("genre") == "House" and a["tags"].get("year") == "2021" and a["tags"].get("bpm") == 128 and a["tags"].get("key") == "Am", str(a["tags"]))
    check("tags: the track is named «artist — title»", a["name"] == "Тест Артист — Night Drive" and T["tagged.flac"]["name"] == "Flac Artist — Flac Song" and T["tagged.m4a"]["name"] == "Mp4 Artist — Mp4 Song" and T["tagged.ogg"]["name"] == "Ogg Artist — Ogg Song", str([T[k]["name"] for k in FILES[:4]]))
    check("tags: only a title -> the title; no tags -> the file name", T["wrongtag.mp3"]["name"] == "Wrong Tag" and T["key-F#m.wav"]["name"] == "key-F#m" and T["key-F#m.wav"]["tags"] == {}, T["wrongtag.mp3"]["name"])
    check("tags (FLAC, OGG): BPM and key in their own spelling are understood (11A, D#)", T["tagged.flac"]["tags"].get("camelot") == "11A" and T["tagged.flac"]["tags"].get("bpm") == 128 and T["tagged.ogg"]["tags"].get("key") == "Eb", "%s %s" % (T["tagged.flac"]["tags"], T["tagged.ogg"]["tags"]))
    # ---- key
    got = {k: (T[k]["key"], T[k]["cam"]) for k in ("tagged.mp3", "tagged.flac", "tagged.m4a", "tagged.ogg", "key-F#m.wav", "key-Eb.wav")}
    check("key: found from the sound in WAV, MP3, FLAC, M4A, OGG (Am, F#m, Eb)", got == {"tagged.mp3": ("Am", "8A"), "tagged.flac": ("F#m", "11A"), "tagged.m4a": ("Eb", "5B"), "tagged.ogg": ("Eb", "5B"), "key-F#m.wav": ("F#m", "11A"), "key-Eb.wav": ("Eb", "5B")}, str(got))
    check("key: shown as Camelot code and name", T["key-F#m.wav"]["keyText"] == "11A · F#m" and T["tagged.mp3"]["keyText"] == "8A · Am", T["key-F#m.wav"]["keyText"])
    check("key: a tag that says another key is shown beside the analysis, not instead of it", T["wrongtag.mp3"]["keyText"] == "8A · Am  (тег 9A)", T["wrongtag.mp3"]["keyText"])
    check("key: a track without harmony (kick only) is marked as unsure", T["kick126.wav"]["keyText"].endswith("?") or T["kick126.wav"]["keyText"] == "—", T["kick126.wav"]["keyText"])
    # ---- tempo
    check("tempo: the analysed BPM is used; a tag that disagrees is shown beside it", abs(T["wrongtag.mp3"]["bpm"] - 128) < 1 and T["wrongtag.mp3"]["bpmText"] == "128  (тег 64)" and T["tagged.mp3"]["bpmText"] == "128", T["wrongtag.mp3"]["bpmText"])
    # ---- loudness
    check("loudness: reference tones read -20.0 and -8.0 LUFS (ITU-R BS.1770)", abs(T["loud-20.wav"]["lufs"] + 20) < 0.11 and abs(T["loud-8.wav"]["lufs"] + 8) < 0.11 and abs(T["loud-20.wav"]["peakDb"] + 20) < 0.11, "%s %s" % (T["loud-20.wav"]["lufs"], T["loud-8.wav"]["lufs"]))
    check("loudness: shown in the table", T["loud-20.wav"]["loudText"] == "−20.0" and T["loud-8.wav"]["loudText"] == "−8.0", T["loud-20.wav"]["loudText"])
    check("loudness: the same music as WAV and as MP3 / FLAC / AAC reads the same within 0.5 LU", abs(T["tagged.flac"]["lufs"] - T["key-F#m.wav"]["lufs"]) < 0.1 and abs(T["tagged.m4a"]["lufs"] - T["key-Eb.wav"]["lufs"]) < 0.5 and abs(T["tagged.ogg"]["lufs"] - T["key-Eb.wav"]["lufs"]) < 0.5, "%s %s %s %s" % (T["tagged.flac"]["lufs"], T["key-F#m.wav"]["lufs"], T["tagged.m4a"]["lufs"], T["tagged.ogg"]["lufs"]))
    check("the tooltip of a row tells tags, loudness and peak", "Альбом: Album One" in a["tip"] and "LUFS" in a["tip"] and "Тональность в теге: Am" in a["tip"], a["tip"][:200])
    # ---- search by key
    j("query", q="11a"); s1 = j("pl")["shown"]; j("query", q="am"); s2 = j("pl")["shown"]; j("query", q="")
    check("search: a Camelot code or a key name finds the tracks of that key", sorted(s1) == ["Flac Artist — Flac Song", "key-F#m"] and "Тест Артист — Night Drive" in s2 and "Wrong Tag" in s2, "%s / %s" % (s1, s2))
    check("no button «Анализ» while every track has the full analysis", L["anBtn"] == "" and lib()["lacking"] == 0, lib()["anBtn"])
    j("flush"); j("quit" if False else "flush")
    # ---- a library as 12.4 wrote it: three more tracks without key / loudness / tags, named by file
    # 15.3: the program writes collection.json now. library.json is made here the way 12.5 wrote it (waveform as 560
    # numbers per track, playlists by path) from what the collection holds; the next start has only this file.
    C = json.load(open("/tmp/jt/cfg/collection.json", encoding="utf-8")); base = os.path.dirname(C["tracks"][0]["path"].replace("\\", "/")); sep = "\\" if "\\" in C["tracks"][0]["path"] else "/"
    S = {"v": 1, "tracks": [], "playlists": [{"name": "Старый список", "tracks": [C["tracks"][3]["path"], C["tracks"][1]["path"], "/no/such/file.mp3"]}], "view": ""}
    for k, t in enumerate(C["tracks"]):
        o = {x: t[x] for x in ("path", "size", "mtime", "name", "bpm", "dur", "sr", "ch", "cue", "an", "key", "cam", "keyConf", "lufs", "peakDb", "tags")}
        o["peaks"] = [(i * 7 + k * 13) % 1000 for i in range(560)]; S["tracks"].append(o)
    json.dump({"n": len(S["tracks"]), "tracks": [[t["name"], t["key"], t["cam"], t["lufs"], t["tags"]] for t in S["tracks"]], "pl": [C["tracks"][3]["name"], C["tracks"][1]["name"]]}, open("/tmp/jt/j8.json", "w"))
    for n in ("key-Am.wav", "tagged.mp3", "loud-20.wav"):
        st = os.stat(LOC + "old/" + n); S["tracks"].append({"path": (base + "/old/" + n).replace("/", sep), "size": st.st_size, "mtime": int(st.st_mtime * 1000), "name": n.rsplit(".", 1)[0], "bpm": 128, "dur": 24.0, "sr": 44100, "ch": 2, "cue": 0.1, "peaks": [100] * 560})
    json.dump({"S": S}, open("/tmp/jt/j8-old.json", "w"))
    sys.exit(0 if j.done() else 1)

if PHASE == 2:
    before = json.load(open("/tmp/jt/j8.json")); L = lib(); e0 = eng()
    now = [[t["name"], t["key"], t["cam"], t["lufs"], t["tags"]] for t in L["lib"]]
    check("restart: names, key, loudness and tags of every track are back", now[:before["n"]] == before["tracks"], str(now[:2]))
    # 15.3: this start had only library.json of the old kind
    import hashlib; OLD = "/tmp/jt/cfg/library.json"; h0 = hashlib.sha256(open(OLD, "rb").read()).hexdigest()
    check("old library -> collection: every waveform arrives value for value", all(j("wave", i=k)["peaks"] == [(i * 7 + k * 13) % 1000 for i in range(560)] for k in range(before["n"])) and j("wave", i=before["n"])["peaks"] == [100] * 560, str(j("wave", i=0)["peaks"][:8]))
    P = j("pl")["lists"]; check("old library -> collection: the playlist keeps its tracks in order (a path that is not in the library is left out)", len(P) == 1 and P[0]["name"] == "Старый список" and P[0]["tracks"] == before["pl"], str(P))
    j("flush"); check("old library -> collection: collection.json and collection.wave are written, library.json is not touched", os.path.isfile("/tmp/jt/cfg/collection.json") and os.path.isfile("/tmp/jt/cfg/collection.wave") and hashlib.sha256(open(OLD, "rb").read()).hexdigest() == h0, "")
    check("restart: nothing was analysed for that", e0["analysed"] == 0 and e0["tracks"] == 0, str(e0))
    old = [t for t in L["lib"] if "/old/" in t["path"].replace("\\", "/")]
    check("old library (12.4): its tracks are there, without key and loudness yet, not marked as changed", len(old) == 3 and all(t["an"] == 0 and t["cam"] == "" and t["lufs"] is None and not t["stale"] and not t["missing"] for t in old) and L["lacking"] == 3, str([(t["name"], t["an"], t["stale"], t["missing"]) for t in old]))
    check("old library: the button «Анализ: 3» appears", L["anBtn"] == "Анализ: 3", L["anBtn"])
    j("pl", press="an"); ok = j.wait(lambda: lib()["lacking"] == 0 and not lib()["filling"], 60); w(300); L = lib(); e = eng()
    old = {t["path"].replace("\\", "/").split("/")[-1]: t for t in L["lib"] if "/old/" in t["path"].replace("\\", "/")}
    check("old library: the button fills in key, loudness and tags of the three tracks", ok and old["key-Am.wav"]["cam"] == "8A" and abs(old["loud-20.wav"]["lufs"] + 20) < 0.11 and old["tagged.mp3"]["name"] == "Тест Артист — Night Drive" and old["tagged.mp3"]["tags"].get("album") == "Album One", str([(t["name"], t["cam"], t["lufs"]) for t in old.values()]))
    check("old library: three analyses, and the engine keeps none of the decoded sound for it", e["analysed"] == 3 and e["tracks"] == 0 and L["liveMb"] == 0, str(e))
    check("old library: the button is gone afterwards", L["anBtn"] == "", L["anBtn"])
    i = [t["name"] for t in L["lib"]].index("key-F#m"); j("load", deck="A", i=i); j.wait(lambda: j.st()["A"]["name"] == "key-F#m", 30); e2 = eng()
    check("a track with the full analysis loads into a deck without a new analysis", e2["analysed"] == 3 and e2["tracks"] == 1, str(e2))
    j("flush"); S = json.load(open("/tmp/jt/cfg/collection.json", encoding="utf-8"))
    check("old library: library.json is still the file of the old version after the analysis", hashlib.sha256(open(OLD, "rb").read()).hexdigest() == h0, "")
    check("file: key, loudness and tags are saved for all 13 tracks", len(S["tracks"]) == 13 and all(t.get("an") == 2 and "lufs" in t and "tags" in t for t in S["tracks"]), str(len(S["tracks"])))
    j("shot", path=TP + "j8-library.png", scale=1)
    sys.exit(0 if j.done() else 1)
