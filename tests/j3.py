# Java window, part 3 (started after j2.py with its settings): what survives a restart, MIDI and keyboard mapping, window sizes
import sys, os, json; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
PHASE = int(os.environ.get("J3_PHASE", "1"))
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
ctl = lambda k, v: j("ctl", key=k, v=v); get = lambda k: j("get", key=k)["v"]; click = lambda k, **kw: j("click", key=k, **kw)
midi = lambda *d: j("midi", d=list(d))
VK = {"SPACE": 32, "ENTER": 10, "LEFT": 37, "RIGHT": 39, "Q": 81, "ESC": 27}
key = lambda name, up=False: j("vk", code=VK[name], up=up)
def tap(name): r = key(name); key(name, True); return r

if PHASE == 2:
    # ---- the learned bindings of phase 1 are still there after a restart
    maps = j("maps")["maps"]; mine = [m for m in maps if m.get("key") in ("fader1", "playA", "hi2", "cue1")]
    check("restart: learned MIDI and key bindings are kept", len(mine) >= 4 and j("maps")["opt"].get("pickup") is not None, "%d bindings, mine: %s" % (len(maps), [m.get("key") for m in mine]))
    midi(0xB3, 44, 127); w(100); check("restart: the learned CC still moves channel fader 1", get("fader1") == 1, str(get("fader1")))
    s = j.st(); check("restart: window size is restored", abs(j("shot", path=TP + "p2.png")["w"] - 1500) < 40, str(s["mix"]["scale"]))
    sys.exit(0 if j.done() else 1)

# ---- 1: settings written by j2.py
assert j.wait(lambda: j.st()["running"], 12), "device did not start by itself"
s = j.st(); d = j("dev")["settings"]
check("restart: the device starts by itself at 96 kHz / 512", "96000" in s["status"] and "512" in s["status"], s["status"][:100])
check("restart: output delay, limiter ceiling and record format are restored", d["o2"]["dly"] == 120 and d["limDb"] == -3 and d["lim"] and d["bits"] == 24 and s["limDb"] == -3, str(d))
j("demo"); assert j.wait(lambda: j.st()["A"]["has"] and j.st()["B"]["has"], 25)
j.stop(); ctl("trim1", 1); ctl("master", 1); j.start(); click("playA"); w(2500); click("playA"); sr, ch, y = j.stop()
pk = float(np.abs(y[sr:, :2]).max()); check("restart: the restored ceiling (−3 dBFS) is what the engine holds at 96 kHz", sr == 96000 and abs(db(pk) + 3) < 0.15, "%d Hz, peak %.2f dBFS" % (sr, db(pk)))
j("dev", set={"rate": 0, "buf": 0, "limDb": -0.3, "o2": {"dly": 0}}); ctl("trim1", 0.5); ctl("master", 0.75)

# ---- 2: MIDI learn through the table (learnStart) and by clicking a control on the rig in LEARN mode
n0 = j.st()["maps"]; t0 = j.st()["targets"]
check("all controls of the rig are in the mapping table (at least 150)", t0 >= 150, str(t0))
j("learn", key="fader1"); midi(0xB3, 44, 64); w(1300); a = j.st()        # after a CC is learned the program watches it for a moment (absolute knob or endless encoder?)
midi(0xB3, 44, 127); w(60); v1 = get("fader1"); midi(0xB3, 44, 0); w(60); v0 = get("fader1"); midi(0xB3, 44, 64); w(60); vm = get("fader1")
check("learn fader1 <- CC 44 on channel 4: the fader follows the controller (0 / 64 / 127)", a["learn"] is None and a["maps"] >= n0 and v1 == 1 and v0 == 0 and abs(vm - 0.504) < 0.01, "%s %s %s" % (v0, vm, v1))
j("learn", key="playA"); midi(0x92, 60, 127); midi(0x82, 60, 0); w(100)
p0 = j.st()["A"]["playing"]; midi(0x92, 60, 127); midi(0x82, 60, 0); w(150); p1 = j.st()["A"]["playing"]; midi(0x92, 60, 127); midi(0x82, 60, 0); w(150); p2 = j.st()["A"]["playing"]
check("learn PLAY A <- note 60: each press toggles play / pause", p1 != p0 and p2 == p0, "%s %s %s" % (p0, p1, p2))
hi = get("hi2"); j("learn", mode=True); click("hi2"); j("drag", key="hi2", dy=-80); t = j.st()["learn"]; lowv = get("hi2")
midi(0xB0, 77, 10); w(1300); j("learn", mode=False); midi(0xB0, 77, 127); w(80); h1 = get("hi2")
check("LEARN mode: a click on the HI knob of channel 2 picks it (and does not move it), the next CC is bound to it", t == "hi2" and h1 == 1 and lowv == 0.5, "target %s, hi2 %.2f, after the drag %.2f, after CC 127: %.2f" % (t, hi, lowv, h1))
ctl("hi2", 0.5)
# jog by MIDI (relative encoder): 64 ticks forward of 256 per turn = a quarter turn = about 0.45 s on a paused deck
j("learn", key="jogA"); midi(0xB1, 33, 65); midi(0xB1, 33, 65); midi(0xB1, 33, 65); w(1300)
if j.st()["A"]["playing"]: click("playA")
w(300); pa = j.st()["A"]["pos"]
for i in range(64): midi(0xB1, 33, 65); w(6)
w(400); pb = j.st()["A"]["pos"]
check("jog bound to a relative encoder moves the paused deck forward", 0.15 < pb - pa < 0.8, "%.3f s for a quarter turn" % (pb - pa))

