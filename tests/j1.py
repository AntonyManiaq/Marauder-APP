# Java window, part 1: files, decks (driven by mouse clicks on the painted rig), mixer chain, master limiter
import sys, os; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
if j.st()["running"]: j.stop()
A = lambda: j.st()["A"]; B = lambda: j.st()["B"]
click = lambda k, **kw: j("click", key=k, **kw)
ctl = lambda k, v: j("ctl", key=k, v=v)
onset = lambda y, sr: np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr

# ---------- files
j("add", files=[M + n for n in ["sine1k.mp3", "kick126.flac", "sweep.m4a", "sweep.ogg", "sine96.wav", "lohi.wav", "sweep.wav", "bad.mp3"]])
assert j.wait(lambda: j.st()["lib"] >= 7 and any("bad" in l for l in j.st(log=40)["log"]), 60), "files not decoded"
w(500); lib = j("lib")["lib"]; log = j.st(log=40)["log"]
check("7 of 8 files decoded (mp3, flac, m4a, ogg, wav 24/96, wav), the broken one refused with a message", len(lib) == 7 and any("bad.mp3" in l and "Не удалось" in l for l in log), str([l["name"] for l in lib]))
k = [l for l in lib if "kick" in l["name"]][0]; check("BPM of the 126 BPM file", abs(k["bpm"] - 126) < 0.6, str(k["bpm"]))
check("durations 40 s", all(abs(l["dur"] - 40) < 0.2 for l in lib), str([l["dur"] for l in lib]))
ix = lambda sub: [i for i, l in enumerate(lib) if l["name"] == sub or (sub in l["name"] and "." not in sub)][0]
names = [l["name"] for l in lib]
def ld(deck, i): j("load", deck=deck, i=i); w(250)

# ---------- 1: PLAY by mouse on the rig; master on OUT 1/2, CUE 1 -> OUT 3/4
ld("A", names.index("sine1k")); ld("B", names.index("sine96"))
ctl("hpMix", 0); ctl("xf", 0.5)
j.start(); click("playA"); w(1500); p1 = A()["pos"]; click("cue1"); w(1500); s = j.st(); p2 = s["A"]["pos"]; click("playA"); w(300)
sr, ch, y = j.stop(); on = onset(y, sr)
check("PLAY clicked on the rig: deck A -> MASTER on OUT 1/2 at 1000 Hz", abs(peakf(y, sr, 0, on + 0.2, on + 1.2) - 1000) < 2 and rms(y, sr, 0, on + 0.2, on + 1.2) > 0.05, "f=%.1f rms=%.3f" % (peakf(y, sr, 0, on + 0.2, on + 1.2), rms(y, sr, 0, on + 0.2, on + 1.2)))
check("CUE bus silent until CUE 1 is clicked, then deck A on OUT 3/4", rms(y, sr, 2, on + 0.2, on + 1.2) < 1e-4 and rms(y, sr, 2, on + 1.8, on + 2.8) > 0.05, "%.5f -> %.3f" % (rms(y, sr, 2, on + 0.2, on + 1.2), rms(y, sr, 2, on + 1.8, on + 2.8)))
check("deck position runs in real time", abs((p2 - p1) - 1.5) < 0.15, "%.3f s in 1.5 s" % (p2 - p1))
check("channel and master meters move, CUE 1 lit, PLAY clicked again pauses", s["meters"][0] > 0 and s["meters"][4] > 0 and s["mix"]["cue"][0] and not A()["playing"], str(s["meters"]))
click("cue1")

