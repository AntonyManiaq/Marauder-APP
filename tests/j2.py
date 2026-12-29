# Java window, part 2: outputs, inputs, mic, recording, Beat FX, SYNC, settings
import sys, os, glob, urllib.request; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
if j.st()["running"]: j.stop()
ctl = lambda k, v: j("ctl", key=k, v=v); sw = lambda k, v: j("sw", key=k, v=v); act = lambda k: j("act", key=k); click = lambda k, **kw: j("click", key=k, **kw)
dset = lambda **kw: j("dev", set=kw)
def lag_ms(y, sr, ca, cb, t0, t1, maxlag=1.1):
    a = y[int(t0 * sr):int(t1 * sr), ca]; b = y[int(t0 * sr):int(t1 * sr), cb]; n = len(a); F = np.fft.rfft(a, 2 * n); Gf = np.fft.rfft(b, 2 * n)
    cc = np.fft.irfft(np.conj(F) * Gf); m = int(maxlag * sr); k = int(np.argmax(cc[:m])); return 1000.0 * k / sr

j("demo"); assert j.wait(lambda: j.st()["A"]["has"] and j.st()["B"]["has"], 25), "demo tracks"
s = j.st(); check("DEMO: tracks made by the engine, 124 and 128 BPM on decks A / B", [s["A"]["bpm"], s["B"]["bpm"]] == [124, 128], str([s["A"]["name"], s["B"]["name"]]))

# ---- 1: booth: MASTER on both outputs, output 2 delayed 250 ms, live change to 600 ms
dset(mode="booth", dly2=250)
j.start(); click("playA"); w(3200); dset(dly2=600); w(3500); st = j.st()["status"]; click("playA"); w(200)
sr, ch, y = j.stop(); T_ = len(y) / sr
l1 = lag_ms(y, sr, 0, 2, 0.8, 3.0); l2 = lag_ms(y, sr, 0, 2, T_ - 3.0, T_ - 0.5)
check("delay 250 ms on output 2", abs(l1 - 250) < 1.5, "measured %.2f ms | %s" % (l1, st[-70:]))
check("delay changed live to 600 ms", abs(l2 - 600) < 1.5, "measured %.2f ms" % l2)
check("delay is limited to 0..1000 ms", dset(dly1=5000)["settings"]["o1"]["dly"] == 1000)
dset(dly1=0, dly2=0)

# ---- 2: external mixer, faders closed: DECK A -> out 1, DECK B -> out 2
dset(mode="ext"); ctl("fader1", 0); ctl("fader2", 0); j("seek", deck="A", t=0)
j.start(); click("playA"); w(2000); click("playA"); w(200); sr, ch, y = j.stop()
check("ext: DECK A on OUT 1/2 with the faders closed, OUT 3/4 (deck B, stopped) silent", rms(y, sr, 0, 0.5, 1.8) > 0.02 and rms(y, sr, 2) < 1e-5, "rms %.4f / %.6f" % (rms(y, sr, 0, 0.5, 1.8), rms(y, sr, 2)))
ctl("fader1", 0.8); ctl("fader2", 0.8)

# ---- 3: test tones, level, swapped channel pairs, same-pair refusal
dset(o1={"ch": "2,3"}, o2={"ch": "0,1"}, lvl2=50)
j.start(); j("dev", do="test", k=1); w(1000); j("dev", do="test", k=2); w(1200); pk = j.st()["pk"]; sr, ch, y = j.stop()
p1 = np.abs(y[:, 2]).max(); p2 = np.abs(y[:, 0]).max()
check("test tones: output 1 = 880 Hz on OUT 3/4, output 2 = 660 Hz on OUT 1/2", abs(peakf(y, sr, 2) - 880) < 5 and abs(peakf(y, sr, 0) - 660) < 5, "f=%.0f / %.0f" % (peakf(y, sr, 2), peakf(y, sr, 0)))
check("level slider: output 2 at −20 dB", p1 > 0 and p2 > 0 and abs(db(p2 / p1) + 20) < 0.5, "peaks %.3f / %.3f = %.2f dB" % (p1, p2, db(p2 / p1)))
dset(o2={"ch": "2,3"}); j.start(); j("dev", do="test", k=2); w(900); stx = j.st()["status"]; sr, ch, y = j.stop()
check("same channel pair for both outputs: output 2 is switched off with a warning", "выход 2 выключен" in stx and "те же каналы" in stx and np.abs(y).max() < 1e-4, stx[-90:])
dset(defaults=1)