# ---- 3: computer keyboard through real key events
if j.st()["A"]["playing"]: click("playA")
r1 = tap("SPACE"); w(150); k1 = j.st()["A"]["playing"]; tap("SPACE"); w(150); k2 = j.st()["A"]["playing"]
check("keyboard: Space plays / pauses deck A", r1["used"] and k1 and not k2, str(r1))
ctl("xf", 0.5); tap("RIGHT"); tap("RIGHT"); x1 = get("xf"); tap("LEFT"); tap("LEFT"); tap("LEFT"); x2 = get("xf")
check("keyboard: arrows move the crossfader in steps", x1 > 0.5 and x2 < 0.5, "%.3f, %.3f" % (x1, x2)); ctl("xf", 0.5)
j("learn", key="cue1"); r = tap("Q"); w(100); c0 = j.st()["mix"]["cue"][0]; tap("Q"); w(100); c1 = j.st()["mix"]["cue"][0]; tap("Q")
check("keyboard learn: key Q bound to CUE 1 toggles it", c1 != c0, "%s -> %s" % (c0, c1))
j("learn", key="cue2"); r = tap("ESC"); check("Esc cancels learning", j.st()["learn"] is None)

# ---- 4: export / import
n1 = j.st()["maps"]; txt = j("mapsExport")["text"]; obj = json.loads(txt)
j("mapsClear"); nc = j.st()["maps"]; midi(0xB3, 44, 127); ctl("fader1", 0.3); midi(0xB3, 44, 127); w(60); dead = get("fader1")
ni = j("mapsImport", text=txt)["n"]; midi(0xB3, 44, 127); w(60); live = get("fader1")
check("export -> clear -> import brings every binding back", obj.get("app") == "DJM800-DJ-App" and nc == 0 and dead == 0.3 and j.st()["maps"] == n1 and live == 1, "%d bindings, cleared %d, imported %s" % (n1, nc, ni))

# ---- 5: window sizes: everything stays inside the window, the rig scales
ok = True; info = []
for (W, H) in ((1280, 720), (1366, 768), (1600, 900), (1740, 1020)):
    j("size", w=W, h=H); w(500); sh = j("shot", path=TP + "size_%d.png" % W); sc = j.st()["mix"]["scale"]
    pts = [j("click", key=k) for k in ("ejectA", "tempoRangeB", "limiter", "cue4")]      # widgets near the edges still take clicks
    inside = all(0 <= p["x"] <= sh["w"] and 0 <= p["y"] <= sh["h"] for p in pts)
    info.append("%dx%d scale %.2f" % (sh["w"], sh["h"], sc)); ok &= inside and 0.45 < sc <= 1.6
    j("click", key="limiter"); j("click", key="cue4")                                   # undo the two toggles (eject / range are harmless)
check("window from 1280×720 to 1740×1020: the rig scales and stays inside the window", ok, ", ".join(info))
check("limiter still on after the size test", j.st()["limOn"])
for i in range(5): j("tab", i=i); w(250); j("shot", path=TP + "tab%d.png" % i)
j("tab", i=0); j("size", w=1500, h=900); w(400); j("flush")
errs = [l for l in j.st(log=300)["log"] if "(!)" in l or "Exception" in l]
check("no errors in the log", not errs, str(errs[:3]))
sys.exit(0 if j.done() else 1)
