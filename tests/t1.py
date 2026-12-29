# part 1: files, decks, mixer chain, outputs
from lib import *
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
t.stop() if ev("asio.state.running") else None
ev("$('asioAuto').checked||$('asioAuto').click()")
# ---------- files
pg.set_input_files("#fileInput", [M + n for n in ["sine1k.mp3", "kick126.flac", "sweep.m4a", "sweep.ogg", "sine96.wav", "lohi.wav", "sweep.wav", "bad.mp3"]])
pg.wait_for_function("library.length>=7", timeout=60000); w(600)
lib = ev("library.map(t=>[t.name, +t.buffer.duration.toFixed(2), Math.round(t.bpm*10)/10, t.buffer.sampleRate, +(t.buffer.cue||0).toFixed(3), (t.buffer.peaks||[]).length])")
for l in lib: print("  ", l)
names = [l[0] for l in lib]
check("7 of 8 files decoded (mp3, flac, m4a/aac, ogg/vorbis, wav 24-bit 96k, wav), the broken one refused with a message", len(lib) == 7 and "bad" in ev("$('logBox').innerText"), ev("$('logBox').innerText.split('\\n').filter(l=>l.includes('bad')).join(' / ')")[:160])
d = {l[0].split('.')[0] + '.' + l[0].split('.')[-1] if '.' in l[0] else l[0]: l for l in lib}
k = [l for l in lib if 'kick' in l[0]][0]; check("BPM of the 126 BPM file", abs(k[2] - 126) < 0.6, str(k[2]))
s = [l for l in lib if 'sweep' in l[0]]; check("auto cue at the first sound (0.5 s) in wav / m4a / ogg", all(abs(x[4] - 0.5) < 0.06 for x in s), str([x[4] for x in s]))
check("durations 40 s, 560 waveform peaks", all(abs(l[1] - 40) < 0.2 and l[5] == 560 for l in lib), str([l[1] for l in lib]))
ix = lambda sub: ev("library.findIndex(t=>t.name.includes('%s'))" % sub)
ld = lambda deck, sub: ev("loadTrack(%s, library[%d])" % (deck, ix(sub)))

# ---------- 1: deck A plays a 1 kHz sine (mp3): MASTER on out 1/2, CUE silent, then CUE 1 -> out 3/4
ld("A", "sine1k"); ld("B", "sine96"); w(200)
ev("ctl.hpMix.set(0); ctl.xf.set(0.5)")
t.start(); st = pg.inner_text("#asioStatus"); print("status:", st)
ev("play(A)"); w(1500); pos1 = ev("A.pos"); ev("acts.cue1()"); w(1500); pos2 = ev("A.pos"); mt = ev("[mix.meters[0].k, mix.mL.k]"); stats = pg.inner_text("#asioStats"); ev("pause(A)"); w(300)
sr, ch, y = t.stop(); T_ = len(y) / sr; print("dump: %d Hz, %d ch, %.2f s | stats: %s" % (sr, ch, T_, stats.replace("\n", " / ")))
on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
check("deck A -> MASTER on OUT 1/2 at 1000 Hz", abs(peakf(y, sr, 0, on + 0.2, on + 1.2) - 1000) < 2 and rms(y, sr, 0, on + 0.2, on + 1.2) > 0.05, "f=%.1f rms=%.3f" % (peakf(y, sr, 0, on + 0.2, on + 1.2), rms(y, sr, 0, on + 0.2, on + 1.2)))
check("CUE bus silent until CUE 1 is pressed, then deck A on OUT 3/4", rms(y, sr, 2, on + 0.2, on + 1.2) < 1e-4 and rms(y, sr, 2, on + 1.8, on + 2.8) > 0.05, "%.5f -> %.3f" % (rms(y, sr, 2, on + 0.2, on + 1.2), rms(y, sr, 2, on + 1.8, on + 2.8)))
check("deck position runs in real time", abs((pos2 - pos1) - 1.5) < 0.12, "%.3f s in 1.5 s" % (pos2 - pos1))
check("channel and master meters move", mt[0] > 0 and mt[1] > 0, str(mt))
ev("acts.cue1()")

# ---------- 2: tempo +8 % -> 1080 Hz; 96 kHz file plays at the right pitch; crossfader
t.start(); ev("seek(A,2); play(A)"); w(1200); ev("ctl.tempoA.set(1)"); w(300); tp = ev("[effPitch(A), A.ui.tempo.textContent]"); w(1200)
ev("pause(A); ctl.tempoA.set(0.5); play(B)"); w(1500); ev("ctl.xf.set(0)"); w(1000); ev("ctl.xf.set(0.5); pause(B)"); w(300)
sr, ch, y = t.stop(); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
f1 = peakf(y, sr, 0, on + 0.2, on + 1.0); f2 = peakf(y, sr, 0, on + 1.8, on + 2.5); f3 = peakf(y, sr, 0, on + 3.2, on + 3.9)
check("tempo slider at the end of the ±10 % range: 1000 Hz -> 1100 Hz", abs(f1 - 1000) < 2 and abs(f2 - 1100) < 3 and tp[1] == "+10.00%", "%.1f -> %.1f Hz, pitch %s" % (f1, f2, tp))
check("96 kHz 24-bit file plays at the right pitch on a 48 kHz device", abs(f3 - 1000) < 2, "%.1f Hz" % f3)
check("crossfader fully to A mutes deck B", rms(y, sr, 0, on + 4.4, on + 4.9) < 1e-3 and rms(y, sr, 0, on + 3.2, on + 3.9) > 0.05, "%.5f" % rms(y, sr, 0, on + 4.4, on + 4.9))