# ---- 4: inputs -> CH3 / CH4 (NULL device: IN 1/2 = 440 Hz, IN 3/4 = 660 Hz, amplitude 0.25)
dset(in3="@|0,1", in4="@|2,3"); ctl("fader3", 0); ctl("fader4", 0)
j.start(); w(1000); ctl("fader3", 0.8); w(1200); m3 = j.st(); ctl("fader3", 0); ctl("fader4", 0.8); w(1200); ctl("low4", 0); ctl("mid4", 0); ctl("hi4", 0); w(1000)
ctl("low4", .5); ctl("mid4", .5); ctl("hi4", .5); ctl("fader4", 0); click("cue3"); w(1000); click("cue3"); sr, ch, y = j.stop()
a = [tone(y, sr, 0, 440, 0.2, 0.9), tone(y, sr, 0, 440, 1.3, 2.0), tone(y, sr, 0, 660, 1.3, 2.0), tone(y, sr, 0, 660, 2.6, 3.2), tone(y, sr, 0, 440, 2.6, 3.2), tone(y, sr, 0, 660, 3.7, 4.2), tone(y, sr, 2, 440, 4.7, 5.2), tone(y, sr, 0, 440, 4.7, 5.2)]
check("CH3 fader closed: silence; open: IN 1/2 (440 Hz) on MASTER, CH4 not heard", a[0] < 1e-4 and a[1] > 0.05 and a[2] < 1e-4, "%.5f / %.3f / %.5f" % (a[0], a[1], a[2]))
check("CH4: IN 3/4 (660 Hz) on MASTER, CH3 closed", a[3] > 0.05 and a[4] < 1e-4, "%.3f / %.5f" % (a[3], a[4]))
check("EQ of channel 4 acts on the live input (all three bands killed)", db(a[5] / a[3]) < -12, "%.1f dB" % db(a[5] / a[3]))
check("CUE 3 sends the live input to the headphones with the fader closed", a[6] > 0.05 and a[7] < 1e-4, "cue %.3f, master %.5f" % (a[6], a[7]))
check("channel 3 meter and input level bars move", m3["meters"][2] > 0 and m3["pk"][2] > 0 and m3["pk"][3] > 0, "%s %s" % (m3["meters"], m3["pk"]))
dset(in3="", in4="")

# ---- 5: microphone input + TALK OVER + recording (master and mic only)
dset(mic="@|2,2"); ctl("fader1", 0.8); ctl("xf", 0.5); j("seek", deck="A", t=0)
j.start(); click("playA"); w(1200); sw("micSw", 1); w(1200); sw("micSw", 2); w(1500); g2 = j.st()["duck"]; sw("micSw", 0); w(600); g0 = j.st()["duck"]; click("playA"); sr, ch, y = j.stop()
m = [tone(y, sr, 0, 660, 0.3, 1.0), tone(y, sr, 0, 660, 1.6, 2.2)]
check("MIC switch OFF: no mic; ON: mic input (660 Hz) in the master", m[0] < 2e-3 and m[1] > 0.03, "%.5f -> %.3f" % (m[0], m[1]))
check("TALK OVER ducks the music while the mic is loud", g2 < 0.5 and g0 > 0.7, "deck bus gain %.2f, after OFF %.2f" % (g2, g0))

