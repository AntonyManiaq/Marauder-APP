# Java window, part 6 (12.3): the two jog settings - JOG SENS and JOG ACCEL. Real mouse events on the painted jog and
# MIDI events, the bend the deck really gets, the pitch of the sound that leaves the engine.
#   J6_PHASE=1: everything, then the knobs are left at chosen values;  J6_PHASE=2 (after a restart): they are still there
import sys, os, math, time; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
A = lambda: j.st()["A"]
ctl = lambda k, v: j("ctl", key=k, v=v)
get = lambda k: j("get", key=k)["v"]
sens = lambda x: 0.01 * 40 ** x          # the law of the SENS knob
if os.environ.get("J6_PHASE") == "2":
    a, b = A(), j.st()["B"]
    check("after a restart the jog settings are where they were left (deck A: 0.25 / 0.8, deck B: 0.9 / 0)",
          abs(get("jogAdjA") - 0.25) < 1e-6 and abs(get("jogAccA") - 0.8) < 1e-6 and abs(get("jogAdjB") - 0.9) < 1e-6 and get("jogAccB") == 0
          and abs(a["jogSens"] - sens(0.25)) < 1e-6 and abs(a["jogAcc"] - 2.4) < 1e-6 and abs(b["jogSens"] - sens(0.9)) < 1e-6 and b["jogAcc"] == 0,
          str([get("jogAdjA"), get("jogAccA"), get("jogAdjB"), get("jogAccB"), a["jogSens"], a["jogAcc"]]))
    check("the other knobs start at their defaults as before", get("brakeA") == 0 and get("hi2") == 0.5, str([get("brakeA"), get("hi2")]))
    sys.exit(0 if j.done() else 1)

if j.st()["running"]: j.stop()
j("add", files=[M + "sine1k.mp3"])
assert j.wait(lambda: j.st()["lib"] >= 1, 60), "file not decoded"
w(300); j("load", deck="A", i=0); w(250)

# ---------- the knobs
a = A()
check("two knobs per deck, defaults: SENS 6.3 % per unit of wheel speed, ACCEL 1",
      all(k in j("targets")["keys"] for k in ["jogAdjA", "jogAccA", "jogAdjB", "jogAccB"]) and abs(a["jogSens"] - 0.0632) < 0.0005 and abs(a["jogAcc"] - 1) < 1e-9 and get("jogAdjA") == 0.5,
      "%s %s" % (a["jogSens"], a["jogAcc"]))
ctl("jogAdjA", 0); ctl("jogAccA", 0); lo = A(); ctl("jogAdjA", 1); ctl("jogAccA", 1); hi = A(); b = j.st()["B"]
check("range of the knobs: SENS 1 % ... 40 %, ACCEL 0 ... 3; the knobs of deck A do not move the settings of deck B",
      abs(lo["jogSens"] - 0.01) < 1e-9 and lo["jogAcc"] == 0 and abs(hi["jogSens"] - 0.40) < 1e-9 and abs(hi["jogAcc"] - 3) < 1e-9 and abs(b["jogSens"] - 0.0632) < 0.0005 and abs(b["jogAcc"] - 1) < 1e-9,
      "%s %s / %s %s / B %s %s" % (lo["jogSens"], lo["jogAcc"], hi["jogSens"], hi["jogAcc"], b["jogSens"], b["jogAcc"]))
pa, pb = j("where", key="jogAdjA"), j("where", key="jogAccA")
check("the ACCEL knob is on the deck next to the SENS knob", pa and pb and 20 < math.hypot(pb["x"] - pa["x"], pb["y"] - pa["y"]) < 80, "%s %s" % (pa, pb))

