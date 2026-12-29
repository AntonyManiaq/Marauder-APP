# Android sound path (src/aaudio.rs) on Linux: the engine with the stand-in libaaudio.so (tests/fakeaaudio) + the HTML panel,
# which is the screen of the Android app. Started by tests/arun.sh (engine on port 8870).
from lib import *
import re, time
O = "/tmp/aa/out/"
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
log = lambda: open(O + "log.txt").read().splitlines() if os.path.exists(O + "log.txt") else []
def opens(): return [dict(re.findall(r"(\w+)=(\S+)", l)) for l in log() if l.startswith("open stream")]
def wait_run(): pg.wait_for_function("asio.state.running", timeout=8000); w(200)
def stop(): pg.click("#asioStop"); pg.wait_for_function("!asio.state.running", timeout=8000); w(300)

# ---- first start: the app has to make sound without any setup
devs = json.loads(ev("JSON.stringify(asio.devs)")); apis = json.loads(ev("JSON.stringify(asio.apis)"))
names = [d["name"] for d in devs]
check("device list: system output and input first, then the devices reported by the Java side", len(apis) == 1 and apis[0]["name"] == "AAudio" and devs[0]["outs"] == 2 and devs[0]["ins"] == 0 and devs[1]["ins"] == 2
      and "USB DJ Interface" in names and [d for d in devs if d["name"] == "USB DJ Interface" and d["outs"] == 4] and ev("asio.lib") == "AAudio", str([(d["name"], d["outs"], d["ins"]) for d in devs]))
check("first start: output chosen and started by itself on the system output", ev("asio.state.running") and ev("$('asioApi').value") == "AAudio" and "выбирает система" in ev("AS.dev"), ev("AS.dev"))
o = opens()
check("the stream asks for low latency, exclusive access, float, media/music, the device's own rate", len(o) == 1 and o[0]["dir"] == "o" and o[0]["dev"] == "0" and o[0]["perf"] == "12" and o[0]["sharing"] == "0" and o[0]["fmt"] == "2"
      and o[0]["usage"] == "1" and o[0]["content"] == "2" and o[0]["rate"] == "48000" and o[0]["ch"] == "2" and o[0]["cbframes"] == "0", str(o))
check("buffer set to two bursts", any(l == "buffer stream=0 frames=192" for l in log()), str([l for l in log() if l.startswith("buffer")]))
S = json.loads(ev("JSON.stringify(asio.state)"))
check("state: 48 kHz, output latency = the two bursts (4 ms)", S["sr"] == 48000 and abs(S["outLatency"] - 192 / 48000) < 1e-6 and S["apiType"] == 31, str(S)[:300])
pg.set_input_files("#fileInput", [M + "sine1k.wav"]); pg.wait_for_function("library.length>=1", timeout=30000); ev("loadTrack(A, library[0])"); w(300)
ev("play(A)"); w(1500); ev("pause(A)"); w(200); stop()
sr, ch, y = load(O + "out-0.wav")
on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
check("deck A plays through the AAudio stream: 1000 Hz on both channels", ch == 2 and abs(peakf(y, sr, 0, on + 0.2, on + 1.2) - 1000) < 2 and rms(y, sr, 1, on + 0.2, on + 1.2) > 0.05, "f=%.1f rms=%.3f" % (peakf(y, sr, 0, on + 0.2, on + 1.2), rms(y, sr, 1, on + 0.2, on + 1.2)))
seg = y[int((on + 0.3) * sr):int((on + 1.2) * sr), 0]; ph = np.unwrap(np.angle(np.fft.ifft(np.fft.fft(seg) * (np.fft.fftfreq(len(seg)) > 0) * 2))); d = np.diff(ph) * sr / (2 * np.pi)
check("no gaps or clicks in the tone (bursts of 96 frames)", np.abs(d[200:-200] - 1000).max() < 30, "largest deviation of the momentary frequency %.1f Hz" % np.abs(d[200:-200] - 1000).max())

# ---- USB interface with 4 outputs: MASTER on 1/2, headphones (CUE) on 3/4 of the same card; fixed block
pg.select_option("#asioDevSel", "USB DJ Interface"); w(200)
check("the 4-channel card offers OUT 3/4 for output 2", "OUT 3/4" in ev("[...$('asioCh2').options].map(o=>o.textContent).join('|')"))
pg.select_option("#asioCh2", "2,3"); pg.select_option("#asioBuf", "256"); w(200)
n0 = len(opens()); t.start(); o = opens()[n0:]
check("stream on the chosen device: id 7, 4 channels, callback of 256 frames", len(o) == 1 and o[0]["dev"] == "7" and o[0]["ch"] == "4" and o[0]["cbframes"] == "256", str(o))
k = int(o[0]["stream"])
ev("ctl.hpMix.set(0); setCue(0, true); play(A)"); w(1500); ev("pause(A)"); w(200); stop()
sr, ch, y = load(O + "out-%d.wav" % k); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
check("MASTER on OUT 1/2 and CUE of channel 1 on OUT 3/4 of the same card", ch == 4 and rms(y, sr, 0, on + 0.2, on + 1.2) > 0.05 and rms(y, sr, 2, on + 0.2, on + 1.2) > 0.05 and rms(y, sr, 3, on + 0.2, on + 1.2) > 0.05, "rms %s" % [round(rms(y, sr, c, on + 0.2, on + 1.2), 3) for c in range(4)])
ev("setCue(0, false)"); w(200); t.start(); k2 = int(opens()[-1]["stream"]); ev("play(A)"); w(1200); ev("pause(A)"); w(200); stop()
sr, ch, y = load(O + "out-%d.wav" % k2); on = np.flatnonzero(np.abs(y[:, 0]) > 0.01)[0] / sr
check("CUE off: OUT 3/4 silent, MASTER still there", rms(y, sr, 2, on + 0.2, on + 1.0) < 1e-4 and rms(y, sr, 0, on + 0.2, on + 1.0) > 0.05, "%.5f" % rms(y, sr, 2, on + 0.2, on + 1.0))