R = "/tmp/jt/rec/"
for f in glob.glob(R + "*.wav"): os.remove(f)
d_trim = j("get", key="trim1")["v"]; d_master = j("get", key="master")["v"]
dset(bits=24); ctl("trim1", 1); ctl("master", 1)       # a hot master: the recording must hold what the limiter lets through
j.start(); j("seek", deck="A", t=0); click("playA"); w(500); j("rec"); w(2500); btn = j.st(); j("rec"); w(700); click("playA"); j.stop()
ctl("trim1", d_trim); ctl("master", d_master)
fs = sorted(glob.glob(R + "*.wav")); print("   rec files:", [(os.path.basename(f), os.path.getsize(f)) for f in fs])
if len(fs) == 1:
    w_ = wave.open(fs[0]); bits = w_.getsampwidth() * 8; w_.close(); sr, ch, y = load(fs[0])
    check("● REC writes a 24-bit stereo WAV of the master at the device rate", btn["recOn"] and bits == 24 and ch == 2 and sr == 48000 and abs(len(y) / sr - 2.5) < 0.4 and rms(y, sr, 0) > 0.02, "%d bit, %d ch, %d Hz, %.2f s, rms %.3f" % (bits, ch, sr, len(y) / sr, rms(y, sr, 0)))
    pkr = float(np.abs(y).max()); check("the recording is taken after the limiter: a hot master peaks at the ceiling (−0.3 dBFS), not above", pkr <= 10 ** (-0.3 / 20) + 1e-4 and pkr > 0.5, "peak %.4f" % pkr)
    j("tab", i=3); w(500); rows = j.st()["recFiles"]
    body = urllib.request.urlopen("http://127.0.0.1:8811/rec/" + os.path.basename(fs[0])).read()
    check("Recordings tab lists the file; the file is served by the engine", len(rows) == 1 and os.path.basename(fs[0]) in str(rows) and len(body) == os.path.getsize(fs[0]), str(rows)[:120])
    j("recdel", name=os.path.basename(fs[0])); w(600); check("deleting the recording removes the file and the row", not glob.glob(R + "*.wav") and len(j.st()["recFiles"]) == 0)
else:
    check("● REC writes a WAV file", False, str(fs))
dset(bits=16)
j.start(); j("seek", deck="A", t=0); click("playA"); w(300); j("rec", src="mic"); w(1500); j("rec", src="mic"); w(600); click("playA"); j.stop(); fs = sorted(glob.glob(R + "*.wav"))
if fs:
    sr, ch, y = load(fs[0]); check("record source «только Mic»: 16-bit file holds the mic (660 Hz) and no music", abs(peakf(y, sr, 0) - 660) < 3 and tone(y, sr, 0, 660) > 0.03 and abs(rms(y, sr, 0) - tone(y, sr, 0, 660) / np.sqrt(2)) < 0.01, "f=%.0f, tone %.3f, rms %.3f" % (peakf(y, sr, 0), tone(y, sr, 0, 660), rms(y, sr, 0)))
else: check("record source mic", False)
dset(mic="")

# ---- 6: all 14 Beat FX on all 8 targets; then each effect on channel 1 must change the sound
j.start(); j("seek", deck="A", t=0); j("seek", deck="B", t=0); click("playA"); click("playB")
for c in range(8):
    for k in range(14):
        sw("fxSel", k); sw("fxChSel", c)
        if not j.st()["fx"]["on"]: click("fxOn")
        w(20)
w(400); st = j.st(); click("fxOn"); click("playB"); click("playA"); j.stop()
errs = [l for l in st["log"] if "(!)" in l]
check("14 effects × 8 targets switch without errors", st["fx"]["on"] and not errs and st["fx"]["type"] == 13 and st["fx"]["ch"] == 7, "%s engine %s %s" % (st["fx"], str(st["engine"])[:90], errs[:2]))
dset(o1={"src": "master"}, o2={"src": "deckA"}); sw("fxChSel", 0); ctl("fxDepth", 0.9)
while j.st()["fx"]["beat"] > 1: click("fxBeatDn")          # 1/4 beat: the roll effects then clearly differ from a 4-on-the-floor track
j.start(); j("seek", deck="A", t=0); click("playA"); w(1500)
for k in range(14):
    sw("fxSel", k)
    if not j.st()["fx"]["on"]: act("fxOn")
    w(1100)
    if j.st()["fx"]["on"]: act("fxOn")
    w(900)
