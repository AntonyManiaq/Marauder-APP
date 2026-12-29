# Java window, part 7 (12.4): playlists, the library that is kept between starts, the limit of decoded sound
#   J7_PHASE=1  fresh start: add files and a folder, playlists, memory budget
#   J7_PHASE=2  restart with the same settings: everything is back, nothing is analysed again; changed / missing files
import sys, os, json, shutil, time; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
PHASE = int(os.environ.get("J7_PHASE", "1"))
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
SRC = "/tmp/media/"; LOC = "/tmp/jt/m7/"; SEEN = TP + "m7/"            # LOC: as the test sees the folder, SEEN: as the program sees it
lib = lambda: j("lib"); names = lambda: [t["name"] for t in lib()["lib"]]
pl = lambda **kw: j("pl", **kw); eng = lambda: j("eng")
def idx(*n): l = names(); return [l.index(x) for x in n]
def by(name): return [t for t in lib()["lib"] if t["name"] == name][0]
def deck(d): return j.st()["deck" + d] if "deck" + d in j.st() else j.st()[d]
def settle(n, t=120):
    ok = j.wait(lambda: len(lib()["lib"]) >= n, t, 0.2); w(300); return ok
def lists(): return {p["name"]: p["tracks"] for p in pl()["lists"]}
def saved():
    j("flush"); return json.load(open("/tmp/jt/cfg/collection.json", encoding="utf-8"))      # 15.3: the collection file (one line per track, still one JSON text)

