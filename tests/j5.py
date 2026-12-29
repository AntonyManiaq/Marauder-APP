# Java window, part 5: remote control (a phone and a tablet in a real browser engine) and RTP-MIDI into the MIDI mapping
import sys, os, json, socket, struct, time; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
from playwright.sync_api import sync_playwright
def shot(page, path):   # a picture for the documentation; a slow machine (Wine) must not fail the run because of it
    try: page.screenshot(path=path, timeout=20000)
    except Exception as e: print("  note: no screenshot %s (%s)" % (path, str(e).splitlines()[0]))
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
RP, MP = 8861, 5114
net = j("net")
check("first start: remote and RTP-MIDI are off, a PIN is prepared", not net["remote"] and not net["rtp"] and len(net["pin"]) == 6 and not net["status"]["remote"]["on"], str(net)[:200])
def refused(port):
    try: socket.create_connection(("127.0.0.1", port), timeout=1).close(); return False
    except OSError: return True
check("no port is open on the network", refused(RP) and refused(8850))
j("net", set={"remote": True, "port": RP, "pin": "246810", "rtp": True, "rtpPort": MP, "rtpName": "DJM J5"})
assert j.wait(lambda: j("net")["status"]["remote"]["on"] and j("net")["status"]["rtp"]["on"], 5), "net not started"
net = j("net")
check("tab shows the address with the PIN and the session", ":%d" % RP in net["lRemote"] and "246810" in net["lRemote"] and "DJM J5" in net["lRtp"] and "не подключены" in net["lClients"], net["lRemote"] + " | " + net["lRtp"])
j("demo"); assert j.wait(lambda: j.st()["lib"] >= 2, 30); w(300)
URL = "http://127.0.0.1:%d/" % RP
where = lambda k: j("where", key=k)
A = lambda: j.st()["A"]

