# part 6 (12.3): the two jog settings in the HTML panel - JOG SENS and JOG ACCEL (the same law as in the Java window, tests/j6.py)
from lib import *
import math, time
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
sens = lambda x: 0.01 * 40 ** x
if ev("asio.state.running"): t.stop()
ev("localStorage.removeItem('djm800-jog-v1')"); pg.reload(); pg.wait_for_function("typeof EN!=='undefined' && EN.open && typeof asio!=='undefined' && asio.got", timeout=15000); w(400); pg.click(".tab[data-tab=devices]")
pg.click("#asioReset"); w(300); pg.click("#demoTop"); pg.wait_for_function("A.buffer&&B.buffer", timeout=20000); w(300)
d = ev("[A.jogSens, A.jogAcc, ctl.jogAdjA.v, ctl.jogAccA.v, B.jogSens, B.jogAcc]")
check("two knobs per deck, defaults: SENS 6.3 % per unit of wheel speed, ACCEL 1", abs(d[0] - 0.0632) < 0.0005 and abs(d[1] - 1) < 1e-9 and d[2] == 0.5 and abs(d[4] - d[0]) < 1e-12 and d[5] == d[1], str(d))
ev("ctl.jogAdjA.set(0); ctl.jogAccA.set(0)"); lo = ev("[A.jogSens, A.jogAcc]"); ev("ctl.jogAdjA.set(1); ctl.jogAccA.set(1)"); hi = ev("[A.jogSens, A.jogAcc, B.jogSens, B.jogAcc]")
check("range of the knobs: SENS 1 % ... 40 %, ACCEL 0 ... 3; deck B is not moved by the knobs of deck A", abs(lo[0] - 0.01) < 1e-9 and lo[1] == 0 and abs(hi[0] - 0.4) < 1e-9 and abs(hi[1] - 3) < 1e-9 and abs(hi[2] - 0.0632) < 0.0005 and abs(hi[3] - 1) < 1e-9, str(lo + hi))
bb = lambda sel: pg.locator(sel).bounding_box()
jb = bb("#cdjA .jog"); cx = jb['x'] + jb['width'] / 2; cy = jb['y'] + jb['height'] / 2; R = jb['width'] / 2
kn = ev("['jogAdjA','jogAccA'].map(k=>{ const r=ctl[k].el.getBoundingClientRect(); return [r.left+r.width/2, r.top+r.height/2, r.width, getComputedStyle(ctl[k].el).display!=='none' && document.elementFromPoint(r.left+r.width/2, r.top+r.height/2)!==null && ctl[k].el.contains(document.elementFromPoint(r.left+r.width/2, r.top+r.height/2))]; })")
lab = ev("[...document.querySelectorAll('#cdjA .lb')].map(e=>e.textContent)")
check("both knobs are on the deck, labelled, outside the jog wheel and not covered by anything", "JOG SENS" in lab and "JOG ACCEL" in lab and all(k[3] and math.hypot(k[0] - cx, k[1] - cy) > R + k[2] / 2 for k in kn) and math.hypot(kn[0][0] - kn[1][0], kn[0][1] - kn[1][1]) > kn[0][2],
      str(kn))

# ---------- the wheel turned by the mouse on its rim while the deck plays
t.start(); pg.click(".tab[data-tab=lib]"); w(200); ev("play(A)"); w(700)
Rr = R * 0.9
def turn(step, n, pause, direction=1):
    pg.mouse.move(cx + Rr, cy); pg.mouse.down(); t0 = time.time(); bends = []
    for i in range(1, n + 1):
        w(pause); an = direction * i * step; pg.mouse.move(cx + Rr * math.cos(an), cy + Rr * math.sin(an))
        if i > n // 3: bends.append(ev("A.bend"))
    el = time.time() - t0; pg.mouse.up()
    return n * step / el / 3.49, sum(bends) / len(bends), bends
ev("ctl.jogAdjA.set(0.5); ctl.jogAccA.set(0)")
v1, b1, _ = turn(0.05, 40, 20); w(700); v2, b2, _ = turn(0.05, 40, 20, -1); w(700); a = ev("[A.bend, A.playing, A.scratch.on]")
check("ACCEL 0: the bend is the wheel speed times the sensitivity, in both directions; it ends when the wheel stops",
      abs(b1 / (sens(0.5) * v1) - 1) < 0.35 and abs(-b2 / (sens(0.5) * v2) - 1) < 0.35 and a == [0, True, False], "wheel %.2f -> %.4f (%.4f expected), back %.4f, then %s" % (v1, b1, sens(0.5) * v1, b2, a))
