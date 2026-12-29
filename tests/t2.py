# part 2: outputs, inputs, mic, recording, FX, SYNC, settings, sessions
from lib import *
import urllib.request, glob
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
if ev("asio.state.running"): t.stop()
pg.click("#asioReset"); w(300)
pg.click("#demoTop"); pg.wait_for_function("A.buffer&&B.buffer", timeout=20000); w(300)
print("demo:", ev("library.map(t=>[t.name,t.bpm,+t.buffer.duration.toFixed(1)])"))
check("demo tracks made by the engine: 124 and 128 BPM on decks A / B", ev("[A.bpm,B.bpm]") == [124, 128], str(ev("[A.bpm,B.bpm,A.name,B.name]")))

# ---- 1: booth: MASTER on both outputs, output 2 delayed 250 ms, live change to 600 ms
pg.select_option("#asioMode", "booth"); pg.fill("#asioDlyN2", "250"); pg.dispatch_event("#asioDlyN2", "change"); w(100)
t.start(); ev("play(A)"); w(3200); ev("$('asioDly2').value=600; $('asioDly2').dispatchEvent(new Event('input'))"); w(3500); st = pg.inner_text("#asioStatus"); ev("pause(A)"); w(200)
sr, ch, y = t.stop(); T_ = len(y) / sr
l1 = lag_ms(y, sr, 0, 2, 0.8, 3.0); l2 = lag_ms(y, sr, 0, 2, T_ - 3.0, T_ - 0.5)
check("delay 250 ms on output 2", abs(l1 - 250) < 1.5, "measured %.2f ms | %s" % (l1, st[-70:]))
check("delay changed live to 600 ms", abs(l2 - 600) < 1.5 and ev("$('asioDlyN2').value") == "600", "measured %.2f ms" % l2)
pg.fill("#asioDlyN1", "5000"); pg.dispatch_event("#asioDlyN1", "change"); w(100); check("delay is limited to 0..1000 ms", ev("AS.o1.dly") == 1000, str(ev("AS.o1.dly")))
pg.fill("#asioDlyN1", "0"); pg.dispatch_event("#asioDlyN1", "change"); pg.fill("#asioDlyN2", "0"); pg.dispatch_event("#asioDlyN2", "change")

# ---- 2: external mixer, faders closed: DECK A -> out 1, DECK B -> out 2
pg.select_option("#asioMode", "ext"); ev("ctl.fader1.set(0); ctl.fader2.set(0); seek(A,0)")
t.start(); ev("play(A)"); w(2000); ev("pause(A)"); w(200); sr, ch, y = t.stop()
check("ext: DECK A on OUT 1/2 with the faders closed, OUT 3/4 (deck B, stopped) silent", rms(y, sr, 0, 0.5, 1.8) > 0.02 and rms(y, sr, 2) < 1e-5, "rms %.4f / %.6f" % (rms(y, sr, 0, 0.5, 1.8), rms(y, sr, 2)))
ev("ctl.fader1.set(0.8); ctl.fader2.set(0.8)")

# ---- 3: test tones, level, swapped channel pairs, same-pair refusal
pg.select_option("#asioCh1", "2,3"); pg.select_option("#asioCh2", "0,1"); ev("$('asioLvl2').value=50; $('asioLvl2').dispatchEvent(new Event('input'))")
t.start(); pg.click("#asioTest1"); w(1000); pg.click("#asioTest2"); w(1200); pk = ev("[$('asioPk1').style.width,$('asioPk2').style.width]"); sr, ch, y = t.stop()
p1 = np.abs(y[:, 2]).max(); p2 = np.abs(y[:, 0]).max()
check("test tones: output 1 = 880 Hz on OUT 3/4, output 2 = 660 Hz on OUT 1/2", abs(peakf(y, sr, 2) - 880) < 5 and abs(peakf(y, sr, 0) - 660) < 5, "f=%.0f / %.0f" % (peakf(y, sr, 2), peakf(y, sr, 0)))
check("level slider: output 2 at −20 dB", p1 > 0 and p2 > 0 and abs(db(p2 / p1) + 20) < 0.5, "peaks %.3f / %.3f = %.2f dB, label %s" % (p1, p2, db(p2 / p1), ev("$('asioLvlV2').textContent")))
pg.select_option("#asioCh2", "2,3"); t.start(); pg.click("#asioTest2"); w(900); stx = pg.inner_text("#asioStatus"); sr, ch, y = t.stop()
check("same channel pair for both outputs: output 2 is switched off with a warning, output 1 keeps working", "выход 2 выключен" in stx and "те же каналы" in stx and np.abs(y).max() < 1e-4, stx[-80:])
pg.click("#asioReset"); w(300)