click("playA"); sr, ch, y = j.stop(); on = np.flatnonzero(np.abs(y[:, 2]) > 0.003)[0]
wet = y[on:, 0]; dry = y[on:, 2]; n0 = int(0.3 * sr); n1 = int(1.3 * sr)
# the master passes the limiter (1.5 ms look-ahead): line up the dry signal with it before comparing
lagc = [float(np.dot(wet[n0 + k:n1 + k], dry[n0:n1])) for k in range(0, 200)]; lag = int(np.argmax(lagc)); wet = wet[lag:]; dry = dry[:len(wet)]
print("   master lined up with the deck line output: %d samples (limiter look-ahead 72 + phase shift of the channel filters)" % lag)
g = float(np.dot(wet[n0:n1], dry[n0:n1]) / np.dot(dry[n0:n1], dry[n0:n1])); d = wet - g * dry
def diff(s0, s1):          # largest relative difference between master and line output over quarter-second pieces
    q = int(0.25 * sr); r = [float(np.sqrt((d[a:a + q] ** 2).mean()) / max(1e-9, np.sqrt(((g * dry[a:a + q]) ** 2).mean()))) for a in range(s0, s1 - q + 1, q)]
    return max(r) if r else 0.0
base = diff(n0, n1); out = [diff(int((1.5 + k * 2.0 + 0.1) * sr), int((1.5 + k * 2.0 + 1.1) * sr)) for k in range(14)]
print("   master / deck line gain %.3f, relative difference without effect: %.4f" % (g, base)); print("   " + ", ".join("%d %.2f" % (k, out[k]) for k in range(14)))
low = [k for k, o in enumerate(out) if o <= base * 1.4]
check("every Beat FX changes the sound of channel 1 (only SND/RTN, a loop-through, does not)", len(low) == 1 and abs(out[low[0]] - base) < 0.05, "unchanged: %s, base %.2f" % (low, base))
check("no clipping or runaway feedback in any effect", np.abs(y[:, :2]).max() <= 0.9661, "peak %.3f" % np.abs(y[:, :2]).max())
dset(defaults=1)

# ---- 7: SYNC (button under deck B is a Swing button -> fired through the control registry, like MIDI does)
j("fire", key="syncB"); w(200); s = j.st()
check("SYNC B: tempo of deck B matches deck A (128 -> 124 BPM)", abs(s["B"]["bpm"] * s["B"]["rate"] - s["A"]["bpm"] * s["A"]["rate"]) < 0.05, "A %.2f, B %.2f BPM" % (s["A"]["bpm"] * s["A"]["rate"], s["B"]["bpm"] * s["B"]["rate"]))
j("fire", key="autoLoopA"); w(200); s = j.st(); check("LOOP 4 under deck A sets a 4-beat loop", s["A"]["loopOn"], str(s["A"]["loopOn"])); j("fire", key="autoLoopA")

# ---- 8: settings that must survive a restart (checked by j3.py after the program is started again)
dset(rate=96000, buf=512, o2={"dly": 120}, lim=True, limDb=-3, bits=24); ctl("xf", 0.5)
j.start(); w(600); s = j.st(); j("flush")
check("device restarted at 96 kHz / 512 from the settings", "96000" in s["status"] and "512" in s["status"], s["status"][:110])
errs = [l for l in j.st(log=300)["log"] if ("(!)" in l or "Exception" in l) and "те же каналы" not in l]
check("no errors in the log", not errs, str(errs[:3]))
sys.exit(0 if j.done() else 1)
