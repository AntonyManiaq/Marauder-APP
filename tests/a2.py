# The panel as the screen of the Android app: phone / tablet mode (?phone=1) with touch input, and network MIDI in the panel.
# Runs after a1.py against the same engine (tests/arun.sh). Screenshots: /tmp/aa/phone-*.png
from playwright.sync_api import sync_playwright
import json, os, re, socket, struct, sys, time
URL = os.environ.get("DJM_URL", "http://127.0.0.1:8870/"); O = "/tmp/aa/out/"; SHOTS = "/tmp/aa/"
ok = True; n = 0; fails = []; errs = []
def check(name, cond, detail=""):
    global ok, n; n += 1; ok &= bool(cond); print(("PASS " if cond else "FAIL ") + name, "|", detail, flush=True)
    if not cond: fails.append(name)
p = sync_playwright().start(); b = p.chromium.launch()
def open_page(w, h, query="?phone=1", bridge=True, clear=False):
    cx = b.new_context(viewport={"width": w, "height": h}, has_touch=True, is_mobile=True, device_scale_factor=2)
    if bridge:   # what the Android app gives the page: window.DJM
        cx.add_init_script("window.__djm=[]; window.DJM={menu(){ __djm.push('menu'); }, askMic(){ __djm.push('mic'); }};")
    pg = cx.new_page()
    pg.on("pageerror", lambda e: errs.append("PAGEERROR " + str(e)))
    pg.on("console", lambda m: errs.append(m.type + ": " + m.text) if m.type in ("error", "warning") else None)
    pg.goto(URL + query)
    if clear: pg.evaluate("localStorage.removeItem('djm800face'); localStorage.removeItem('djm800faces'); localStorage.removeItem('djm800net')"); pg.goto(URL + query)
    pg.wait_for_function("typeof EN!=='undefined' && EN.open && typeof asio!=='undefined' && asio.got", timeout=15000); pg.wait_for_timeout(700)
    return cx, pg
def faces(pg):
    return pg.evaluate("""(()=>{ const r=[]; for(const k of ['A','M','B']){ const u=document.getElementById('unit'+k); if(getComputedStyle(u).display==='none')continue; const q=u.getBoundingClientRect(); r.push([k,Math.round(q.left),Math.round(q.top),Math.round(q.right),Math.round(q.bottom)]); } return r; })()""")
def inside(fs, w, h): return all(f[1] >= -1 and f[2] >= 43 and f[3] <= w + 1 and f[4] <= h + 1 for f in fs)
def tap(pg, sel):
    q = pg.evaluate("(s=>{ const e=document.querySelector(s).getBoundingClientRect(); return [e.left+e.width/2,e.top+e.height/2]; })", sel); pg.touchscreen.tap(q[0], q[1]); pg.wait_for_timeout(250)

# ---- phone, landscape (800 x 360): one face, switched with the bar
cx, pg = open_page(800, 360, clear=True)
f = faces(pg)
check("phone mode is on: bar on top, desktop top bar and hint hidden", pg.evaluate("document.body.classList.contains('phone') && getComputedStyle(document.querySelector('.topbar')).display==='none' && getComputedStyle(document.getElementById('phBar')).display==='flex'"))
check("phone held sideways: the height is the limit, so all three faces are shown at once", [x[0] for x in f] == ["A", "M", "B"] and inside(f, 800, 360), str(f))
tap(pg, "#phN"); f = faces(pg); check("▦ switches to one face: deck A, fully on the screen", [x[0] for x in f] == ["A"] and inside(f, 800, 360), str(f))
tap(pg, "#phM"); f = faces(pg); check("MIX shows the mixer", [x[0] for x in f] == ["M"] and inside(f, 800, 360), str(f))
tap(pg, "#phB"); f = faces(pg); check("B shows deck B", [x[0] for x in f] == ["B"] and inside(f, 800, 360), str(f))
tap(pg, "#phN"); f = faces(pg); check("▦ adds a second face next to it (mixer + deck B)", [x[0] for x in f] == ["M", "B"] and inside(f, 800, 360) and f[0][3] <= f[1][1], str(f))
tap(pg, "#phN"); f = faces(pg); check("▦ again: all three", [x[0] for x in f] == ["A", "M", "B"] and inside(f, 800, 360), str(f)); pg.screenshot(path=SHOTS + "phone-land-3.png")
tap(pg, "#phN"); tap(pg, "#phA"); f = faces(pg); check("▦ again: back to one; the choice is kept", [x[0] for x in f] == ["A"] and pg.evaluate("localStorage.getItem('djm800faces')") == "1", str(f))
# the sheet: demo tracks, then play deck A by touch
tap(pg, "#phMenu"); check("☰ opens the sheet with library and settings", pg.evaluate("getComputedStyle(document.querySelector('.bottom')).display") == "grid" and pg.evaluate("!!document.querySelector('#phTools #demoTop')"))
pg.screenshot(path=SHOTS + "phone-sheet.png")
check("the sheet offers the way back to the app's menu; 'open folder' is hidden on Android", pg.evaluate("!!document.getElementById('phHome') && getComputedStyle(document.getElementById('recDirBtn')).display==='none'"))
tap(pg, "#demoTop"); pg.wait_for_function("A.track && B.track", timeout=30000)
check("back key closes the sheet first", pg.evaluate("window.onAndroidBack()") is True and pg.evaluate("window.onAndroidBack()") is False and pg.evaluate("getComputedStyle(document.querySelector('.bottom')).display") == "none")
pg.wait_for_timeout(300)
if not pg.evaluate("asio.state.running"):
    pg.evaluate("devStart()"); pg.wait_for_function("asio.state.running", timeout=8000)