# ---- 4: inputs -> CH3 / CH4 (NULL device: IN 1/2 = 440 Hz, IN 3/4 = 660 Hz, amplitude 0.25)
pg.select_option("#asioIn3", "@|0,1"); pg.select_option("#asioIn4", "@|2,3"); w(200)
ev("ctl.fader3.set(0); ctl.fader4.set(0)")
t.start(); w(1000); ev("ctl.fader3.set(0.8)"); w(1200); m3 = ev("[mix.meters[2].k, $('asioInPk3').style.width, $('asioInPk4').style.width]"); ev("ctl.fader3.set(0); ctl.fader4.set(0.8)"); w(1200); ev("ctl.low4.set(0); ctl.mid4.set(0); ctl.hi4.set(0)"); w(1000); ev("ctl.low4.set(.5); ctl.mid4.set(.5); ctl.hi4.set(.5); ctl.fader4.set(0); acts.cue3()"); w(1000)
note = pg.inner_text("#asioInNote"); stt = pg.inner_text("#asioStats"); ev("acts.cue3()"); sr, ch, y = t.stop()
a = [tone(y, sr, 0, 440, 0.2, 0.9), tone(y, sr, 0, 440, 1.3, 2.0), tone(y, sr, 0, 660, 1.3, 2.0), tone(y, sr, 0, 660, 2.6, 3.2), tone(y, sr, 0, 440, 2.6, 3.2), tone(y, sr, 0, 660, 3.7, 4.2), tone(y, sr, 2, 440, 4.7, 5.2), tone(y, sr, 0, 440, 4.7, 5.2)]
print("  input note:", note, "|", stt.replace("\n", " / ")[:200])
check("CH3 fader closed: silence; open: IN 1/2 (440 Hz) on MASTER, CH4 not heard", a[0] < 1e-4 and a[1] > 0.05 and a[2] < 1e-4, "%.5f / %.3f / %.5f" % (a[0], a[1], a[2]))
check("CH4: IN 3/4 (660 Hz) on MASTER, CH3 closed", a[3] > 0.05 and a[4] < 1e-4, "%.3f / %.5f" % (a[3], a[4]))
check("EQ of channel 4 acts on the live input (all three bands killed)", db(a[5] / a[3]) < -12, "%.1f dB" % db(a[5] / a[3]))
check("CUE 3 sends the live input to the headphones with the fader closed", a[6] > 0.05 and a[7] < 1e-4, "cue %.3f, master %.5f" % (a[6], a[7]))
check("channel 3 meter and input meters move", m3[0] > 0 and m3[1] not in ("", "0%") and m3[2] not in ("", "0%"), str(m3))
# pass-through timing: phase of 440 Hz at the output against the generator (same callback block -> no extra delay)
pg.select_option("#asioIn3", ""); pg.select_option("#asioIn4", "")

# ---- 5: microphone input + TALK OVER + recording (master and mic only)
pg.select_option("#asioInMic", "@|2,2"); w(200); ev("ctl.fader1.set(0.8); ctl.xf.set(0.5); seek(A,0)")
t.start(); ev("play(A)"); w(1200); ev("sws.micSw.set(1)"); w(1200); ev("sws.micSw.set(2)"); w(1500); g2 = ev("G.deckBus.gain.value"); ev("sws.micSw.set(0)"); w(600); g0 = ev("G.deckBus.gain.value"); ev("pause(A)"); sr, ch, y = t.stop()
m = [tone(y, sr, 0, 660, 0.3, 1.0), tone(y, sr, 0, 660, 1.6, 2.2)]
check("MIC switch OFF: no mic; ON: mic input (660 Hz) in the master", m[0] < 2e-3 and m[1] > 0.03, "%.5f -> %.3f" % (m[0], m[1]))
check("TALK OVER ducks the music while the mic is loud", g2 < 0.5 and g0 > 0.7, "deck bus gain %.2f, after OFF %.2f" % (g2, g0))