with sync_playwright() as p:
    br = p.chromium.launch()
    # ---------------- phone, portrait: one face per page
    ph = br.new_context(viewport={"width": 390, "height": 844}, device_scale_factor=3, has_touch=True, is_mobile=True)
    pg = ph.new_page(); pg.goto(URL)
    pg.wait_for_selector("#login.show")
    pg.fill("#pin", "111111"); pg.click("#go")
    pg.wait_for_function("document.getElementById('msg').textContent.length > 0")
    check("wrong PIN: the page says so and stays on the PIN screen", "PIN" in pg.inner_text("#msg") and pg.is_visible("#login"), pg.inner_text("#msg"))
    pg.fill("#pin", "246810"); pg.click("#go")
    pg.wait_for_function("window.__remote.authed && window.__remote.stats.frames > 0", timeout=15000)
    w(600)
    r = pg.evaluate("({shown: window.__remote.shown, scale: window.__remote.scale, n: document.querySelectorAll('#stage canvas').length})")
    check("phone: one face on the screen (deck A first)", r["shown"] == [0] and r["n"] == 1, str(r))
    def box(page, f): return page.evaluate("(f) => { const c = document.querySelector('#stage canvas[data-f=\"' + f + '\"]'); if (!c) return null; const r = c.getBoundingClientRect(); return {x: r.left, y: r.top, w: r.width, h: r.height, cw: c.width, ch: c.height}; }", f)
    b = box(pg, 0)
    check("the face fills the width of the phone and is sharp (canvas larger than its CSS size)", abs(b["w"] - 390) <= 1 and b["cw"] >= 2 * 560 * 0.69, str(b))
    def lit(page, f):      # share of pixels that are not near-black, and the number of distinct colours (a painted console has thousands)
        return page.evaluate("""(f) => { const c = document.querySelector('#stage canvas[data-f="' + f + '"]'); const d = c.getContext('2d').getImageData(0, 0, c.width, c.height).data;
            let n = 0; const s = new Set(); for (let i = 0; i < d.length; i += 4 * 37) { if (d[i] + d[i+1] + d[i+2] > 60) n++; s.add((d[i] >> 3) << 10 | (d[i+1] >> 3) << 5 | d[i+2] >> 3); } return [n / (d.length / 148), s.size]; }""", f)
    l = lit(pg, 0)
    check("the console is painted on the phone", l[0] > 0.25 and l[1] > 300, str(l))
    shot(pg, "/tmp/jt/remote-phone-A.png")
    def pt(page, key):
        q = where(key); bb = box(page, q["f"]); return bb["x"] + q["x"] / 560 * bb["w"], bb["y"] + q["y"] / 656 * bb["h"]
    # load a track into A through the library page of the remote
    pg.click("#tL"); pg.wait_for_selector("#list .tr")
    rows = pg.locator("#list .tr").count()
    check("library page lists the tracks of the computer", rows == j.st()["lib"] and rows >= 2, str(rows))
    pg.locator("#list .tr button.a").first.tap(); assert j.wait(lambda: A()["has"], 5), "track not loaded"
    pg.locator("#list .tr button.b").nth(1).tap(); assert j.wait(lambda: j.st()["B"]["has"], 5)
    pg.wait_for_selector("#list .tr button.a.on")
    check("track loaded into deck A and B from the phone; the list marks them", A()["has"] and pg.locator("#list .tr button.b.on").count() == 1)
    pg.click("#tL"); w(500)
    # PLAY with a finger
    x, y = pt(pg, "playA"); pg.touchscreen.tap(x, y)
    check("PLAY tapped on the phone starts deck A on the computer", j.wait(lambda: A()["playing"], 3))
    p0 = A()["pos"]; w(1000)
    check("deck runs", A()["pos"] - p0 > 0.7, "%.2f" % (A()["pos"] - p0))
    f0 = pg.evaluate("window.__remote.stats.frames"); w(1500); f1 = pg.evaluate("window.__remote.stats.frames")
    check("the phone receives moving pictures while the deck plays (jog, time)", (f1 - f0) / 1.5 >= 5, "%.1f frames/s" % ((f1 - f0) / 1.5))
    x, y = pt(pg, "playA"); pg.touchscreen.tap(x, y)
    check("PLAY tapped again pauses", j.wait(lambda: not A()["playing"], 3))
    # tempo slider dragged with a finger (CDP touch events: down, moves, up)
    cdp = ph.new_cdp_session(pg)
    def touch(kind, pts): cdp.send("Input.dispatchTouchEvent", {"type": kind, "touchPoints": [{"x": a, "y": b_, "id": i} for i, (a, b_) in pts.items()]})
    def drag(page, key, dx, dy, steps=8, tid=1):
        x, y = pt(page, key); touch("touchStart", {tid: (x, y)})
        for s in range(1, steps + 1): touch("touchMove", {tid: (x + dx * s / steps, y + dy * s / steps)}); time.sleep(0.03)
        touch("touchEnd", {}); time.sleep(0.25)
    j("ctl", key="tempoA", v=0.5); t0 = j("get", key="tempoA")["v"]
    drag(pg, "tempoA", 0, 60); t1 = j("get", key="tempoA")["v"]
    check("tempo slider follows the finger", t1 > t0 + 0.1, "%.3f -> %.3f" % (t0, t1))
    # mixer page; two fingers at once: channel fader 1 down, channel fader 2 up
    pg.click("#tM"); pg.wait_for_function("window.__remote.shown[0] === 1"); w(700)
    check("MIX page shows the mixer face", box(pg, 1) is not None and box(pg, 0) is None and lit(pg, 1)[1] > 300)
    shot(pg, "/tmp/jt/remote-phone-mixer.png")
    j("ctl", key="fader1", v=0.5); j("ctl", key="fader2", v=0.5); w(200)
    (x1, y1), (x2, y2) = pt(pg, "fader1"), pt(pg, "fader2")
    touch("touchStart", {1: (x1, y1)}); touch("touchStart", {1: (x1, y1), 2: (x2, y2)})
    for s in range(1, 9): touch("touchMove", {1: (x1, y1 + 5 * s), 2: (x2, y2 - 5 * s)}); time.sleep(0.03)
    held = j("net")["clients"][0]["held"]
    touch("touchEnd", {}); w(300)
    v1, v2 = j("get", key="fader1")["v"], j("get", key="fader2")["v"]
    check("two fingers move two faders at the same time, in opposite directions", v1 < 0.4 and v2 > 0.6 and held == 2, "fader1 %.3f, fader2 %.3f, held %d" % (v1, v2, held))
    check("nothing stays held after the fingers lift", j("net")["clients"][0]["held"] == 0)
    # knob: drag up turns it, double tap returns it to its default
    k0 = j("get", key="hi1")["v"]; drag(pg, "hi1", 0, -40); k1 = j("get", key="hi1")["v"]
    check("EQ knob turns with a vertical drag", k1 > k0 + 0.1, "%.3f -> %.3f" % (k0, k1))
    x, y = pt(pg, "hi1"); pg.touchscreen.tap(x, y); time.sleep(0.08); pg.touchscreen.tap(x, y); w(300)
    check("double tap returns the knob to its default", abs(j("get", key="hi1")["v"] - k0) < 1e-6, str(j("get", key="hi1")["v"]))
    # the picture on the phone follows a change made on the computer
    def patch(page, key, r=10):
        q = where(key); return page.evaluate("""([f, x, y, r]) => { const c = document.querySelector('#stage canvas[data-f="' + f + '"]'); const k = c.width / 560;
            const d = c.getContext('2d').getImageData(Math.round((x - r) * k), Math.round((y - r) * k), Math.round(2 * r * k), Math.round(2 * r * k)).data; let s = 0; for (let i = 0; i < d.length; i += 4) s += d[i] + d[i+1] + d[i+2]; return s / (d.length / 4); }""", [q["f"], q["x"], q["y"], r])
    b0 = patch(pg, "cue1"); j("click", key="cue1"); w(500); b1 = patch(pg, "cue1"); j("click", key="cue1"); w(500); b2 = patch(pg, "cue1")
    check("a button lit on the computer lights up on the phone and goes dark again", b1 > b0 * 1.3 and abs(b2 - b0) < b0 * 0.1, "%.0f -> %.0f -> %.0f" % (b0, b1, b2))
    net = j("net"); c0 = net["clients"][0]
    check("tab lists the phone; frames are confirmed (no backlog)", "Подключено пультов: 1" in net["lClients"] and c0["wait"] <= 2 and c0["frames"] > 5 and c0["mask"] == 2, str(c0))

    # ---------------- tablet, landscape: the whole console; both remotes at once
    tb = br.new_context(viewport={"width": 1280, "height": 800}, device_scale_factor=2, has_touch=True)
    tg = tb.new_page(); tg.goto(URL + "#pin=246810")
    tg.wait_for_function("window.__remote.authed && window.__remote.stats.frames > 0", timeout=15000); w(1200)
    r = tg.evaluate("({shown: window.__remote.shown, n: document.querySelectorAll('#stage canvas').length})")
    check("tablet: PIN from the address, all three faces side by side", r["shown"] == [0, 1, 2] and r["n"] == 3, str(r))
    bx = [box(tg, f) for f in range(3)]
    check("the three faces fill the width in order A, mixer, B", bx[0]["x"] < bx[1]["x"] < bx[2]["x"] and bx[2]["x"] + bx[2]["w"] <= 1280.5 and bx[0]["w"] > 400 and all(lit(tg, f)[1] > 300 for f in range(3)), str(bx))
    shot(tg, "/tmp/jt/remote-tablet.png")
    x, y = pt(tg, "playB"); tg.touchscreen.tap(x, y)
    check("PLAY B tapped on the tablet", j.wait(lambda: j.st()["B"]["playing"], 3))
    x, y = pt(tg, "playB"); tg.touchscreen.tap(x, y); w(300)
    b0 = patch(pg, "cue2"); x, y = pt(tg, "cue2"); tg.touchscreen.tap(x, y); w(600); b1 = patch(pg, "cue2")
    check("what the tablet switches is seen on the phone too", j.st()["mix"]["cue"][1] and b1 > b0 * 1.3, "%.0f -> %.0f" % (b0, b1))
    x, y = pt(tg, "cue2"); tg.touchscreen.tap(x, y)
    check("two remotes are listed", len(j("net")["clients"]) == 2)
    # tablet turned upright: two faces stacked
    tg.set_viewport_size({"width": 800, "height": 1280}); w(1200)
    r = tg.evaluate("({shown: window.__remote.shown, col: document.getElementById('stage').className})")
    check("tablet upright: two faces one above the other", r["shown"] == [0, 1] and r["col"] == "col" and lit(tg, 1)[1] > 300, str(r))
    tg.click("#tB"); w(900)
    r = tg.evaluate("window.__remote.shown")
    check("button B turns the page to mixer + deck B", r == [1, 2] and lit(tg, 2)[1] > 300, str(r))
    shot(tg, "/tmp/jt/remote-tablet-upright.png")
    tb.close(); w(500)
    check("a closed remote disappears from the list", len(j("net")["clients"]) == 1)

    # ---------------- load on the window while a deck plays and a phone watches
    j("perf"); x, y = 0, 0
    pg.click("#tA"); w(500); j("click", key="playA"); j("click", key="playB"); w(3000)
    perf = j("perf"); net = j("net"); j("click", key="playA"); j("click", key="playB")
    check("painting for the remote takes a small part of the window's time", net["paintMs"] < 25, "%.1f ms per round" % net["paintMs"])
    print("     remote: %.1f ms per round, %d frames, %.0f KB sent to the phone" % (net["paintMs"], net["clients"][0]["frames"], net["clients"][0]["bytes"] / 1024))

    # ---------------- the engine drops the phone when the PIN changes; the page asks again
    j("net", set={"pin": "135790"})
    pg.wait_for_selector("#login.show", timeout=15000)
    check("PIN changed on the computer: the phone is disconnected and asked for the new PIN", pg.is_visible("#pin") and len(j("net")["clients"]) == 0)
    pg.fill("#pin", "135790"); pg.click("#go"); pg.wait_for_function("window.__remote.authed", timeout=10000); w(800)
    check("the new PIN connects again and the picture comes back", lit(pg, 0)[1] > 300)
    ph.close(); br.close()