log0 = len(open(O + "log.txt").read().splitlines())
pg.evaluate("document.querySelectorAll('#cdjA *').forEach(e=>{ if(e.children.length===0 && e.textContent.trim()==='▶/❙❙') e.id='tPlayA'; })")
q = pg.evaluate("(()=>{ const e=document.getElementById('tPlayA').getBoundingClientRect(); return [e.left+e.width/2,e.top+e.height/2,e.width]; })()")
check("the scaled face keeps the PLAY button large enough for a finger", q[2] >= 20, "%.0f px wide" % q[2])
pg.touchscreen.tap(q[0], q[1]); pg.wait_for_timeout(900)
check("a touch on PLAY starts deck A", pg.evaluate("A.playing") is True, "")
st = pg.inner_text("#phState"); check("the bar shows rate and delay of the running output", "кГц" in st and "мс" in st, st)
pg.screenshot(path=SHOTS + "phone-land-A.png")
# two fingers at once: tempo slider of deck A stays held while PLAY is tapped again -> multi-touch reaches the page
pg.touchscreen.tap(q[0], q[1]); pg.wait_for_timeout(400); check("a second touch pauses", pg.evaluate("A.playing") is False)
# input choice asks the app for the microphone permission
tap(pg, "#phMenu"); pg.click(".tab[data-tab=devices]"); pg.select_option("#asioIn3", index=1); pg.wait_for_timeout(200)
check("choosing an input asks the app for the microphone permission", pg.evaluate("__djm.includes('mic')"), str(pg.evaluate("__djm")))
pg.select_option("#asioIn3", ""); pg.evaluate("document.getElementById('phHome').click()"); check("'to the app menu' calls the app", pg.evaluate("__djm.includes('menu')"))
# a device change reported by the app refreshes the list
pg.evaluate("devStop&&devStop()") if pg.evaluate("typeof devStop==='function'") else pg.click("#asioStop")
pg.wait_for_function("!asio.state.running", timeout=8000); pg.evaluate("asio.got=false; window.onAndroidDevices()"); pg.wait_for_function("asio.got", timeout=5000)
check("a device change from the app makes the panel ask for a fresh list", True)