# ---------- 2: tempo slider dragged with the mouse, 96 kHz file, crossfader
j.start(); j("seek", deck="A", t=2); click("playA"); w(1200); j("drag", key="tempoA", dy=400); w(300); tv = j("get", key="tempoA")["v"]; w(1200)
click("playA"); ctl("tempoA", 0.5); click("playB"); w(1500); j("drag", key="xf", dx=-400); xf = j("get", key="xf")["v"]; w(1000); ctl("xf", 0.5); click("playB"); w(300)
sr, ch, y = j.stop(); on = onset(y, sr)
f1 = peakf(y, sr, 0, on + 0.2, on + 1.0); f2 = peakf(y, sr, 0, on + 1.8, on + 2.5); f3 = peakf(y, sr, 0, on + 3.2, on + 3.9)
check("tempo slider dragged to the end of the ±10 % range: 1000 Hz -> 1100 Hz", abs(f1 - 1000) < 2 and abs(f2 - 1100) < 3 and tv == 1, "%.1f -> %.1f Hz, slider %.3f" % (f1, f2, tv))
check("96 kHz 24-bit file plays at the right pitch on a 48 kHz device", abs(f3 - 1000) < 2, "%.1f Hz" % f3)
check("crossfader dragged fully to A mutes deck B", xf == 0 and rms(y, sr, 0, on + 4.5, on + 5.0) < 1e-3 and rms(y, sr, 0, on + 3.2, on + 3.9) > 0.05, "xf %.2f, %.5f" % (xf, rms(y, sr, 0, on + 4.5, on + 5.0)))

# ---------- 3: position accuracy with the sweep (f = 200 + 50 t): seek, loop, reverse, hot cue, brake
ld("A", names.index("sweep")); fpos = lambda f: (f - 200) / 50
j.start(); j("seek", deck="A", t=10); click("playA"); w(1600)
j("seek", deck="A", t=20); w(1000); click("loopInA"); w(500); click("loopOutA"); a = A(); w(2300); lpos = A()["pos"]; lon = A()["loopOn"]; click("reloopA"); w(400); loff = A()["loopOn"]
click("playA"); w(300)
sr, ch, y = j.stop(); on = onset(y, sr)
f = peakf(y, sr, 0, on + 0.5, on + 0.7); check("seek to 10 s: the audio is where the deck display says", abs(fpos(f) - 10.6) < 0.1, "tone says %.2f s" % fpos(f))
fr = [peakf(y, sr, 0, on + 3.3 + i * 0.1, on + 3.4 + i * 0.1) for i in range(18)]
check("LOOP IN / OUT clicked: playback stays inside the loop, RELOOP/EXIT leaves it", lon and not loff and all(1190 < x < 1290 for x in fr) and 20.5 < lpos < 21.8, "tones %.0f..%.0f Hz, pos %.2f" % (min(fr), max(fr), lpos))

j.start(); j("seek", deck="A", t=20); click("playA"); w(800); click("reverseA"); w(1500); r = A(); click("reverseA"); w(600)
click("recModeA"); j("seek", deck="A", t=30); click("hotAA"); click("recModeA"); j("seek", deck="A", t=5); w(300); click("hotAA"); w(800); h = A(); click("playA"); w(300)
sr, ch, y = j.stop(); on = onset(y, sr)
fa = peakf(y, sr, 0, on + 1.2, on + 1.4); fb = peakf(y, sr, 0, on + 1.9, on + 2.1)
check("DIRECTION REV: the tone falls (playing backwards)", r["reverse"] and fb < fa - 20 and r["pos"] < 20.9, "%.0f -> %.0f Hz, pos %.2f" % (fa, fb, r["pos"]))
fh = peakf(y, sr, 0, len(y) / sr - 0.75, len(y) / sr - 0.55)
check("REC MODE + HOT CUE A stores 30 s, HOT CUE A jumps there", abs(h["hot"][0] - 30) < 0.05 and abs(h["pos"] - 30.8) < 0.2 and abs(fpos(fh) - (h["pos"] - 0.35)) < 0.25, "hot %.2f, pos %.2f, tone says %.2f" % (h["hot"][0], h["pos"], fpos(fh)))