# ---- input (microphone / line of the USB card) into channel 3: a separate AAudio stream, matched to the output clock
io = ev("[...$('asioIn3').options].map(o=>o.value+' = '+o.textContent).join(' | ')")
check("inputs are offered: system input and the USB card", "Вход Android" in io and "USB DJ Interface" in io, io)
pg.select_option("#asioIn3", "AAudio::USB DJ Interface|0,1"); w(200); ev("ctl.fader3.set(0.8)")
n0 = len(opens()); t.start(); o = opens()[n0:]; w(2500)
S = json.loads(ev("JSON.stringify(asio.state)")); stop()
oi = [x for x in o if x["dir"] == "i"]; oo = [x for x in o if x["dir"] == "o"]
check("an input stream is opened next to the output stream: device 8, low latency, unprocessed preset", len(oi) == 1 and len(oo) == 1 and oi[0]["dev"] == "8" and oi[0]["perf"] == "12" and oi[0]["preset"] == "6" and oi[0]["ch"] == "2", str(o))
sr, ch, y = load(O + "out-%s.wav" % oo[0]["stream"]); n = len(y) / sr
a = tone(y, sr, 0, 440, n - 1.5, n - 0.3)
check("the 440 Hz of the input arrives on MASTER through channel 3", a > 0.05 and abs(peakf(y, sr, 0, n - 1.5, n - 0.3) - 440) < 2, "amplitude %.3f at %.1f Hz" % (a, peakf(y, sr, 0, n - 1.5, n - 0.3)))
seg = y[int((n - 1.5) * sr):int((n - 0.3) * sr), 0]; ph = np.unwrap(np.angle(np.fft.ifft(np.fft.fft(seg) * (np.fft.fftfreq(len(seg)) > 0) * 2))); d = np.diff(ph) * sr / (2 * np.pi)
check("input coupling runs without drop-outs", np.abs(d[300:-300] - 440).max() < 20 and S["aux"] and S["aux"][0]["device"] == "USB DJ Interface", "deviation %.1f Hz; aux %s" % (np.abs(d[300:-300] - 440).max(), str(S["aux"])[:160]))
pg.select_option("#asioIn3", ""); ev("ctl.fader3.set(0)"); w(200)

# ---- the device goes away while playing (USB card pulled out): the stream comes back on the system output by itself
ev("setCue(0, true)"); t.start(); k = int(opens()[-1]["stream"]); ev("play(A)"); w(1000)
open(O + "gone-7", "w").close(); open(O + "disconnect", "w").write("1"); w(2500)
o = opens(); last = o[-1]; lg = log()
check("the stream reported 'disconnected' and a new one was opened without any action in the app", any(l == "disconnect stream=%d" % k for l in lg) and int(last["stream"]) > k and last["dev"] == "0" and last["ch"] == "2"
      and any(l == "start stream=%s" % last["stream"] for l in lg) and any("dev=7 -> unavailable" in l for l in lg), str(last))
check("the panel still shows the output running", ev("asio.state.running"))
w(1200); ev("pause(A)"); w(200); stop(); ev("setCue(0, false)")
sr, ch, y1 = load(O + "out-%d.wav" % k); sr, ch2, y2 = load(O + "out-%s.wav" % last["stream"])
check("the phone's own output gets MASTER only: the headphone signal of OUT 3/4 is dropped, not mixed in", ch == 4 and ch2 == 2 and abs(rms(y2, sr, 0, 0.5, 1.5) - rms(y1, sr, 0, 0.3, 0.8)) < 0.004 and rms(y1, sr, 2, 0.3, 0.8) > rms(y1, sr, 0, 0.3, 0.8) * 1.15,
      "card: MASTER %.3f, CUE %.3f; phone: %.3f" % (rms(y1, sr, 0, 0.3, 0.8), rms(y1, sr, 2, 0.3, 0.8), rms(y2, sr, 0, 0.5, 1.5)))
check("sound before the loss and again after it (the deck kept playing)", rms(y1, sr, 0, len(y1) / sr - 0.5) > 0.05 and rms(y2, sr, 0, 0.5, 1.5) > 0.05 and abs(peakf(y2, sr, 0, 0.5, 1.5) - 1000) < 2, "%.3f / %.3f" % (rms(y1, sr, 0, len(y1) / sr - 0.5), rms(y2, sr, 0, 0.5, 1.5)))
os.remove(O + "gone-7")
closes = [l for l in log() if l.startswith("close")]
check("every stream that was opened is closed again", len(closes) == len(opens()), "%d opened, %d closed" % (len(opens()), len(closes)))

t.done("ANDROID AUDIO PATH")