if PHASE == 1:
    shutil.rmtree(LOC, ignore_errors=True); os.makedirs(LOC + "set/deep")
    for n in ("kick126.wav", "sine1k.mp3", "sweep.ogg", "long1.mp3", "long2.mp3", "long3.mp3"): shutil.copy(SRC + n, LOC + n)
    shutil.copy(SRC + "lohi.wav", LOC + "set/lohi.wav"); shutil.copy(SRC + "kick126.flac", LOC + "set/deep/flac126.flac")
    open(LOC + "set/notes.txt", "w").write("not a sound file")
    shutil.copy(SRC + "sine1k.wav", LOC + "chg.wav"); shutil.copy(SRC + "sweep.m4a", LOC + "gone.m4a")
    check("start: the library is empty and no playlist exists", lib()["lib"] == [] and pl()["lists"] == [] and pl()["ui"][0].startswith("Все треки"), str(pl()["ui"]))
    e0 = eng()

    # ---- adding: files, then a folder
    j("add", files=[SEEN + n for n in ("kick126.wav", "sine1k.mp3", "sweep.ogg", "chg.wav", "gone.m4a")])
    check("add: five files arrive in the library", settle(5), str(names()))
    e = eng(); check("add: each new file is analysed once", e["analysed"] - e0["analysed"] == 5, str(e))
    k = by("kick126"); check("add: BPM, length and waveform come from the analysis", abs(k["bpm"] - 126) < 1 and k["dur"] > 5 and k["peaks"] >= 500 and k["live"], str({x: k[x] for x in ("bpm", "dur", "peaks", "live")}))
    j("add", files=[SEEN + "set"])
    check("add: a folder gives its sound files, also from sub-folders, and nothing else", settle(7) and sorted(names()[5:]) == ["flac126", "lohi"] and by("lohi")["path"].replace("\\", "/").endswith("set/lohi.wav"), str(names()))
    e1 = eng(); j("add", files=[SEEN + "kick126.wav", SEEN + "sweep.ogg"]); w(1500)
    e = eng(); check("add: a file that is in the library already is neither added twice nor analysed again", len(names()) == 7 and e["analysed"] == e1["analysed"], "%s analysed %s -> %s" % (names(), e1["analysed"], e["analysed"]))

    # ---- playlists through the buttons of the panel
    r = pl(rows=[0], ask="Разогрев", press="plNew")
    check("playlist: «new» creates an empty list with the typed name; the track list stays as it was", r["lists"] == [{"name": "Разогрев", "tracks": []}] and r["view"] == "" and len(r["shown"]) == 7 and len(r["ui"]) == 2 and "Разогрев" in r["ui"][1], str(r))
    r = pl(ask="Разогрев", press="plNew")
    check("playlist: a second list with the same name gets its own name", [p["name"] for p in r["lists"]] == ["Разогрев", "Разогрев 2"], str(r["lists"]))
    r = pl(list=2); check("playlist: a click on a list shows it", r["view"] == "Разогрев 2" and r["shown"] == [], str(r))
    r = pl(ask="Пик", press="plName")
    check("playlist: «rename» renames the shown list", [p["name"] for p in r["lists"]] == ["Разогрев", "Пик"] and r["view"] == "Пик" and any("Пик" in str(x) for x in r["ui"]), str(r["ui"]))
    r = pl(ask="Разогрев", press="plName")
    check("playlist: renaming to a name that is taken does not give two lists of one name", len(set(p["name"] for p in r["lists"])) == 2, str(r["lists"]))
    pl(do="rename", name=pl()["view"], to="Пик")
    r = pl(list=0); check("playlist: row «all tracks» shows the whole library", r["view"] == "" and len(r["shown"]) == 7 and r["del"] != pl(list=1)["del"], str(r))
    # the menu «to playlist» with the selected rows
    pl(list=0); r = pl(rows=idx("kick126", "sine1k", "sweep")[:3])
    check("playlist: several rows can be selected", sorted(r["selected"]) == sorted(["kick126", "sine1k", "sweep"]) or len(r["selected"]) == 3, str(r["selected"]))
    m = pl(menu="")["menu"]; check("playlist: the menu «to playlist» names every list and «new list»", any("Разогрев" in x for x in m) and any("Пик" in x for x in m) and len(m) == 3, str(m))
    pick = [x for x in m if "Разогрев" in x][0]; pl(rows=[0, 1, 2], menu=pick)
    first3 = names()[:3]
    check("playlist: the selected tracks go into the chosen list, in their order", lists()["Разогрев"] == first3 and lists()["Пик"] == [], str(lists()))
    pl(rows=[1, 2], menu=pick); check("playlist: a track is not put into the same list twice", lists()["Разогрев"] == first3, str(lists()))
    pl(do="add", name="Пик", tracks=idx("lohi", "chg", "gone", "kick126"))
    check("playlist: one track can be in several lists", "kick126" in lists()["Пик"] and "kick126" in lists()["Разогрев"] and len(lists()["Пик"]) == 4, str(lists()))
    # order inside a list
    r = pl(list=1, rows=[0]); a0 = r["shown"]
    r = pl(press="down"); check("playlist: «down» moves the selected track one place down in the list", r["shown"] == [a0[1], a0[0], a0[2]] and r["selected"] == [a0[0]], str(r["shown"]))
    r = pl(press="up"); check("playlist: «up» moves it back", r["shown"] == a0, str(r["shown"]))
    r = pl(press="up"); check("playlist: the first track does not move further up", r["shown"] == a0, str(r["shown"]))
    r = pl(list=0); check("playlist: the order of «all tracks» is not changed by this", r["shown"] == names() and len(r["shown"]) == 7, str(r["shown"]))
    # removing from a list is not removing from the library
    pl(list=1, rows=[2]); gone = a0[2]; r = pl(press="del")
    check("playlist: «remove» in a list takes the track out of the list only", r["shown"] == a0[:2] and gone in names() and len(names()) == 7, "%s / %s" % (r["shown"], names()))
    pl(do="add", name="Разогрев", tracks=idx(gone))
    # search works inside the shown list
    j("query", q="kick"); r = pl(); check("playlist: the search field filters the shown list", r["shown"] == ["kick126"], str(r["shown"])); j("query", q="")
    # files added while a list is shown
    pl(list=2); n0 = len(lists()["Пик"]); j("add", files=[SEEN + "long1.mp3"])
    check("playlist: a file added while a list is shown goes into the library and into that list", settle(8, 60) and lists()["Пик"][-1] == "long1" and len(lists()["Пик"]) == n0 + 1, str(lists()))
    # the decks step inside the shown list
    pl(list=1); r = pl(); j("load", deck="A", i=idx(r["shown"][0])[0]); j.wait(lambda: j.st()["A"]["name"] == r["shown"][0], 20)
    j("click", key="trackNextA"); j.wait(lambda: j.st()["A"]["name"] == r["shown"][1], 20)
    check("playlist: TRACK NEXT on a deck takes the next track of the shown list", j.st()["A"]["name"] == r["shown"][1], "%s, list %s" % (j.st()["A"]["name"], r["shown"]))
    # delete a list
    pl(list=0, rows=idx("lohi", "chg")); m = pl(menu="")["menu"]; r = pl(ask="Лишний", menu=m[-1])
    check("playlist: «to a new list» creates a list with the selected tracks", lists().get("Лишний") == ["chg", "lohi"] or lists().get("Лишний") == ["lohi", "chg"], str(lists()))
    r = pl(list=3); check("playlist: … it is the third list", r["view"] == "Лишний", str(r["ui"]))
    r = pl(press="plDel")
    check("playlist: «delete list» removes the list, its tracks stay in the library", "Лишний" not in lists() and r["view"] == "" and "lohi" in names() and len(names()) == 8, str(r["lists"]))
    # removing a track from the library removes it from every list
    pl(list=0, rows=idx("sweep")); r = pl(press="del")
    check("library: a track removed from the library leaves every list too", "sweep" not in names() and all("sweep" not in v for v in lists().values()), str(lists()))
    j("add", files=[SEEN + "sweep.ogg"]); settle(8, 30); pl(do="add", name="Разогрев", tracks=idx("sweep"))

    # ---- decoded sound stays inside the budget
    j("budget", mb=256); j("add", files=[SEEN + "long2.mp3", SEEN + "long3.mp3"])
    check("memory: two more long tracks arrive", settle(10, 120), str(names()))
    j.wait(lambda: lib()["liveMb"] <= 256, 10); L = lib(); e = eng()
    check("memory: the decoded sound stays within the chosen 256 MB", L["liveMb"] <= 256 and e["trackMb"] <= 256 + 1, "window %.0f MB, engine %.0f MB in %s tracks" % (L["liveMb"], e["trackMb"], e["tracks"]))
    check("memory: window and engine agree on what is held", abs(L["liveMb"] - e["trackMb"]) < 2 and e["tracks"] == sum(1 for t in L["lib"] if t["live"]), "window %.1f MB / %d, engine %.1f MB / %s" % (L["liveMb"], sum(1 for t in L["lib"] if t["live"]), e["trackMb"], e["tracks"]))
    check("memory: the track on deck A is never freed", by(j.st()["A"]["name"])["live"], j.st()["A"]["name"])
    free = [t["name"] for t in L["lib"] if not t["live"]]
    check("memory: the tracks that were freed keep BPM and waveform", len(free) >= 2 and all(by(n)["peaks"] >= 500 and by(n)["dur"] > 0 for n in free), str(free))
    # a freed track comes back when it is loaded, without a new analysis; the deck keeps playing meanwhile
    j("budget", mb=1024); a = j.st()["A"]["name"]; j("seek", deck="A", t=0); j("click", key="playA"); w(300)
    for n in ("long1", "long2", "long3"):
        if by(n)["live"]: continue
        e1 = eng(); p0 = j.st()["A"]["pos"]; j("load", deck="B", i=idx(n)[0])
        pend = j.st()["B"]["pending"]; ok = j.wait(lambda: j.st()["B"]["name"] == n, 60)
        check("memory: freed track «%s» is decoded again when loaded into a deck" % n, ok and by(n)["live"] and abs(j.st()["B"]["dur"] - 240) < 1, "pending «%s», deck B «%s»" % (pend, j.st()["B"]["name"]))
        check("memory: … without a new analysis, deck A played on meanwhile", eng()["analysed"] == e1["analysed"] and j.st()["A"]["playing"] and j.st()["A"]["pos"] != p0, "analysed %s -> %s" % (e1["analysed"], eng()["analysed"]))
        break
    else: check("memory: a freed long track exists for the reload test", False, str(free))
    j("click", key="playA")
    # many loads in a row: the budget still holds, both deck tracks stay
    j("budget", mb=256); order = ["long1", "long2", "long3", "long1", "long3", "long2"]; peak = 0.0; bad = ""
    for i, n in enumerate(order):
        d = "AB"[i % 2]; j("load", deck=d, i=idx(n)[0])
        if not j.wait(lambda: j.st()[d]["name"] == n, 60): bad += " no load of %s into %s;" % (n, d)
        w(200); e = eng(); peak = max(peak, e["trackMb"]); s = j.st()
        for dd in "AB":
            if s[dd]["has"] and not by(s[dd]["name"])["live"]: bad += " deck %s lost %s;" % (dd, s[dd]["name"])
    check("memory: six loads of long tracks in a row, both deck tracks always kept", bad == "", bad)
    check("memory: the engine never holds more than the two deck tracks need (budget 256 MB)", peak <= 256 + 1, "peak %.0f MB" % peak)
    check("memory: no audio fault was counted", eng()["faults"] == 0, str(eng()))
    j("budget", mb=512)

    # ---- the file on disk
    S = saved(); ID = {t["id"]: t["path"] for t in S["tracks"]}; P = {p["name"]: [os.path.basename(ID[x].replace("\\", "/")) for x in p["tracks"]] for p in S["playlists"]}
    check("file: collection.json holds every track with its analysis", S["v"] == 2 and len(S["tracks"]) == 10 and len(ID) == 10 and all(t["wave"] >= 0 and t["dur"] > 0 and t["size"] > 0 for t in S["tracks"]), "%d tracks" % len(S["tracks"]))
    # 15.3: the waveforms are in collection.wave: 16 bytes of head, then per track 8 bytes of id + 560 values of 16 bits
    W = open("/tmp/jt/cfg/collection.wave", "rb").read(); import struct
    def rec(t): o = 16 + t["wave"] * 1128; return struct.unpack(">q560H", W[o:o + 1128])
    check("file: collection.wave holds the waveform of every track under the id of the track", W[:8] == b"MRDWAVE1" and len({t["wave"] for t in S["tracks"]}) == 10 and all(rec(t)[0] == t["id"] and max(rec(t)[1:]) > 50 for t in S["tracks"]), str(len(W)))
    check("file: no library.json of the old kind is written", not os.path.exists("/tmp/jt/cfg/library.json"), "")
    check("file: … and both playlists in their order", list(P) == ["Разогрев", "Пик"] and len(P["Разогрев"]) == len(lists()["Разогрев"]) and len(P["Пик"]) == len(lists()["Пик"]), str(P))
    pl(list=2)                                                          # the shown list is remembered too
    json.dump({"lib": [(t["name"], round(t["bpm"], 2), round(t["dur"], 3), t["peaks"], round(t["cue"], 4)) for t in lib()["lib"]], "lists": lists(), "analysed": eng()["analysed"]}, open("/tmp/jt/j7.json", "w"))
    j("flush")
    sys.exit(0 if j.done() else 1)

