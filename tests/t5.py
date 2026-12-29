# part 5: the rest of the version-10 behaviour on the new engine: real mouse / keyboard / MIDI input, jog, fader start, cue, track end
from lib import *
import math
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
if ev("asio.state.running"): t.stop()
pg.click("#asioReset"); w(300); pg.click("#demoTop"); pg.wait_for_function("A.buffer&&B.buffer", timeout=20000); w(300)
t.start(); pg.click(".tab[data-tab=lib]"); w(200)
pg.locator("#cdjA .bt.big.p").click(); w(1000); a = ev("[A.playing, A.pos]"); check("PLAY button of CDJ A (real click)", a[0] and 0.7 < a[1] < 1.4, str(a))
# scratch on jog B with the mouse: playing deck goes backwards while the platter is dragged back
ev("play(B)"); w(600); jb = pg.locator("#cdjB .jog").bounding_box(); cx = jb['x'] + jb['width'] / 2; cy = jb['y'] + jb['height'] / 2
pb = ev("B.pos"); pg.mouse.move(cx + 60, cy - 60); pg.mouse.down()
for i in range(30):
    an = -math.pi / 4 - i * 0.08; pg.mouse.move(cx + 85 * math.cos(an), cy + 85 * math.sin(an)); w(16)
s1 = ev("[B.pos, B.scratch.on]"); pg.mouse.up(); w(400); s2 = ev("[B.playing, B.scratch.on, B.pos]")
check("scratch: dragging the platter back moves the track back, release resumes play", s1[1] and s1[0] < pb and s2[0] and not s2[1] and s2[2] > s1[0], "%.2f -> %.2f -> %.2f" % (pb, s1[0], s2[2]))
# knob drag + fader click with the mouse
box = ev("(()=>{const r=ctl.hi1.el.getBoundingClientRect();return [r.left+r.width/2,r.top+r.height/2]})()")
pg.mouse.move(box[0], box[1]); pg.mouse.down(); pg.mouse.move(box[0], box[1] - 40, steps=5); pg.mouse.up(); k = ev("[ctl.hi1.v, A.eqHigh.gain.value]")
check("EQ knob dragged with the mouse changes the filter in the engine", k[0] > 0.55 and k[1] > 0.5, str(k)); ev("ctl.hi1.set(0.5)")
# keyboard: Space = play/pause A, arrows = crossfader, default map
p0 = ev("A.playing"); pg.keyboard.press("Space"); w(200); p1 = ev("A.playing"); pg.keyboard.press("Space"); w(200); x0 = ev("ctl.xf.v"); pg.keyboard.press("ArrowRight"); w(100); x1 = ev("ctl.xf.v"); pg.keyboard.press("ArrowLeft"); w(100)
check("keyboard: Space toggles deck A, arrows move the crossfader", p0 != p1 and ev("A.playing") == p0 and x1 > x0, "%s->%s, xf %.2f->%.2f" % (p0, p1, x0, x1)); ev("ctl.xf.set(0.5)")
# MIDI (simulated messages into the handler)
ev("handleMidi({target:{id:'x',name:'sim'},data:[0xB0,31,127]})"); m1 = ev("ctl.xf.v"); ev("handleMidi({target:{id:'x',name:'sim'},data:[0xB0,20,0]})"); m2 = ev("ctl.fader1.v")
check("MIDI: CC31 -> crossfader, CC20 -> channel fader 1", m1 > 0.98 and m2 < 0.02, "%.2f / %.2f" % (m1, m2)); ev("ctl.xf.set(0.5); ctl.fader1.set(0.8)")
# fader start, cue hold, track end, eject
ev("acts.fs1(); pause(A); ctl.fader1.set(0); ctl.fader1.set(.8)"); w(300); f = ev("A.playing"); ev("acts.fs1()")
check("FADER START: opening the fader starts the deck", f)
ev("pause(A); seek(A,3); cueDown(A); cueUp(A)"); c0 = ev("A.cue"); ev("cueDown(A)"); w(500); c1 = ev("[A.playing, A.pos]"); ev("cueUp(A)"); w(100); c2 = ev("[A.playing, A.pos]")
check("CUE: set at 3 s, plays while held, returns on release", abs(c0 - 3) < 0.01 and c1[1] > 3.3 and not c2[0] and abs(c2[1] - 3) < 0.01, "%s %s %s" % (c0, c1, c2))
ev("seek(A,A.buffer.duration-0.4); play(A)"); w(1000); e = ev("[A.playing, A.pos, A.buffer.duration]"); check("end of track stops the deck", not e[0], str(e))
for m in ['harmonic', 'sweep', 'crush', 'filter']: ev("acts.color_%s(); ctl.color1.set(0.1); ctl.color1.set(0.9); ctl.color1.set(0.5)" % m)
ev("sws.xfCurve.set(0); sws.xfCurve.set(2); sws.chCurve.set(0); sws.chCurve.set(2); sws.assign1.set(0); sws.assign1.set(2); sws.assign1.set(1); sws.mono.set(1); sws.mono.set(0); sws.hpMode.set(1); sws.hpMode.set(0); acts.cueMaster(); acts.cueMaster()")
ev("autoLoop(B,4)"); w(300); lp = ev("[B.loopOn, B.loopOut-B.loopIn, 4*60/B.bpm]"); ev("autoLoop(B,4)"); check("LOOP 4 = four beats of the track", lp[0] and abs(lp[1] - lp[2]) < 0.01, str(lp))
ev("acts.ejectA()"); w(300); check("EJECT unloads deck A and frees its track in the engine", ev("!A.buffer") and not t.errs, ev("A.ui && $('lcdA').textContent"))
st = ev("JSON.stringify([EN.stats.load, EN.stats.xr, EN.stats.lost, EN.stats.nodes])"); check("engine statistics: no buffer underruns, no lost control messages", json.loads(st)[1] == 0 and json.loads(st)[2] == 0, st)
pg.click(".tab[data-tab=devices]"); t.stop(); t.done("PART 5")
