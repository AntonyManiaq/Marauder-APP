# part 3: the real driver path (PortAudio calls) against the test double tests/fakepa: ASIO duplex, second device with another clock, separate input device, errors
from lib import *
O = "/tmp/fk/out/"
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
def stop(*devs):
    pg.click("#asioStop"); pg.wait_for_function("!asio.state.running", timeout=8000); w(300); return [load(O + "out-%d.wav" % d) for d in devs]
def onsets(v, sr, thr=0.01, gap=0.2):
    idx = np.flatnonzero(np.abs(v) > thr); out = []
    for i in idx:
        if not out or i - last > gap * sr: out.append(i)
        last = i
    return np.array(out)
if ev("asio.state.running"): stop()
pg.click("#asioReset"); w(300)
pg.set_input_files("#fileInput", [M + "sine1k.wav"]); pg.wait_for_function("library.length>=1", timeout=30000); ev("loadTrack(A, library[0])"); w(200)
check("first start: ASIO is offered first and chosen, channel names and buffer sizes come from the driver", ev("$('asioApi').value") == "ASIO" and "Line Out 3" in ev("$('asioCh2').selectedOptions[0].textContent") and ev("[...$('asioBuf').options].map(o=>o.value).join()") == "0,64,128,256,512,1024,2048", ev("$('asioDrvInfo').textContent"))