for f in glob.glob("/tmp/rs-rec/*.wav"): os.remove(f)
pg.click(".tab[data-tab=rec]"); pg.select_option("#recBits", "24"); pg.click(".tab[data-tab=devices]")
t.start(); ev("seek(A,0); play(A)"); w(500); pg.click("#recBtn"); w(2500); btn = pg.inner_text("#recBtn"); pg.click("#recBtn"); w(700); ev("pause(A)"); t.stop()
fs = sorted(glob.glob("/tmp/rs-rec/*.wav")); print("  rec files:", [(os.path.basename(f), os.path.getsize(f)) for f in fs], "| button:", btn)
ok = len(fs) == 1
if ok:
    w_ = wave.open(fs[0]); bits = w_.getsampwidth() * 8; w_.close(); sr, ch, y = load(fs[0])
    check("● REC writes a 24-bit stereo WAV of the master at the device rate", bits == 24 and ch == 2 and sr == 48000 and abs(len(y) / sr - 2.5) < 0.35 and rms(y, sr, 0) > 0.02, "%d bit, %d ch, %d Hz, %.2f s, rms %.3f" % (bits, ch, sr, len(y) / sr, rms(y, sr, 0)))
    pg.click(".tab[data-tab=rec]"); w(400); rows = ev("[...document.querySelectorAll('#recordings .libItem')].map(d=>d.querySelector('.name').textContent+' | '+d.querySelector('.meta').textContent+' | '+!!d.querySelector('audio'))")
    r = urllib.request.urlopen(URL + "rec/" + os.path.basename(fs[0])); body = r.read()
    rq = urllib.request.Request(URL + "rec/" + os.path.basename(fs[0]), headers={"Range": "bytes=0-99"}); r2 = urllib.request.urlopen(rq); part = r2.read()
    check("Recordings tab lists the file with a player; the file is served (also by ranges)", len(rows) == 1 and "true" in rows[0] and len(body) == os.path.getsize(fs[0]) and r2.status == 206 and len(part) == 100 and part == body[:100], "%s | %s, %d bytes, range %d" % (rows, r.headers.get("Content-Type"), len(body), r2.status))
    pg.locator("#recordings .libItem button").click(); w(500); check("✕ deletes the recording", not glob.glob("/tmp/rs-rec/*.wav") and ev("document.querySelectorAll('#recordings .libItem').length") == 0)
else:
    check("● REC writes a WAV file", False, str(fs))
pg.select_option("#recSourceSelect", "mic"); pg.select_option("#recBits", "16"); pg.click(".tab[data-tab=devices]")
t.start(); ev("seek(A,0); play(A)"); w(300); pg.click("#recBtn"); w(1500); pg.click("#recBtn"); w(600); ev("pause(A)"); t.stop(); fs = sorted(glob.glob("/tmp/rs-rec/*.wav"))
if fs:
    sr, ch, y = load(fs[0]); check("record source «только Mic»: 16-bit file holds the mic (660 Hz) and no music", abs(peakf(y, sr, 0) - 660) < 3 and tone(y, sr, 0, 660) > 0.03 and abs(rms(y, sr, 0) - tone(y, sr, 0, 660) / np.sqrt(2)) < 0.01, "f=%.0f, tone %.3f, rms %.3f" % (peakf(y, sr, 0), tone(y, sr, 0, 660), rms(y, sr, 0)))
else: check("record source mic", False)
pg.click(".tab[data-tab=rec]"); pg.select_option("#recSourceSelect", "master"); pg.click(".tab[data-tab=devices]"); pg.select_option("#asioInMic", ""); w(200)

# ---- 6: all 14 Beat FX on all 8 targets without an error; then each effect on channel 1 must change the sound
t.start(); ev("seek(A,0); seek(B,0); play(A); play(B)")
for c in range(8):
    for k in range(14):
        ev("sws.fxSel.set(%d); sws.fxChSel.set(%d); if(!fx.on)acts.fxOn();" % (k, c)); w(25)
w(400); st = ev("[fx.on, FX_LIST[fx.type][0], FX_CH[fx.ch], !!fx.unit]"); ld = ev("EN.stats&&[EN.stats.load, EN.stats.nodes, EN.stats.xr]"); ev("acts.fxOn(); pause(B)"); t.stop()
check("14 effects × 8 targets switch without errors", st[0] and not t.errs, "%s, engine load/nodes/xruns %s" % (st, ld))
names = ev("FX_LIST.map(x=>x[0])")
# output 1 = MASTER (with the effect), output 2 = DECK A line output (dry, before the mixer): the difference is what the effect does
pg.select_option("#asioSrc1", "master"); pg.select_option("#asioSrc2", "deckA"); ev("sws.fxChSel.set(0); ctl.fxDepth.set(0.9)")
t.start(); ev("seek(A,0); play(A)"); w(1500)
for k in range(14):
    ev("sws.fxSel.set(%d); if(!fx.on)acts.fxOn()" % k); w(1100); ev("if(fx.on)acts.fxOn()"); w(900)