# ================================================================= phase 2: after a restart
before = json.load(open("/tmp/jt/j7.json"))
L = lib(); e0 = eng()
check("restart: all ten tracks are back", [t["name"] for t in L["lib"]] == [x[0] for x in before["lib"]], str(names()))
check("restart: BPM, length, waveform and first sound are the saved ones", [[t["name"], round(t["bpm"], 2), round(t["dur"], 3), t["peaks"], round(t["cue"], 4)] for t in L["lib"]] == before["lib"], "")
check("restart: nothing was sent to the engine: no analysis, no decoded sound", e0["analysed"] == 0 and e0["tracks"] == 0 and L["liveMb"] == 0, str(e0))
check("restart: the playlists are back with their tracks in order", lists() == before["lists"], str(lists()))
r = pl(); check("restart: the list that was shown is shown again", r["view"] == "Пик" and r["uiSel"] == 2 and r["shown"] == before["lists"]["Пик"], str(r["view"]))
check("restart: the memory limit is kept", L["budgetMb"] == 512, str(L["budgetMb"]))
# a known track loads without analysis and plays
i = idx("kick126")[0]; j("load", deck="A", i=i); ok = j.wait(lambda: j.st()["A"]["name"] == "kick126", 30); e = eng()
check("restart: a known track loads into a deck without a new analysis", ok and e["analysed"] == 0 and e["tracks"] == 1 and abs(j.st()["A"]["bpm"] - 126) < 1, "%s, deck %s" % (e, j.st()["A"]["bpm"]))
j("ctl", key="fader1", v=1); j("click", key="playA"); w(800); p = j.st()["A"]
check("restart: … and plays", p["playing"] and p["pos"] > 0.3, str(p["pos"])); j("click", key="playA")
# adding the same files again: no analysis
j("add", files=[SEEN + n for n in ("kick126.wav", "sine1k.mp3", "long1.mp3")]); w(2500); e = eng()
check("restart: adding files that the library knows does not analyse them again", e["analysed"] == 0 and len(names()) == 10, str(e))
# a file that was replaced on disk is analysed again when it is used
shutil.copy(SRC + "kick126.wav", LOC + "chg.wav"); os.utime(LOC + "chg.wav", (time.time() + 5, time.time() + 5))
old = by("chg"); j("load", deck="B", i=idx("chg")[0]); ok = j.wait(lambda: j.st()["B"]["name"] == "chg", 30); w(300); new = by("chg"); e = eng()
check("changed file: it is analysed again when it is loaded", ok and e["analysed"] == 1 and abs(new["bpm"] - 126) < 1 and abs(old["bpm"] - 126) > 1, "analysed %s, BPM %.1f -> %.1f" % (e["analysed"], old["bpm"], new["bpm"]))
# a file that is gone
os.remove(LOC + "gone.m4a"); j("load", deck="B", i=idx("gone")[0]); w(1500); g = by("gone"); s = j.st()
check("missing file: the track is marked, the deck keeps what it had", g["missing"] and not g["live"] and s["B"]["name"] == "chg" and s["B"]["pending"] == "", "%s / deck B «%s»" % (g["missing"], s["B"]["name"]))
check("missing file: it stays in its playlists (it may come back)", "gone" in names() and any("gone" in v for v in lists().values()), str(lists()))
shutil.copy(SRC + "sweep.m4a", LOC + "gone.m4a"); j("load", deck="B", i=idx("gone")[0]); ok = j.wait(lambda: j.st()["B"]["name"] == "gone", 30)
check("missing file: when the file is back the track loads again", ok and not by("gone")["missing"], str(by("gone")["missing"]))
# a damaged library file must not lose the playlists silently
S = saved(); check("file: the new analysis of the changed file is saved", abs([t for t in S["tracks"] if t["name"] == "chg"][0]["bpm"] - 126) < 1, "")
w(600); shot = j("shot", path=TP + "j7-library.png", scale=1)
sys.exit(0 if j.done() else 1)