# ---- ASIO duplex: inputs and outputs in ONE driver callback -> pass-through adds no buffer of its own
pg.select_option("#asioBuf", "128"); pg.select_option("#asioIn3", "@|0,1"); pg.select_option("#asioIn4", "@|4,4"); w(200); ev("ctl.fader3.set(0.8); ctl.fader4.set(0)")
t.start(); w(2600); st = ev("JSON.stringify(asio.state)"); stats = pg.inner_text("#asioStats"); note = pg.inner_text("#asioInNote"); ev("ctl.fader3.set(0); ctl.fader4.set(0.8)"); w(1600)
(sr, ch, y), = stop(0); S = json.loads(st)
on = onsets(y[:int(2.4 * sr), 0], sr); lat = (on % (sr // 2)); lat = np.where(lat > sr // 4, lat - sr // 2, lat)
print("  state:", st[:330]); print("  stats:", stats.replace("\n", " / ")); print("  note:", note)
check("ASIO duplex stream: 6 outputs + inputs in one stream at the chosen buffer 128", S["block"] == 128 and S["outChannels"] == 4 and S["inChannels"] >= 5 and S["apiType"] == 3 and not S["aux"], "block %s, out %s, in %s" % (S["block"], S["outChannels"], S["inChannels"]))
check("pass-through CH3: input burst appears in the SAME driver buffer (0 samples added by the program)", len(on) >= 4 and np.all(np.abs(lat) <= 2), "burst onsets shifted by %s samples" % lat.tolist())
f4 = peakf(y, sr, 0, len(y) / sr - 1.2, len(y) / sr - 0.2); check("CH4 from mono input 5 (660 Hz) after switching the faders", abs(f4 - 660) < 12, "%.0f Hz" % f4)
tot = (S["inLatency"] + S["outLatency"]) * 1000; check("panel shows the true through delay (driver in + out)", ("%.1f" % tot) in stats or ("%.0f" % tot) in stats, "driver in %.1f + out %.1f ms" % (S["inLatency"] * 1000, S["outLatency"] * 1000))
ev("ctl.fader4.set(0)"); pg.select_option("#asioIn3", ""); pg.select_option("#asioIn4", "")
try: os.remove(O + "panel-opened")
except OSError: pass
pg.click("#asioPanel"); w(700); check("⚙ opens the ASIO driver panel", os.path.exists(O + "panel-opened"), pg.inner_text("#asioStatus")[:80])
pg.select_option("#asioRate", "96000"); t.start(); ev("seek(A,0); play(A)"); w(1500); ev("pause(A)"); (sr, ch, y), = stop(0)
check("ASIO at 96 kHz: 1 kHz track at the right pitch", sr == 96000 and abs(peakf(y, sr, 0, 0.5, 1.3) - 1000) < 3, "%d Hz, %.1f Hz" % (sr, peakf(y, sr, 0, 0.5, 1.3)))
pg.select_option("#asioRate", "88200"); pg.click("#asioStart"); w(1200); stx = pg.inner_text("#asioStatus")
check("a rate the driver refuses: falls back to the device rate and says so", ev("asio.state.running") and ev("asio.state.sr") == 48000 and "88200 Гц не поддерживается" in stx, stx.replace("\n", " / ")[:200])
stop()
pg.select_option("#asioRate", "0"); pg.select_option("#asioBuf", "0")

# ---- ASIO main device + second device of another kind (DirectSound B, clock 0.3 % fast): MASTER on both for 25 s
pg.select_option("#asioMode", "booth"); pg.select_option("#asioDev2", "Windows DirectSound::FAKE DirectSound B"); w(300)
t.start(); ev("seek(A,0); play(A)"); w(25000); st = json.loads(ev("JSON.stringify(asio.state)")); es = ev("JSON.stringify(EN.stats)"); stats = pg.inner_text("#asioStats"); ev("pause(A)"); w(200)
(sr, ch, y), (sr2, ch2, y2) = stop(0, 2); print("  aux:", json.dumps(st["aux"], ensure_ascii=False)[:300]); print("  stats:", stats.replace("\n", " / ")[:400]); print("  engine:", es[:300])
a = np.flatnonzero(np.abs(y2[:, 0]) > 0.02); seg = y2[a[0] + sr2 // 2:a[-1] - sr2 // 4, 0]
# a dropout shows as a hole in the sine envelope
env = np.abs(seg).reshape(-1)[:len(seg) // 64 * 64].reshape(-1, 64).max(axis=1); holes = int((env < 0.5 * np.median(env)).sum())
f = peakf(y2, sr2, 0, (a[-1] - 11 * sr2) / sr2, (a[-1] - sr2) / sr2)
check("second device with a faster clock: 25 s without a single dropout (clock drift is corrected)", holes == 0 and len(seg) > 20 * sr2, "%d holes in %.1f s, level %.3f" % (holes, len(seg) / sr2, np.median(env)))
check("the second device plays in step with the first one (tone 1000 / 1.003 = 997 Hz in its own samples)", abs(f - 1000 / 1.003) < 0.5, "%.2f Hz" % f)
check("the first (ASIO) device is untouched: exactly 1000 Hz", abs(peakf(y, sr, 0, 2, 20) - 1000) < 0.2, "%.2f Hz" % peakf(y, sr, 0, 2, 20))

# ---- DirectSound: output 1 = device A, output 2 = device B, input = separate microphone device (clock 0.2 % slow) -> CH3
pg.select_option("#asioApi", "Windows DirectSound"); w(300); pg.select_option("#asioDevSel", "FAKE DirectSound A"); w(200); pg.select_option("#asioMode", "ext"); pg.select_option("#asioDev2", "Windows DirectSound::FAKE DirectSound B"); pg.select_option("#asioTarget", "20")
pg.select_option("#asioIn3", "Windows DirectSound::FAKE DirectSound Mic|0,1"); w(200); ev("ctl.fader3.set(0.8); ctl.fader1.set(0); ctl.fader2.set(0); acts.cue3()")
pg.select_option("#asioSrc1", "master"); pg.select_option("#asioSrc2", "deckA")
t.start(); ev("seek(A,0); play(A)"); w(12000); st = json.loads(ev("JSON.stringify(asio.state)")); stats = pg.inner_text("#asioStats"); stx = pg.inner_text("#asioStatus"); ev("pause(A)")
(sr, ch, y), (sr2, ch2, y2) = stop(1, 2); print("  status:", stx.replace("\n", " / ")[:250]); print("  aux:", json.dumps(st["aux"], ensure_ascii=False)[:400]); print("  stats:", stats.replace("\n", " / ")[:400])
on = onsets(y[:, 0], sr); on = on[on > 1.5 * sr]; per = np.diff(on) / sr   # the first second is the start-up of the link
check("DirectSound, three devices: mic bursts from the separate input device reach MASTER on device A, none lost", len(on) >= 20 and np.all(np.abs(per - 0.5 / 0.998) < 0.012), "%d bursts, period %.4f…%.4f s (0.501 expected: the mic clock is 0.2 %% slow)" % (len(on), per.min(), per.max()))
check("deck A (line out) plays on device B at the same time", rms(y2, sr2, 0, 1, 10) > 0.1 and abs(peakf(y2, sr2, 0, 6, 11) - 1000 / 1.003) < 0.8 and json.loads(ev("JSON.stringify(EN.stats)"))["slips"] == 0, "rms %.3f, %.2f Hz, corrections: %s" % (rms(y2, sr2, 0, 1, 10), peakf(y2, sr2, 0, 6, 11), json.loads(ev("JSON.stringify(EN.stats)"))["slips"]))
check("3 streams reported (main + output 2 + input)", len(st["aux"]) == 2 and st["outs"] == [True, True] and st["ins"][0] is True, str([(a_.get("device"), a_.get("out")) for a_ in st["aux"]]))
ev("acts.cue3(); ctl.fader1.set(0.8); ctl.fader2.set(0.8); ctl.fader3.set(0)")
# ---- MME
pg.select_option("#asioApi", "MME"); w(300); t.start(); ev("seek(A,0); play(A)"); w(1500); stx = pg.inner_text("#asioStatus"); ev("pause(A)"); (sr, ch, y), = stop(3)
check("MME device plays the master; output 2 (no channels) is reported as off", rms(y, sr, 0, 0.5) > 0.05 and "выход 2 выключен" in stx and ev("$('audioOutLabel').textContent") != "—", stx.replace("\n", " / ")[:150] + " | pill: " + ev("$('audioOutLabel').textContent"))
pg.select_option("#asioApi", "ASIO"); w(300); pg.click("#asioReset"); w(300)
if ev("asio.state.running"): stop()
t.done("PART 3")