# ---------------- RTP-MIDI -> MIDI learn -> control
ctl = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); ctl.settimeout(2); ctl.bind(("127.0.0.1", 0))
dat = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); dat.settimeout(2); dat.bind(("127.0.0.1", 0))
SSRC = 0x55667788
inv = b"\xff\xffIN" + struct.pack(">III", 2, 0x1234, SSRC) + b"Test Pad\0"
ctl.sendto(inv, ("127.0.0.1", MP)); ctl.recvfrom(200); dat.sendto(inv, ("127.0.0.1", MP + 1)); dat.recvfrom(200)
check("tab lists the network MIDI session", j.wait(lambda: "Test Pad" in j("net")["lPeers"], 3), j("net")["lPeers"])
seq = [0]
def midi(*b):
    seq[0] += 1
    dat.sendto(struct.pack(">BBHII", 0x80, 0x61, seq[0], seq[0], SSRC) + bytes([len(b)]) + bytes(b), ("127.0.0.1", MP + 1)); time.sleep(0.08)
j("mapsClear"); j("learn", key="fader3"); midi(0xB0, 21, 64)
maps = j("maps")["maps"]
check("MIDI learn takes a message that came over the network", len(maps) == 1 and maps[0]["key"] == "fader3" and maps[0]["n"] == 21, str(maps))
w(1300)        # after learning a CC the program watches for a moment what kind of control it is
midi(0xB0, 21, 0); midi(0xB0, 21, 127); w(150)
check("network CC moves the fader", abs(j("get", key="fader3")["v"] - 1) < 0.01, str(j("get", key="fader3")))
midi(0xB0, 21, 32); w(150)
check("and again", abs(j("get", key="fader3")["v"] - 32 / 127) < 0.01, str(j("get", key="fader3")))
j("learn", key="playA"); midi(0x90, 36, 100); midi(0x80, 36, 0)
was = A()["playing"]; midi(0x90, 36, 100); midi(0x80, 36, 0); w(200)
check("network note presses PLAY", A()["playing"] != was and "RTP-MIDI" in " ".join(j.st(log=30)["log"]), str(j.st()["monitor"]))
if A()["playing"]: j("click", key="playA")
j("mapsClear")

# ---------------- switched off: closed; the settings are kept for the next start
j("net", set={"remote": False, "rtp": False}); w(600)
net = j("net")
check("switched off: ports closed, tab says so", refused(RP) and "выключен" in net["lRemote"] and "выключен" in net["lRtp"], net["lRemote"])
j("net", set={"remote": True}); assert j.wait(lambda: not refused(RP), 5); j("flush")
cfg = json.load(open("/tmp/jt/cfg/settings.json"))["net"]
check("settings saved", cfg["remote"] is True and cfg["rtp"] is False and cfg["pin"] == "135790" and cfg["port"] == RP, str(cfg))
sys.exit(0 if j.done() else 1)