j.start(); j("seek", deck="A", t=10); ctl("brakeA", 0.6); click("playA"); w(1000); click("playA"); w(2700); ctl("brakeA", 0)
sr, ch, y = j.stop(); on = onset(y, sr); end = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[-1] / sr
check("vinyl brake: sound continues after PAUSE and slows down", end - on > 1.3 and peakf(y, sr, 0, end - 0.25, end - 0.05) < 500, "sound for %.2f s, last tone %.0f Hz" % (end - on, peakf(y, sr, 0, end - 0.25, end - 0.05)))

# CUE button held with the mouse: plays while held, returns to the cue point
j("seek", deck="A", t=12); w(200)
j.start(); j("press", key="cueA"); w(300); j("press", key="cueA"); w(900); pl = A(); j("release", key="cueA"); w(300); rl = A()
sr, ch, y = j.stop()
check("CUE: first press sets the cue point, held CUE plays, release returns to it", abs(pl["cue"] - 12) < 0.05 and pl["pos"] > 12.5 and abs(rl["pos"] - 12) < 0.05 and not rl["playing"] and rms(y, sr, 0) > 0.02, "cue %.2f, held pos %.2f, after %.2f" % (pl["cue"], pl["pos"], rl["pos"]))

# jog: turning the outer ring with the mouse while paused moves the position (vinyl search); TRACK SEARCH steps tracks
import math
p0 = A()["pos"]; n0 = A()["name"]; R = 60 * j.st()["mix"]["scale"]
j("press", key="jogA", dx=int(R), dy=0)
for i in range(1, 13): w(30); j("move", key="jogA", dx=int(R * math.cos(i * 0.13)), dy=int(R * math.sin(i * 0.13)))     # a quarter turn clockwise in 0.4 s
w(30); j("release", key="jogA", dx=int(R * math.cos(1.56)), dy=int(R * math.sin(1.56))); w(300); pj = A()["pos"]
n0 = B()["name"]; click("trackNextB"); w(400); n1 = B()["name"]; click("trackPrevB"); w(400); n2 = B()["name"]
check("jog platter turned a quarter turn clockwise with the mouse moves the paused deck forward (1.8 s per turn); TRACK SEARCH loads the next / previous track", 0.25 < pj - p0 < 0.65 and n1 != n0 and n2 == n0, "pos %.3f -> %.3f, %s -> %s -> %s" % (p0, pj, n0, n1, n2))

# ---------- 4: EQ kill, fader, balance (knobs set through their controls)
ld("A", names.index("lohi"))
j.start(); j("seek", deck="A", t=1); click("playA"); w(1200); ctl("low1", 0); w(1200); ctl("low1", 0.5); ctl("hi1", 0); w(1200); ctl("hi1", 0.5); ctl("fader1", 0.4); w(1000); ctl("fader1", 0.8); ctl("balance", 0); w(1000); ctl("balance", 0.5); click("playA"); w(300)
sr, ch, y = j.stop(); on = onset(y, sr)
A0 = [tone(y, sr, 0, f, on + 0.3, on + 1.0) for f in (100, 8000)]; A1 = [tone(y, sr, 0, f, on + 1.6, on + 2.2) for f in (100, 8000)]; A2 = [tone(y, sr, 0, f, on + 2.8, on + 3.4) for f in (100, 8000)]
check("EQ LOW fully left kills 100 Hz and keeps 8 kHz", db(A1[0] / A0[0]) < -20 and abs(db(A1[1] / A0[1])) < 1.5, "100 Hz %.1f dB, 8 kHz %.1f dB" % (db(A1[0] / A0[0]), db(A1[1] / A0[1])))
check("EQ HI fully left kills 8 kHz and keeps 100 Hz", db(A2[1] / A0[1]) < -20 and abs(db(A2[0] / A0[0])) < 1.5, "100 Hz %.1f dB, 8 kHz %.1f dB" % (db(A2[0] / A0[0]), db(A2[1] / A0[1])))
A3 = tone(y, sr, 0, 100, on + 4.0, on + 4.6); check("channel fader at 0.4 lowers the level by its curve ((0.4 / 0.8)^1.8 = −10.8 dB)", abs(db(A3 / A0[0]) + 10.84) < 0.5, "%.2f dB" % db(A3 / A0[0]))
L = tone(y, sr, 0, 100, on + 5.0, on + 5.6); R = tone(y, sr, 1, 100, on + 5.0, on + 5.6); check("BALANCE fully left mutes the right channel", L > 0.05 and R < L * 0.02, "L %.3f R %.4f" % (L, R))