ev("ctl.jogAdjA.set(0.25)"); v3, b3, _ = turn(0.05, 40, 20); w(700); ev("ctl.jogAdjA.set(0.9)"); v4, b4, _ = turn(0.05, 40, 20); w(700)
r = (b4 / v4) / (b3 / v3)
check("SENS: the same movement bends 11 times more at 0.9 than at 0.25", abs(r / (sens(0.9) / sens(0.25)) - 1) < 0.35, "ratio %.1f" % r)
ev("ctl.jogAdjA.set(0.5); ctl.jogAccA.set(0)"); vs0, bs0, _ = turn(0.02, 40, 20); w(700); vf0, bf0, _ = turn(0.10, 40, 20); w(700)
ev("ctl.jogAccA.set(2/3)"); vs2, bs2, _ = turn(0.02, 40, 20); w(700); vf2, bf2, _ = turn(0.10, 40, 20); w(700)
lin = (bf0 / vf0) / (bs0 / vs0); acc = (bf2 / vf2) / (bs2 / vs2); want = (1 + 2 * vf2) / (1 + 2 * vs2)
check("ACCEL 0: slow and fast movements get the same bend per unit of wheel speed", abs(lin - 1) < 0.3, "ratio %.2f (wheel %.2f and %.2f)" % (lin, vs0, vf0))
check("ACCEL 2: a fast movement gets more bend per unit of wheel speed than a slow one, by (1 + 2 v)", acc > 1.4 and abs(acc / want - 1) < 0.35, "ratio %.2f, %.2f expected (wheel %.2f and %.2f)" % (acc, want, vs2, vf2))
ev("ctl.jogAdjA.set(1); ctl.jogAccA.set(1)"); vm, bm, bl = turn(0.12, 40, 15); w(700)
check("the bend never passes 60 %", max(bl) <= 0.6 + 1e-9 and max(bl) > 0.55, "largest %.3f at wheel %.2f" % (max(bl), vm))
# the track really runs faster by the bend: position against the clock during a steady turn
dur = ev("A.buffer.duration"); ev("seek(A,2); if(!A.playing)play(A)"); w(400)        # the demo track is short: back to its start
ev("ctl.jogAdjA.set(0.5); ctl.jogAccA.set(1/3)"); pg.mouse.move(cx + Rr, cy); pg.mouse.down(); m = []
for i in range(1, 111):
    w(20); an = i * 0.05; pg.mouse.move(cx + Rr * math.cos(an), cy + Rr * math.sin(an))
    if i in (30, 110): m.append(ev("[A.pos, performance.now()/1000, A.bend]"))
    if 30 < i < 110 and i % 8 == 0: m.append(ev("[0, 0, A.bend]"))
pg.mouse.up(); w(700)
gain = (m[-1][0] - m[0][0]) / (m[-1][1] - m[0][1]) - 1; mean = sum(x[2] for x in m) / len(m)
check("defaults (SENS 0.5, ACCEL 1): the track really runs faster by the bend while the wheel turns", ev("A.playing") and m[-1][0] < dur - 1 and mean > 0.02 and abs(gain / mean - 1) < 0.3, "position ran %.1f %% faster, mean bend %.1f %% (track %.1f s, position %.1f s)" % (gain * 100, mean * 100, dur, m[-1][0]))
# the platter is not touched by the settings
ev("ctl.jogAdjA.set(0); ctl.jogAccA.set(1)"); pg.mouse.move(cx + R * 0.3, cy); pg.mouse.down(); w(300); h0 = ev("A.pos"); w(300); h1 = ev("[A.pos, A.scratch.on]"); pg.mouse.up(); w(500); h2 = ev("A.pos")
check("the platter still holds the record whatever the two knobs say (vinyl mode)", h1[1] and abs(h1[0] - h0) < 0.02 and h2 > h1[0] + 0.2, "%.3f -> %.3f -> %.3f" % (h0, h1[0], h2))
# kept over a reload of the page; the other knobs are not
ev("ctl.jogAdjA.set(0.25); ctl.jogAccA.set(0.8); ctl.jogAdjB.set(0.9); ctl.jogAccB.set(0); ctl.brakeA.set(0.7)")
pg.click(".tab[data-tab=devices]"); t.stop()
pg.reload(); pg.wait_for_function("typeof EN!=='undefined' && EN.open && typeof asio!=='undefined' && asio.got", timeout=15000); w(400)
k = ev("[ctl.jogAdjA.v, ctl.jogAccA.v, ctl.jogAdjB.v, ctl.jogAccB.v, A.jogSens, A.jogAcc, B.jogSens, B.jogAcc, ctl.brakeA.v]")
check("after a reload the jog settings are where they were left; the other knobs start at their defaults as before",
      k[:4] == [0.25, 0.8, 0.9, 0] and abs(k[4] - sens(0.25)) < 1e-9 and abs(k[5] - 2.4) < 1e-9 and abs(k[6] - sens(0.9)) < 1e-9 and k[7] == 0 and k[8] == 0, str(k))
ev("localStorage.removeItem('djm800-jog-v1')"); pg.click(".tab[data-tab=devices]")
t.done("PART 6")