# ---------- 3: position accuracy with the sweep (f = 200 + 50·t): seek, loop, reverse, hot cue, brake
ld("A", "sweep.wav" if any("sweep.wav" in n for n in names) else "sweep"); w(200); fpos = lambda f: (f - 200) / 50
t.start(); ev("seek(A,10); play(A)"); w(1000); a = ev("A.pos"); w(600)
ev("seek(A,20)"); w(1000); ev("loopInSet(A)"); w(500); ev("loopOutSet(A)"); lp = ev("[A.loopIn, A.loopOut]"); w(2300); lpos = ev("A.pos"); ev("reloop(A)"); w(400)
ev("pause(A)"); w(300)
sr, ch, y = t.stop(); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
f = peakf(y, sr, 0, on + 0.5, on + 0.7); check("seek to 10 s: the audio is where the deck display says", abs(fpos(f) - 10.6) < 0.08, "tone says %.2f s" % fpos(f))
seg = y[int((on + 3.2) * sr):int((on + 5.3) * sr), 0]
# inside the loop the tone must stay between loopIn and loopOut
fr = [peakf(y, sr, 0, on + 3.3 + i * 0.1, on + 3.4 + i * 0.1) for i in range(18)]; lo, hi = 200 + 50 * lp[0], 200 + 50 * lp[1]
check("loop: playback stays inside IN..OUT", all(lo - 12 < x < hi + 12 for x in fr) and lp[0] <= lpos <= lp[1] + 0.05 and 0.4 < lp[1] - lp[0] < 0.7, "loop %.2f..%.2f s, tones %.0f..%.0f Hz (allowed %.0f..%.0f)" % (lp[0], lp[1], min(fr), max(fr), lo, hi))

t.start(); ev("seek(A,20); play(A)"); w(800); ev("acts.reverseA()"); w(1500); r = ev("[A.reverse, A.pos]"); ev("acts.reverseA()"); w(600); ev("A.hot[0]=30; acts.hotAA()"); w(800); h = ev("A.pos"); ev("pause(A)"); w(300)
sr, ch, y = t.stop(); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
fa = peakf(y, sr, 0, on + 1.2, on + 1.4); fb = peakf(y, sr, 0, on + 1.9, on + 2.1)
check("reverse: the tone falls (playing backwards)", r[0] and fb < fa - 20 and r[1] < 20.9, "%.0f -> %.0f Hz, pos %.2f" % (fa, fb, r[1]))
fh = peakf(y, sr, 0, len(y) / sr - 0.75, len(y) / sr - 0.55); check("hot cue A jumps to 30 s", abs(h - 30.8) < 0.15 and abs(fpos(fh) - (h - 0.35)) < 0.2, "pos %.2f, tone says %.2f" % (h, fpos(fh)))

# brake: release time long -> pitch glides down after PAUSE
t.start(); ev("seek(A,10); ctl.brakeA.set(0.6); play(A)"); w(1000); ev("pause(A)"); w(200); env = ev("A.env"); w(2500); ev("ctl.brakeA.set(0)")
sr, ch, y = t.stop(); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr; end = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[-1] / sr
check("vinyl brake: sound continues after PAUSE and slows down", end - on > 1.3 and peakf(y, sr, 0, end - 0.25, end - 0.05) < 500, "sound for %.2f s, last tone %.0f Hz" % (end - on, peakf(y, sr, 0, end - 0.25, end - 0.05)))

# ---------- 4: EQ kill, trim, channel fader, master level, balance
ld("A", "lohi"); w(200)
t.start(); ev("seek(A,1); play(A)"); w(1200); ev("ctl.low1.set(0)"); w(1200); ev("ctl.low1.set(0.5); ctl.hi1.set(0)"); w(1200); ev("ctl.hi1.set(0.5); ctl.fader1.set(0.4)"); w(1000); fv = ev("A.fader.gain.value"); ev("ctl.fader1.set(0.8); ctl.balance.set(0)"); w(1000); ev("ctl.balance.set(0.5); pause(A)"); w(300)
sr, ch, y = t.stop(); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
A0 = [tone(y, sr, 0, f, on + 0.3, on + 1.0) for f in (100, 8000)]; A1 = [tone(y, sr, 0, f, on + 1.6, on + 2.2) for f in (100, 8000)]; A2 = [tone(y, sr, 0, f, on + 2.8, on + 3.4) for f in (100, 8000)]
check("EQ LOW fully left kills 100 Hz and keeps 8 kHz", db(A1[0] / A0[0]) < -20 and abs(db(A1[1] / A0[1])) < 1.5, "100 Hz %.1f dB, 8 kHz %.1f dB" % (db(A1[0] / A0[0]), db(A1[1] / A0[1])))
check("EQ HI fully left kills 8 kHz and keeps 100 Hz", db(A2[1] / A0[1]) < -20 and abs(db(A2[0] / A0[0])) < 1.5, "100 Hz %.1f dB, 8 kHz %.1f dB" % (db(A2[0] / A0[0]), db(A2[1] / A0[1])))
A3 = tone(y, sr, 0, 100, on + 4.0, on + 4.6); check("channel fader lowers the level as its gain says", abs(A3 / A0[0] - fv / ev("A.fader.gain.value")) < 0.03, "ratio %.3f, gains %.3f / %.3f" % (A3 / A0[0], fv, ev("A.fader.gain.value")))
L = tone(y, sr, 0, 100, on + 5.0, on + 5.6); R = tone(y, sr, 1, 100, on + 5.0, on + 5.6); check("BALANCE fully left mutes the right channel", L > 0.05 and R < L * 0.02, "L %.3f R %.4f" % (L, R))
t.done("PART 1")