# ---------- 5: master limiter
ld("A", names.index("sine1k")); ceil = 10 ** (-0.3 / 20)
j("dev", set={"lim": True, "limDb": -0.3})
d_trim = j("get", key="trim1")["v"]; d_master = j("get", key="master")["v"]
j.start(); j("seek", deck="A", t=1); click("playA"); w(1000); ctl("trim1", 1); ctl("master", 1); w(1300); s1 = j.st()
click("limiter"); w(1300); s2 = j.st(); click("limiter"); w(300); j("dev", set={"limDb": -6}); w(1300); s3 = j.st()
ctl("trim1", d_trim); ctl("master", d_master); j("dev", set={"limDb": -0.3}); w(1500); s4 = j.st(); click("playA"); w(300)
sr, ch, y = j.stop(); on = onset(y, sr)
pk = lambda a, b: float(np.abs(y[int((on + a) * sr):int((on + b) * sr), :2]).max())
q, hot, off, six, back = pk(0.2, 0.8), pk(1.5, 2.2), pk(2.8, 3.4), pk(4.3, 4.9), pk(5.8, 6.6)
print("   peaks: normal %.3f | hot with limiter %.4f | limiter off %.3f | ceiling −6 dB %.4f | back %.3f | GR %.1f / %.1f / %.1f dB" % (q, hot, off, six, back, s1["limGr"], s2["limGr"], s3["limGr"]))
check("limiter ON: a hot master never passes the ceiling −0.3 dBFS, the tone stays clean (1 kHz)", hot <= ceil + 1e-4 and hot > ceil - 0.02 and abs(peakf(y, sr, 0, on + 1.5, on + 2.2) - 1000) < 2, "peak %.4f, ceiling %.4f" % (hot, ceil))
thd = tone(y, sr, 0, 3000, on + 1.5, on + 2.2) / tone(y, sr, 0, 1000, on + 1.5, on + 2.2)
check("limiter lowers the gain instead of clipping (3rd harmonic below 1 %)", thd < 0.01, "%.3f %%" % (thd * 100))
check("LIMITER button clicked on the mixer switches it off: the same signal clips at 1.0", (not s2["limOn"]) and off >= 0.999 and s2["limGr"] < 0.1 and s3["limOn"], "peak %.3f" % off)
check("ceiling −6 dBFS from the Devices settings is held", abs(six - 10 ** (-6 / 20)) < 0.01, "peak %.4f (%.2f dBFS)" % (six, db(six)))
check("gain-reduction read-out shows the work of the limiter and rests at 0 on a quiet signal", s1["limGr"] > 3 and s3["limGr"] > s1["limGr"] and s4["limGr"] < 0.05 and abs(back - q) < 0.01, "GR %.1f dB, %.1f dB, quiet %.2f dB" % (s1["limGr"], s3["limGr"], s4["limGr"]))
check("quiet signal is untouched by the limiter (same level with the limiter on and after)", abs(back / q - 1) < 0.01 and q < 0.6, "peak %.4f / %.4f" % (q, back))
errs = [l for l in j.st(log=200)["log"] if "(!)" in l or "Exception" in l]
check("no errors in the log", not errs, str(errs[:3]))
sys.exit(0 if j.done() else 1)