# ---------- the wheel turned by the mouse on its rim while the deck plays
R = 172 * j.st()["mix"]["scale"]                       # the rim: outside 0.8 of the radius (inside: the platter, scratch)
def turn(step, n, pause, direction=1):
    """n movements of `step` radians, `pause` ms apart. Returns (speed of the wheel in units of 33 1/3 rpm - from the
    clock, not from what was asked for -, mean bend while it moved, the bends read).
    The speed is taken from the median time between two movements: one stall of the test machine (seen under Wine:
    4 s in the middle of a turn) must not count as a slower wheel - the bends are read while the wheel moves."""
    j("press", key="jogA", dx=int(R), dy=0); ts = [time.time()]; bends = []
    for i in range(1, n + 1):
        w(pause); an = direction * i * step; j("move", key="jogA", dx=int(round(R * math.cos(an))), dy=int(round(R * math.sin(an)))); ts.append(time.time())
        if i > n // 3: bends.append(A()["bend"])
    j("release", key="jogA", dx=int(R * math.cos(direction * n * step)), dy=int(R * math.sin(direction * n * step)))
    dt = sorted(b - a for a, b in zip(ts, ts[1:]))[n // 2]; mid = sorted(bends)[len(bends) // 6: len(bends) - len(bends) // 6]     # the mean without the readings next to a stall
    return step / dt / 3.49, sum(mid) / len(mid), bends
def settle(): w(700)

ctl("jogAdjA", 0.5); ctl("jogAccA", 0)
j.start(); j("click", key="playA"); w(800)
p0 = A()
v1, b1, _ = turn(0.05, 40, 20); settle()
check("ACCEL 0: the bend is the wheel speed times the sensitivity (6.3 % per unit)", A()["playing"] and b1 > 0 and abs(b1 / (sens(0.5) * v1) - 1) < 0.35, "wheel %.2f -> bend %.4f, %.4f expected" % (v1, b1, sens(0.5) * v1))
v2, b2, _ = turn(0.05, 40, 20, -1); settle()
check("the other direction slows the track down by the same amount", b2 < 0 and abs(abs(b2) / (sens(0.5) * abs(v2)) - 1) < 0.35, "wheel %.2f -> bend %.4f" % (v2, b2))
after = A()
check("when the wheel stops the bend ends and the deck plays on at its own speed", after["bend"] == 0 and after["playing"] and after["rate"] == 1, str([after["bend"], after["rate"]]))
ctl("jogAdjA", 0.25); v3, b3, _ = turn(0.05, 40, 20); settle()
ctl("jogAdjA", 0.9); v4, b4, _ = turn(0.05, 40, 20); settle()
r = (b4 / v4) / (b3 / v3)
check("SENS: the same movement bends 11 times more at 0.9 than at 0.25 (27.6 % and 2.5 % per unit)", abs(r / (sens(0.9) / sens(0.25)) - 1) < 0.35 and abs(b3 / (sens(0.25) * v3) - 1) < 0.35, "ratio %.1f (%.1f expected); %.4f at wheel %.2f" % (r, sens(0.9) / sens(0.25), b3, v3))

# acceleration: a slow and a fast movement with the same sensitivity
ctl("jogAdjA", 0.5); ctl("jogAccA", 0)
vs0, bs0, _ = turn(0.02, 40, 20); settle(); vf0, bf0, _ = turn(0.10, 40, 20); settle()
ctl("jogAccA", 2 / 3.0)                                 # ACCEL 2
vs2, bs2, _ = turn(0.02, 40, 20); settle(); vf2, bf2, _ = turn(0.10, 40, 20); settle()
lin = (bf0 / vf0) / (bs0 / vs0); acc = (bf2 / vf2) / (bs2 / vs2); want = (1 + 2 * vf2) / (1 + 2 * vs2)
check("ACCEL 0: slow and fast movements get the same bend per unit of wheel speed", abs(lin - 1) < 0.3, "ratio %.2f (wheel %.2f and %.2f)" % (lin, vs0, vf0))
check("ACCEL 2: a fast movement gets more bend per unit of wheel speed than a slow one, by (1 + 2 v)", acc > 1.4 and abs(acc / want - 1) < 0.35, "ratio %.2f, %.2f expected (wheel %.2f and %.2f)" % (acc, want, vs2, vf2))
slow = (bs2 / vs2) / (bs0 / vs0)
check("ACCEL 2 leaves slow, fine movements nearly as they are (less than 1.6 times more bend at a slow wheel)", slow < 1.6, "slow wheel %.2f: %.2f times" % (vs2, slow))
print("     numbers: ACCEL 0 slow wheel %.2f -> %.4f, fast %.2f -> %.4f; ACCEL 2 slow %.2f -> %.4f, fast %.2f -> %.4f" % (vs0, bs0, vf0, bf0, vs2, bs2, vf2, bf2))
ctl("jogAdjA", 1); ctl("jogAccA", 1); vm, bm, bl = turn(0.12, 40, 15); settle()
check("the bend never passes 60 % (SENS and ACCEL fully right, fast wheel)", max(bl) <= 0.6 + 1e-9 and max(bl) > 0.55, "largest %.3f at wheel %.2f" % (max(bl), vm))

# ---------- what leaves the engine: the pitch of the 1 kHz track while the wheel turns steadily
ctl("jogAdjA", 0.5); ctl("jogAccA", 1 / 3.0)
sr, ch, y = j.stop(); j.start(); w(600)
t0 = time.time(); j("press", key="jogA", dx=int(R), dy=0); marks = []
for i in range(1, 91):
    w(20); an = i * 0.05; j("move", key="jogA", dx=int(round(R * math.cos(an))), dy=int(round(R * math.sin(an))))
    if i in (30, 80): marks.append((time.time(), A()["bend"]))
el = time.time() - t0; j("release", key="jogA", dx=int(R * math.cos(4.5)), dy=int(R * math.sin(4.5))); w(1200)
sr, ch, y = j.stop()
v = 90 * 0.05 / el / 3.49; want = sens(0.5) * v * (1 + v)
# the dump began 0.6 s (+ start-up) before the press; the middle of the movement is looked for as the highest pitch
best = max(peakf(y, sr, 0, s / 10.0, s / 10.0 + 0.5) for s in range(2, int(len(y) / sr * 10) - 6))
tail = peakf(y, sr, 0, len(y) / sr - 0.7, len(y) / sr - 0.1)
check("defaults (SENS 0.5, ACCEL 1): the sound follows - 1 kHz rises by the bend while the wheel turns and is back at 1 kHz after it",
      abs((best / 1000 - 1) / want - 1) < 0.35 and abs(tail - 1000) < 3, "wheel %.2f: %.0f Hz (%.0f expected), afterwards %.0f Hz" % (v, best, 1000 * (1 + want), tail))
print("     numbers: wheel %.2f -> %.0f Hz (%.0f by the formula), afterwards %.0f Hz" % (v, best, 1000 * (1 + want), tail))
j.start(); w(300)

# ---------- the platter (inside the rim) is not touched by the settings: it still holds the record
ctl("jogAdjA", 0); ctl("jogAccA", 1)
p0 = A()["pos"]; Rp = 60 * j.st()["mix"]["scale"]
j("press", key="jogA", dx=int(Rp), dy=0); w(300); held = [A()["pos"]]; w(300); held.append(A()["pos"])
j("release", key="jogA", dx=int(Rp), dy=0); w(500)
check("the platter still holds the record whatever the two knobs say (vinyl mode)", abs(held[1] - held[0]) < 0.02 and A()["pos"] > held[1] + 0.2, "%.3f -> %.3f -> %.3f" % (held[0], held[1], A()["pos"]))
j("click", key="playA"); w(300); p0 = A()["pos"]
j("press", key="jogA", dx=int(Rp), dy=0)
for i in range(1, 13): w(30); j("move", key="jogA", dx=int(Rp * math.cos(i * 0.13)), dy=int(Rp * math.sin(i * 0.13)))
w(30); j("release", key="jogA", dx=int(Rp * math.cos(1.56)), dy=int(Rp * math.sin(1.56))); w(300); pj = A()["pos"]
check("a paused deck is moved by the wheel as before (a quarter turn = about 0.45 s), also with SENS at its lowest", 0.25 < pj - p0 < 0.65, "%.3f s" % (pj - p0))

# ---------- the wheel of a MIDI controller (relative encoder, 256 ticks per turn)
midi = lambda *d: j("midi", d=list(d))
j("learn", key="jogA"); midi(0xB1, 33, 65); midi(0xB1, 33, 65); midi(0xB1, 33, 65); w(1300)
ctl("jogAdjA", 0.5); ctl("jogAccA", 0)
if not A()["playing"]: j("click", key="playA")
w(500)
def ticks(val, n=70, pause=6):
    t0 = time.time(); bs = []
    for i in range(n):
        midi(0xB1, 33, val); w(pause)
        if i > n // 2 and i % 5 == 0: bs.append(A()["bend"])
    return n / 256.0 * 2 * math.pi / (time.time() - t0) / 3.49, sum(bs) / len(bs)
vf, bf = ticks(65); settle(); vb, bb = ticks(63); settle()
check("MIDI wheel while the deck plays: the same law (ACCEL 0), forwards and backwards", bf > 0 and bb < 0 and abs(bf / (sens(0.5) * vf) - 1) < 0.4 and abs(-bb / (sens(0.5) * vb) - 1) < 0.4,
      "wheel %.2f -> %.4f (%.4f expected), back %.4f" % (vf, bf, sens(0.5) * vf, bb))
ctl("jogAccA", 1); va, ba = ticks(65); settle()
check("MIDI wheel with ACCEL 3: the same movement bends (1 + 3 v) times more", abs((ba / va) / (bf / vf) / (1 + 3 * va) - 1) < 0.4, "wheel %.2f -> %.4f, %.4f expected" % (va, ba, sens(0.5) * va * (1 + 3 * va)))
midi(0xB2, 40, 100)
j("learn", key="jogAccA"); midi(0xB2, 40, 64); w(1300); midi(0xB2, 40, 0); w(80); z = get("jogAccA"); midi(0xB2, 40, 127); w(80)
check("the ACCEL knob can be bound to a MIDI control like every other knob", z == 0 and get("jogAccA") == 1 and abs(A()["jogAcc"] - 3) < 1e-9, "%s -> %s" % (z, get("jogAccA")))
j("mapsClear")
j("click", key="playA"); w(200)
if j.st()["running"]: j.stop()

# ---------- left for phase 2
ctl("jogAdjA", 0.25); ctl("jogAccA", 0.8); ctl("jogAdjB", 0.9); ctl("jogAccB", 0); ctl("hi2", 0.9); ctl("brakeA", 0.7)
j("flush")
st = j.st()
check("no errors in the log", not any("(!)" in l for l in j.st(log=60)["log"]), str([l for l in j.st(log=60)["log"] if "(!)" in l]))
sys.exit(0 if j.done() else 1)
