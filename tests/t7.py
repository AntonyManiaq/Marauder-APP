# part 7 (12.4): HTML panel (the surface of the Android version) - playlists, the library that is kept between starts,
# the limit of decoded sound. Starts its own engine (port 8830) because it must restart it.
import os, subprocess, shutil, time, json, urllib.request, sys
D = "/tmp/t7"; PORT = 8830; LIBDIR = D + "/data/panel-library"
os.environ["DJM_URL"] = "http://127.0.0.1:%d/" % PORT; os.environ["DJM_LIB"] = LIBDIR
BIN = os.environ.get("DJM_BIN", os.path.expanduser("~/.cache/rs/target-12.5/debug/djm800"))
shutil.rmtree(D, ignore_errors=True); os.makedirs(D + "/rec"); os.makedirs(D + "/m")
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
    names = lambda: ev("library.map(t=>t.name)"); shown = lambda: ev("libList().map(t=>t.name)")
    lists = lambda: ev("Object.fromEntries(LIB.lists.map(p=>[p.name,p.tracks.map(t=>t.name)]))")
    stats = lambda: (w(150), ev("({tracks:EN.stats.tracks, mb:EN.stats.trackMb, analysed:EN.stats.analysed, faults:EN.stats.faults})"))[1]
    info = lambda: json.load(urllib.request.urlopen("http://127.0.0.1:%d/lib/info" % PORT))
    doc = lambda: (ev("libFlush()"), json.load(open(LIBDIR + "/panel.json", encoding="utf-8")))[1]
    def add(*files, n=None):
        before = ev("LIB.analysed+library.length"); pg.set_input_files("#fileInput", [f if "/" in f else M + f for f in files])
        if n is not None: pg.wait_for_function("library.length>=%d" % n, timeout=90000)
        w(500)
    def ask(text=None, ok=True):
        pg.wait_for_selector("#libAsk:not([hidden])", timeout=3000)
        if text is not None: pg.fill("#libAskIn", text)
        pg.click("#libAskOk" if ok else "#libAskNo"); w(120)
    def row(name): return pg.locator("#library .libItem").nth(shown().index(name))
    def view(name): pg.select_option("#plSelect", "" if name == "" else str(ev("LIB.lists.findIndex(p=>p.name===%s)" % json.dumps(name)))); w(120)
    def to_list(track, lst):
        row(track).locator("button").nth(2).click(); pg.wait_for_selector("#plPick:not([hidden])", timeout=3000)
        items = pg.locator("#plPick button").all_inner_texts(); pg.locator("#plPick button").filter(has_text="«" + lst + "»").first.click(); w(120); return items
    def on(deck, name, wait=60000): pg.wait_for_function("%s.track&&%s.track.name===%s&&!%s.pending" % (deck, deck, json.dumps(name), deck), timeout=wait); w(100)

    check("start: empty library, no playlist, the list chooser shows «all tracks (0)»", names() == [] and lists() == {} and pg.locator("#plSelect option").all_inner_texts() == ["Все треки (0)"] and info()["files"] == 0, str(info()))
    # ---- adding
    add("kick126.wav", "sine1k.mp3", "sweep.ogg", "lohi.wav", "sweep.m4a", n=5); s = stats(); k = ev("library.map(t=>[t.name,t.bpm,+t.buffer.duration.toFixed(2),(t.buffer.peaks||[]).length,!!t.key])")
    check("add: five files arrive, each analysed once", len(k) == 5 and s["analysed"] == 5 and abs(k[0][1] - 126) < 1 and all(x[3] >= 500 and x[4] for x in k), "%s %s" % (s, [x[:3] for x in k]))
    i = info(); check("add: the engine keeps a copy of every file for the next start", i["files"] == 5 and i["bytes"] == sum(os.path.getsize(M + f) for f in ("kick126.wav", "sine1k.mp3", "sweep.ogg", "lohi.wav", "sweep.m4a")), str(i))
    add("kick126.wav", "sweep.ogg"); s2 = stats()
    check("add: a file that is in the library already is neither added twice nor analysed again", len(names()) == 5 and s2["analysed"] == 5 and info()["files"] == 5, str(s2))
    shutil.copy(M + "kick126.wav", D + "/m/other name.wav"); add(D + "/m/other name.wav"); 
    check("add: the same sound under another file name is not stored twice", len(names()) == 5 and info()["files"] == 5, "%s %s" % (names(), info()))
    on("A", "kick126"); on("B", "sine1k")

    # ---- playlists
    pg.click("#plNewBtn"); ask("Разогрев")
    check("playlist: «+ Плейлист» asks for a name and creates an empty list; the track list stays", lists() == {"Разогрев": []} and ev("LIB.view") is None and len(shown()) == 5 and pg.locator("#plSelect option").all_inner_texts()[1].endswith("Разогрев (0)"), str(lists()))
    pg.click("#plNewBtn"); ask("Разогрев"); check("playlist: a second list of the same name gets its own name", list(lists()) == ["Разогрев", "Разогрев 2"], str(lists()))
    pg.click("#plNewBtn"); ask("не нужен", ok=False); check("playlist: «cancel» creates nothing", len(lists()) == 2, str(lists()))
    check("playlist: rename / delete are off while «all tracks» is shown", pg.is_disabled("#plNameBtn") and pg.is_disabled("#plDelBtn"), "")
    view("Разогрев 2"); check("playlist: choosing a list shows it (empty, with a hint)", ev("LIB.view.name") == "Разогрев 2" and shown() == [] and "Плейлист пуст" in pg.inner_text("#library"), pg.inner_text("#library")[:60])
    pg.click("#plNameBtn"); ask("Пик"); check("playlist: «Имя…» renames the shown list", list(lists()) == ["Разогрев", "Пик"] and ev("LIB.view.name") == "Пик", str(lists()))
    pg.click("#plNameBtn"); ask("Разогрев"); check("playlist: renaming to a taken name does not make two lists of one name", len(set(lists())) == 2 and "Разогрев" in lists(), str(lists()))
    ev("plRename(LIB.view,'Пик')"); view("")
    items = to_list("kick126", "Разогрев"); to_list("sine1k", "Разогрев"); to_list("sweep", "Разогрев")
    check("playlist: «☰+» of a track offers every list and «new list»", len(items) == 4 and "Разогрев" in items[0] and "Пик" in items[1] and "нов" in items[2].lower(), str(items))
    n3 = lists()["Разогрев"]; check("playlist: tracks go into the chosen list in the order they were put", n3[:2] == ["kick126", "sine1k"] and len(n3) == 3 and lists()["Пик"] == [], str(lists()))
    items = to_list("sine1k", "Разогрев"); check("playlist: a track is not put into a list twice (the chooser marks it)", lists()["Разогрев"] == n3 and items[0].startswith("✓"), str(items))
    to_list("kick126", "Пик"); to_list("lohi", "Пик"); check("playlist: one track can be in several lists", "kick126" in lists()["Пик"] and "kick126" in lists()["Разогрев"], str(lists()))
    row("lohi").locator("button").nth(2).click(); pg.locator("#plPick button").filter(has_text="нов").first.click(); ask("Лишний")
    check("playlist: «to a new list» creates a list with that track", lists().get("Лишний") == ["lohi"], str(lists()))
    view("Разогрев"); a0 = shown()
    row(a0[0]).locator("button").nth(4).click(); w(100); check("playlist: ▼ moves a track one place down", shown() == [a0[1], a0[0], a0[2]], str(shown()))
    row(a0[0]).locator("button").nth(3).click(); w(100); check("playlist: ▲ moves it back", shown() == a0, str(shown()))
    row(a0[0]).locator("button").nth(3).click(); w(100); check("playlist: the first track does not move further up", shown() == a0, str(shown()))
    row(a0[2]).locator("button").last.click(); w(100); check("playlist: «−» takes the track out of the list only", shown() == a0[:2] and len(names()) == 5 and info()["files"] == 5, "%s / %s" % (shown(), names()))
    pg.fill("#searchLib", "kick"); w(100); check("playlist: the search field filters the shown list", shown() == ["kick126"], str(shown())); pg.fill("#searchLib", ""); w(100)
    view(""); check("playlist: the order of «all tracks» was not touched", shown() == names() and len(names()) == 5, str(shown()))
    view("Пик"); add("long1.mp3", n=6); check("playlist: a file added while a list is shown goes into the library and into that list", lists()["Пик"][-1] == "long1", str(lists()))
    view("Разогрев"); ev("loadTrack(A, library.find(t=>t.name==='%s'))" % a0[0]); on("A", a0[0]); bb = ev("(()=>{ const r=MT.trackNextA.el.getBoundingClientRect(); return [r.left+r.width/2, r.top+r.height/2]; })()"); pg.mouse.click(bb[0], bb[1]); on("A", a0[1])
    check("playlist: TRACK NEXT on a deck takes the next track of the shown list", ev("A.track.name") == a0[1], ev("A.track.name"))
    view("Лишний"); pg.click("#plDelBtn"); ask(ok=False); keep = "Лишний" in lists(); pg.click("#plDelBtn"); ask()
    check("playlist: «× Плейлист» asks first; the list goes, its tracks stay in the library", keep and "Лишний" not in lists() and ev("LIB.view") is None and "lohi" in names(), str(lists()))
    view(""); row("sweep").nth(0).locator("button").last.click(); w(400)
    check("library: «✕» removes the track from the library, from every list, and its copy from the disk", names().count("sweep") == 1 and all(x.count("sweep") <= 1 for x in lists().values()) and info()["files"] == 5, "%s %s" % (names(), info()))

    # ---- decoded sound stays inside the budget
    pg.select_option("#libBudget", "256"); add("long2.mp3", "long3.mp3", n=7); w(400); s = stats(); mb = ev("libLiveMb()")
    check("memory: with 256 MB chosen the decoded sound stays within 256 MB", mb <= 256 and s["mb"] <= 257, "panel %.0f MB, engine %.0f MB in %d tracks" % (mb, s["mb"], s["tracks"]))
    check("memory: panel and engine agree on what is held", abs(mb - s["mb"]) < 2 and s["tracks"] == ev("libLive().length"), "panel %.1f / %d, engine %.1f / %d" % (mb, ev("libLive().length"), s["mb"], s["tracks"]))
    check("memory: the tracks on the decks are never freed", ev("!!A.track.buffer.id && !!B.track.buffer.id"), "")
    free = ev("library.filter(t=>!t.buffer.id).map(t=>[t.name,(t.buffer.peaks||[]).length,t.bpm])")
    check("memory: freed tracks keep BPM and waveform", len(free) >= 2 and all(x[1] >= 500 for x in free), str(free))
    check("memory: the panel shows the use", "В памяти:" in pg.inner_text("#libMem") and "из 256 МБ" in pg.inner_text("#libMem"), pg.inner_text("#libMem"))
    pg.click(".tab[data-tab=devices]"); t.start(); pg.click(".tab[data-tab=lib]"); ev("ctl.fader1.set(1); play(A)"); w(400)
    n = [x[0] for x in free if x[0].startswith("long")][0]; a1 = stats()["analysed"]; p0 = ev("A.pos"); ev("loadTrack(B, library.find(t=>t.name==='%s'))" % n); pend = ev("B.pending&&B.pending.name"); on("B", n)
    check("memory: a freed track is decoded again when it is loaded into a deck, without a new analysis", pend == n and stats()["analysed"] == a1 and abs(ev("B.buffer.duration") - 240) < 1, "pending %s, analysed %d -> %d" % (pend, a1, stats()["analysed"]))
    check("memory: … and deck A played on meanwhile", ev("A.playing") and ev("A.pos") != p0, "")
    peak = 0; bad = ""
    for i, n in enumerate(["long1", "long2", "long3", "long1", "long3", "long2"]):
        d = "AB"[i % 2]; ev("loadTrack(%s, library.find(t=>t.name==='%s'))" % (d, n)); on(d, n); s = stats(); peak = max(peak, s["mb"])
        if not ev("!!A.track.buffer.id && !!B.track.buffer.id"): bad += " a deck lost its track at step %d;" % i
    check("memory: six loads of long tracks in a row; both deck tracks always kept, never above the budget", bad == "" and peak <= 257, "peak %.0f MB %s" % (peak, bad))
    ev("pause(A); ctl.fader2.set(1); ctl.xf.set(0.5)"); w(400); q = ev("[mix.meters[1].k, mix.mL.k]"); ev("play(B)"); w(900); lvl = ev("[mix.meters[1].k, mix.mL.k]")
    check("memory: a track that was decoded again gives sound (channel and master meters move)", lvl[0] > 0.02 and lvl[1] > 0.02 and q[0] < 0.01 and ev("B.pos") > 0.2, "meters %s, before %s" % (lvl, q))
    check("memory: no audio fault was counted", stats()["faults"] == 0, str(stats()))
    ev("stopDeck(A); stopDeck(B)"); pg.click(".tab[data-tab=devices]"); pg.click("#asioStop"); w(300); pg.click(".tab[data-tab=lib]")
    pg.select_option("#libBudget", "512"); view("Пик")
    S = doc(); check("file: the document holds every track with its analysis and both lists in order", len(S["tracks"]) == 7 and all(len(x["peaks"]) >= 500 and x["dur"] > 0 for x in S["tracks"]) and [p["name"] for p in S["playlists"]] == ["Разогрев", "Пик"] and S["view"] == "Пик" and S["budgetMb"] == 512, "%d tracks" % len(S["tracks"]))
    before = ev("library.map(t=>[t.name,t.bpm,+t.buffer.duration.toFixed(3),(t.buffer.peaks||[]).length,+(t.buffer.cue||0).toFixed(4)])"); bl = lists()

    # ================= the engine is closed and started again =================
    proc.terminate(); proc.wait(10); proc = engine(); pg.reload(); pg.wait_for_function(READY, timeout=20000); pg.click(".tab[data-tab=lib]"); w(300); s = stats()
    now = ev("library.map(t=>[t.name,t.bpm,+t.buffer.duration.toFixed(3),(t.buffer.peaks||[]).length,+(t.buffer.cue||0).toFixed(4)])")
    check("restart: all tracks are back with BPM, length, waveform and first sound", now == before, str([x[0] for x in now]))
    check("restart: nothing was analysed or decoded for that", s["analysed"] == 0 and s["tracks"] == 0 and ev("libLiveMb()") == 0, str(s))
    check("restart: the playlists are back in order, the shown list and the memory limit too", lists() == bl and ev("LIB.view.name") == "Пик" and ev("LIB.budget") == 512 and pg.input_value("#libBudget") == "512", str(lists()))
    view(""); ev("loadTrack(A, library.find(t=>t.name==='kick126'))"); on("A", "kick126"); s = stats()
    check("restart: a known track loads into a deck without a new analysis", s["analysed"] == 0 and s["tracks"] == 1 and abs(ev("A.bpm") - 126) < 1 and ev("A.peaks.length") >= 500, str(s))
    pg.click(".tab[data-tab=devices]"); t.start(); pg.click(".tab[data-tab=lib]"); q = ev("[mix.meters[0].k, mix.mL.k]"); ev("ctl.fader1.set(1); ctl.xf.set(0.5); play(A)"); w(900); lvl = ev("[mix.meters[0].k, mix.mL.k]")
    check("restart: … and plays (channel and master meters move)", lvl[0] > 0.02 and lvl[1] > 0.02 and q[0] < 0.01 and ev("A.pos") > 0.3, "meters %s, before %s, pos %.2f" % (lvl, q, ev("A.pos"))); ev("stopDeck(A)")
    add("kick126.wav", "sine1k.mp3", "long1.mp3"); s = stats(); check("restart: adding files that the library knows does not analyse them again", s["analysed"] == 0 and len(names()) == 7, str(s))
    # the copy of a track is gone from the disk
    key = ev("library.find(t=>t.name==='lohi').key"); os.remove(LIBDIR + "/" + key); ev("loadTrack(B, library.find(t=>t.name==='lohi'))"); w(800)
    check("missing copy: the track is marked, the deck keeps what it had, the list keeps the track", ev("library.find(t=>t.name==='lohi').missing") and ev("!B.pending") and "lohi" in lists()["Пик"] and "не найдена" in row("lohi").inner_text(), row("lohi").inner_text()[:80])
    add("lohi.wav"); s = stats(); ev("loadTrack(B, library.find(t=>t.name==='lohi'))"); on("B", "lohi")
    check("missing copy: adding the file again brings the track back in its place and lists", len(names()) == 7 and not ev("library.find(t=>t.name==='lohi').missing") and "lohi" in lists()["Пик"] and s["analysed"] == 1 and info()["files"] == 7, "%s %s" % (s, info()))
    r = urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:%d/lib/doc" % PORT, data=b"{broken", method="POST")).read().decode()
    check("file: the engine refuses a damaged document and keeps the good one", '"ok":false' in r and len(doc()["tracks"]) == 7, r)
    r = urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:%d/lib/open?key=..%%2F..%%2Flog" % PORT, data=b"", method="POST")).read().decode()
    check("file: the library folder cannot be left through a made-up name", '"ok":false' in r and "неверное" in r, r)
    pg.screenshot(path=D + "/library.png")
    t.done("PART 7")
finally:
    proc.terminate()