ev("pause(A)"); sr, ch, y = t.stop(); on = np.flatnonzero(np.abs(y[:, 2]) > 0.003)[0]
wet = y[on:, 0]; dry = y[on:, 2]; n0 = int(0.3 * sr); n1 = int(1.3 * sr); g = float(np.dot(wet[n0:n1], dry[n0:n1]) / np.dot(dry[n0:n1], dry[n0:n1])); d = wet - g * dry
base = float(np.sqrt((d[n0:n1] ** 2).mean())) / (g * float(np.sqrt((dry[n0:n1] ** 2).mean()))); out = []
for k in range(14):
    s0 = int((1.5 + k * 2.0 + 0.1) * sr); seg = d[s0:s0 + int(1.0 * sr)]; ref = g * dry[s0:s0 + int(1.0 * sr)]; out.append(float(np.sqrt((seg ** 2).mean()) / np.sqrt((ref ** 2).mean())) if len(seg) else 0)
print("  master / deck line gain %.3f, relative difference without effect: %.4f" % (g, base)); print("  " + ", ".join("%s %.2f" % (names[k], out[k]) for k in range(14)))
snd = names.index('SND/RTN'); check("every Beat FX changes the sound of channel 1 (SND/RTN is a loop-through)", abs(out[snd] - base) < 0.05 and all(o > base * 1.4 for k, o in enumerate(out) if k != snd), "smallest change %.2f against %.2f without effect (the all-pass of the COLOR section turns the phase)" % (min(o for k, o in enumerate(out) if k != snd), base))
pg.select_option("#asioMode", "mix")
check("no clipping or runaway feedback in any effect", np.abs(y).max() <= 1.0 and np.isfinite(y).all(), "peak %.3f" % np.abs(y).max())

# ---- 7: SYNC: deck B (128) follows deck A (124)
ev("ctl.tempoA.set(0.5); ctl.tempoB.set(0.5)"); pg.click("#syncB"); w(200); bp = ev("[A.bpm*(1+effPitch(A)/100), B.bpm*(1+effPitch(B)/100), B.ui.bpm.textContent]")
check("SYNC B: tempo of deck B matches deck A", abs(bp[0] - bp[1]) < 0.06, str(bp)); ev("ctl.tempoB.set(0.5)")

# ---- 8: settings are kept, autostart after reload, a second window takes over, reset
pg.select_option("#asioMode", "ext"); pg.select_option("#asioBuf", "512"); pg.select_option("#asioRate", "96000"); pg.select_option("#asioTarget", "50"); pg.fill("#asioDlyN2", "120"); pg.dispatch_event("#asioDlyN2", "change"); pg.select_option("#asioIn3", "@|0,0"); ev("$('asioAuto').checked||$('asioAuto').click()"); w(200)
print("  saved:", ev("localStorage.getItem('djm800-rs-dev-v1')"))
pg.reload(); pg.wait_for_function("typeof asio!=='undefined'&&asio.state.running", timeout=10000); w(400)
got = ev("[$('asioMode').value,$('asioBuf').value,$('asioRate').value,$('asioTarget').value,$('asioDlyN2').value,$('asioIn3').value,$('asioAuto').checked,asio.state.sr,asio.state.block].join('|')")
check("settings restored after reload and the output starts by itself at 96 kHz / 512", got == "ext|512|96000|50|120|@|0,0|true|96000|512", got + " | " + pg.inner_text("#asioStatus")[:120])
pg.click("#demoTop"); pg.wait_for_function("A.buffer&&B.buffer", timeout=20000); pg.click(".tab[data-tab=devices]"); ev("play(A)"); w(1500); ev("pause(A)"); w(200); sr, ch, y = t.stop()
check("96 kHz device: deck A audible, demo track at the right pitch", sr == 96000 and rms(y, sr, 0, 0.3) > 0.02, "%d Hz, rms %.3f" % (sr, rms(y, sr, 0, 0.3)))
pg2 = t.page(); w(600); banner = ev("document.body.innerText.includes('другом окне')||!EN.open")
check("a second window takes the engine over, the first one says so and does not fight for it", banner and pg2.evaluate("EN.open"), "first window open=%s" % ev("EN.open")); pg2.close(); w(300)
t.pg = pg = t.page(); pg.click("#asioReset"); w(300); got = ev("[$('asioMode').value,$('asioCh1').value,$('asioCh2').value,$('asioRate').value,$('asioDlyN2').value,$('asioIn3').value].join('|')")
check("reset to defaults", got == "mix|0,1|2,3|0|0|", got)
if ev("asio.state.running"): t.stop()
pg.click("#asioDiagBtn"); w(400); dg = ev("$('asioDiag').value"); check("diagnostics report", len(dg) > 300 and __import__("re").search(r'"version": "\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?"', dg) is not None, "%d chars: %s" % (len(dg), dg[:140].replace("\n", " ")))
t.done("PART 2")