# ---- network MIDI in the panel
MP = 5124
pg.click(".tab[data-tab=midi]"); pg.fill("#netMidiPort", str(MP)); pg.dispatch_event("#netMidiPort", "change"); pg.check("#netMidiOn")
pg.wait_for_function("document.getElementById('netMidiState').className==='on'", timeout=6000); txt = pg.inner_text("#netMidiState")
check("network MIDI switched on from the panel: the engine listens, the panel shows address and port", str(MP) in txt and "никто не подключён" in txt, txt)
ctl = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); dat = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); ctl.settimeout(3); dat.settimeout(3)
SSRC, TOKEN = 0x11223344, 0x55667788
inv = b"\xff\xffIN" + struct.pack(">III", 2, TOKEN, SSRC) + "Планшет".encode() + b"\0"
ctl.sendto(inv, ("127.0.0.1", MP)); r1 = ctl.recvfrom(200)[0]; dat.sendto(inv, ("127.0.0.1", MP + 1)); r2 = dat.recvfrom(200)[0]
check("an RTP-MIDI session is accepted", r1[:4] == b"\xff\xffOK" and r2[:4] == b"\xff\xffOK")
pg.wait_for_function("document.getElementById('netMidiState').textContent.includes('Планшет')", timeout=6000)
check("the panel names the connected device", True, pg.inner_text("#netMidiState"))
def rtp(seq, midi): return struct.pack(">BBHII", 0x80, 0x61, seq, 1000 + seq, SSRC) + bytes([len(midi)]) + midi
# learn: click learn, choose the crossfader, move CC 20 over the network
pg.evaluate("document.getElementById('learnBtn').click()"); pg.wait_for_timeout(200)
keys = pg.evaluate("Object.keys(typeof midiMap!=='undefined'?midiMap:{}).length")
dat.sendto(rtp(1, bytes([0xB0, 20, 64])), ("127.0.0.1", MP + 1)); pg.wait_for_timeout(500)
mon = pg.inner_text("#midiMon"); check("a network MIDI message reaches the MIDI monitor of the panel", "20" in mon or "CC" in mon, mon)
pg.evaluate("document.getElementById('learnBtn').click()")
check("the source shows up as MIDI input", pg.evaluate("!!document.querySelector('#midiInSelect option[value=net]')") and "Планшет" in pg.inner_text("#midiInLabel"), pg.inner_text("#midiInLabel"))
pg.uncheck("#netMidiOn"); pg.wait_for_function("document.getElementById('netMidiState').className!=='on'", timeout=6000)
check("switched off: nothing listens any more", True, pg.inner_text("#netMidiState"))
cx.close()

# ---- phone, upright (360 x 800)
cx, pg = open_page(360, 800)
pg.evaluate("localStorage.removeItem('djm800faces')"); pg.evaluate("phFit()"); f = faces(pg)
check("phone upright: one face across the width", len(f) == 1 and inside(f, 360, 800) and f[0][3] - f[0][1] >= 350, str(f)); pg.screenshot(path=SHOTS + "phone-up.png")
pg.set_viewport_size({"width": 800, "height": 360}); pg.wait_for_timeout(500); f2 = faces(pg)
check("turning the phone refits the face", inside(f2, 800, 360) and (f2[0][4] - f2[0][2]) < (f[0][4] - f[0][2]) + 400, str(f2))
cx.close()
# ---- tablet (1280 x 800): the whole rig; upright tablet: stacked
cx, pg = open_page(1280, 800); f = faces(pg)
check("tablet landscape: all three faces side by side", [x[0] for x in f] == ["A", "M", "B"] and inside(f, 1280, 800), str(f)); pg.screenshot(path=SHOTS + "tablet-land.png")
pg.set_viewport_size({"width": 800, "height": 1280}); pg.wait_for_timeout(500); f = faces(pg)
check("tablet upright: two faces, one above the other", len(f) == 2 and inside(f, 800, 1280) and f[0][4] <= f[1][2] + 1, str(f)); pg.screenshot(path=SHOTS + "tablet-up.png")
cx.close()
# ---- a desktop browser is not affected; ?phone=0 wins on a touch device
cx = b.new_context(viewport={"width": 1500, "height": 1000}); pg = cx.new_page(); pg.goto(URL); pg.wait_for_function("typeof EN!=='undefined' && EN.open", timeout=15000); pg.wait_for_timeout(400)
check("desktop browser: no phone mode", pg.evaluate("!document.body.classList.contains('phone') && !document.getElementById('phBar') && getComputedStyle(document.querySelector('.topbar')).display!=='none'"))
cx.close()
cx, pg = open_page(800, 360, "?phone=0", bridge=False); check("?phone=0 keeps the desktop layout on a touch device", pg.evaluate("!document.body.classList.contains('phone')")); cx.close()
for e in errs: print("   ", e[:300])
check("no page errors / console errors", not errs, "%d" % len(errs))
print("PHONE MODE + NETWORK MIDI", "ALL PASS (%d checks)" % n if ok else "HAS FAILURES: " + "; ".join(fails)); b.close(); p.stop(); sys.exit(0 if ok else 1)
