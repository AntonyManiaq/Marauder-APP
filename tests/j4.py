# Java window + engine, the macOS parts (started by jrun_mac.sh): Core Audio as PortAudio reports it (tests/fakepa in "mac" mode),
# the application-bundle folder layout, macOS texts and folders.
import sys, os, json, time; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
T = "/tmp/jm/"; O = T + "out/"; CA = "Core Audio::"
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30), "window not ready"
assert j.wait(lambda: j.st()["devs"] >= 4, 15), "no devices"
ctl = lambda k, v: j("ctl", key=k, v=v); click = lambda k, **kw: j("click", key=k, **kw); dset = lambda **kw: j("dev", set=kw)
ui = lambda: j("devui")
def opens():
    try: return open(O + "mac-open.log").read().split("\n")[:-1]
    except OSError: return []
def clear():
    try: os.remove(O + "mac-open.log")
    except OSError: pass
def stop(*devs):
    j("dev", do="stop"); assert j.wait(lambda: not j.st()["running"], 10), "device did not stop"; time.sleep(0.4); return [load(O + "out-%d.wav" % d) for d in devs]
def start():
    j("dev", do="start"); ok = j.wait(lambda: j.st()["running"], 10); assert ok, "device did not start: " + j.st()["status"]; time.sleep(0.15)
def onsets(v, sr, thr=0.01, gap=0.2):
    idx = np.flatnonzero(np.abs(v) > thr); out = []; last = 0
    for i in idx:
        if not out or i - last > gap * sr: out.append(i)
        last = i
    return np.array(out)
if j.st()["running"]: stop()

# ---- 1: first start on a "Mac": what the window offers
s = j.st(); u = ui(); eng = open(T + "engine.out", encoding="utf-8").read()
check("bundle layout: Java is taken from Contents/runtime/Contents/Home, the window file from Contents/Resources/app (no --java / --ui-jar given)",
      "Contents/runtime/Contents/Home/bin/java" in eng and s["open"], eng[-300:])
check("bundle layout: the PortAudio library is found in Contents/Frameworks", "libportaudio" in eng and "устройств: 4" in eng, eng[:400])
check("settings file follows the macOS rule: ~/Library/Application Support/DJM800/settings.json", s["settings"] == T + "home/Library/Application Support/DJM800/settings.json", s["settings"])
check("Core Audio is the offered sound system and the system's default output is chosen", s["api"] == "Core Audio" and s["dev"] == "FAKE MacBook Speakers" and u["api"] == ["Core Audio = Core Audio"], "%s / %s / %s" % (s["api"], s["dev"], u["api"]))
check("output list: the three devices with outputs, the microphone is not among them", len(u["dev"]) == 3 and not any("Microphone" in x for x in u["dev"]), str(u["dev"]))
check("button of the driver panel becomes «Настройка Audio-MIDI (macOS)»", u["panel"] == "Настройка Audio-MIDI (macOS)", u["panel"])
check("a device without inputs: the note sends to another device or to an aggregate device, not to ASIO", "агрегатное" in u["inNote"] and "ASIO" not in u["inNote"], u["inNote"][:120])
check("input list offers the inputs of the other Core Audio devices (mono microphone, stereo cards)",
      any(x.startswith(CA + "FAKE MacBook Microphone|0,0 = ") and "(моно)" in x for x in u["in"]) and any(x.startswith(CA + "FAKE USB Interface|0,1 = ") for x in u["in"]), str(u["in"]))
j("panel"); w(500); lg = " ".join(j.st(log=6)["log"])
check("the button is routed to the Core Audio branch of the engine (on Linux it answers that the program exists only in macOS)", "только в macOS" in lg, lg[-160:])

# ---- 2: built-in pair - speakers (no inputs) + separate microphone device -> CH3
j("add", files=[M + "sine1k.wav"]); assert j.wait(lambda: j.st()["lib"] >= 1, 30); j("load", deck="A", i=0); w(300)
clear(); dset(in3=CA + "FAKE MacBook Microphone|0,0"); ctl("fader3", 0.8); start(); w(7000); st = j.st(); d = j("dev")["state"]
(sr, ch, y), = stop(1); lg = opens(); print("  opens:", lg); print("  aux:", json.dumps(d.get("aux"), ensure_ascii=False)[:300])
on = onsets(y[:, 0], sr); on = on[on > 1.5 * sr]; per = np.diff(on) / sr
check("speakers + separate microphone: two Core Audio streams, each opened with the right to set the device (flags = 1)",
      len(lg) == 2 and all("info=1 flags=1 ok" in l for l in lg) and lg[0].startswith("dev=1 in=0 out=2") and lg[1].startswith("dev=0 in=1 out=0"), str(lg))
check("the microphone (other device) reaches MASTER: bursts every 0.5 s, none lost", len(on) >= 8 and np.all(np.abs(per - 0.5) < 0.012), "%d bursts, periods %s" % (len(on), np.round(per, 4).tolist()[:6]))
check("state: Core Audio (type 5), one extra stream that carries input CH3", d["apiType"] == 5 and len(d["aux"]) == 1 and d["aux"][0]["ins"] == [0] and d["aux"][0]["device"] == "FAKE MacBook Microphone", str(d)[:300])
check("status line names Core Audio and the device", "Core Audio" in st["status"] and "FAKE MacBook Speakers" in st["status"], st["status"][:120])

# ---- 3: audio interface, inputs and outputs in one Core Audio callback
dset(dev="FAKE USB Interface", in3="@|0,1", buf=128); w(300); u = ui()
check("channel names come from Core Audio: OUT 1/2 — Main 1, OUT 3/4 — Phones 1, IN 1/2 — Line In 1",
      any(x.startswith("0,1 = OUT 1/2 — Main 1") for x in u["ch1"]) and any(x.startswith("2,3 = OUT 3/4 — Phones 1") for x in u["ch2"]) and any(x.startswith("@|0,1 = IN 1/2 (стерео) — Line In 1") for x in u["in"]), "%s %s" % (u["ch1"], u["in"][:3]))
check("the main device's inputs are listed once (not again as a separate device)", not any(x.startswith(CA + "FAKE USB Interface|") for x in u["in"]) and any(x.startswith(CA + "FAKE Second Card|") for x in u["in"]), str(u["in"]))
bufs = [x.split(" = ")[0] for x in u["buf"]]
check("buffer list is limited to what the device accepts (32…2048), no «предпочитает» for Core Audio", "32" in bufs and "2048" in bufs and "4096" not in bufs and "32…2048" in u["drv"] and "предпочитает" not in u["drv"], "%s / %s" % (bufs, u["drv"]))
check("a device with inputs: the note says they run inside the driver", "прямо в драйвере" in u["inNote"], u["inNote"][:100])
dset(dev="FAKE MacBook Speakers"); w(200); u2 = ui()
check("a device whose channels have no names: plain OUT 1/2 (PortAudio's made-up «device: 1» is not shown)", u2["ch1"] == ["0,1 = OUT 1/2"], str(u2["ch1"]))
# (the master limiter is switched off for this measurement: its look-ahead is 1.5 ms by design)
dset(dev="FAKE USB Interface", in3="@|0,1", buf=128, lim=False); clear(); start(); w(2600); d = j("dev")["state"]; st = j.st()
(sr, ch, y), = stop(2); dset(lim=True); lg = opens(); print("  opens:", lg); print("  state:", json.dumps(d, ensure_ascii=False)[:330])
on = onsets(y[:int(2.4 * sr), 0], sr); lat = on % (sr // 2); lat = np.where(lat > sr // 4, lat - sr // 2, lat)
check("one duplex stream at the chosen buffer 128, device rate 44.1 kHz, Core Audio flags = 1", len(lg) == 1 and lg[0].startswith("dev=2 in=2 out=") and "sr=44100 frames=128 info=1 flags=1 ok" in lg[0] and d["block"] == 128 and d["inChannels"] == 2 and not d["aux"] and sr == 44100, str(lg))
check("pass-through CH3: the input burst appears in the SAME driver buffer (0 samples added by the program)", len(on) >= 4 and np.all(np.abs(lat) <= 2), "onsets shifted by %s samples" % lat.tolist())

# ---- 4: 96 kHz, deck A
dset(in3="", rate=96000); ctl("fader3", 0); start(); j("seek", deck="A", t=0); click("playA"); w(1600); click("playA"); (sr, ch, y), = stop(2)
check("Core Audio at 96 kHz: the 1 kHz track at the right pitch", sr == 96000 and abs(peakf(y, sr, 0, 0.5, 1.3) - 1000) < 3, "%d Hz, %.1f Hz" % (sr, peakf(y, sr, 0, 0.5, 1.3)))

# ---- 5: second Core Audio device with its own clock (0.3 % fast): MASTER on both
dset(rate=0, mode="booth", dev2=CA + "FAKE Second Card", o2={"ch": "0,1"}); w(300); u = ui()
check("second device list: the other Core Audio outputs, not the main device", any(x.startswith(CA + "FAKE Second Card = ") for x in u["dev2"]) and not any("FAKE USB Interface" in x for x in u["dev2"]), str(u["dev2"]))
clear(); start(); j("seek", deck="A", t=0); click("playA"); w(14000); d = j("dev")["state"]; es = j.st()["engine"]; click("playA"); w(200)
(sr, ch, y), (sr2, ch2, y2) = stop(2, 3); lg = opens(); print("  opens:", lg); print("  aux:", json.dumps(d.get("aux"), ensure_ascii=False)[:300]); print("  engine:", str(es)[:200])
a = np.flatnonzero(np.abs(y2[:, 0]) > 0.02); seg = y2[a[0] + sr2 // 2:a[-1] - sr2 // 4, 0]
env = np.abs(seg)[:len(seg) // 64 * 64].reshape(-1, 64).max(axis=1); holes = int((env < 0.5 * np.median(env)).sum())
f2 = peakf(y2, sr2, 0, (a[-1] - 9 * sr2) / sr2, (a[-1] - sr2) / sr2)
check("second device with a faster clock: 12 s without a dropout", holes == 0 and len(seg) > 11 * sr2, "%d holes in %.1f s" % (holes, len(seg) / sr2))
check("it plays in step with the first one (1000 / 1.003 = 997 Hz in its own samples); the first stays at exactly 1000 Hz", abs(f2 - 1000 / 1.003) < 0.5 and abs(peakf(y, sr, 0, 2, 11) - 1000) < 0.2, "%.2f Hz / %.2f Hz" % (f2, peakf(y, sr, 0, 2, 11)))
check("both streams opened as Core Audio «Pro» streams", len(lg) == 2 and all("info=1 flags=1 ok" in l for l in lg) and len(d["aux"]) == 1 and d["aux"][0]["out"] == 1, str(lg))

# ---- 6: the device refuses to be changed -> shared mode with a warning
open(O + "refuse-pro", "w").close(); clear(); dset(o2off=1); start(); w(600); st = j.st(); d = j("dev")["state"]; stop(2); lg = opens(); os.remove(O + "refuse-pro"); print("  opens:", lg)
check("the device refuses «Pro» mode: the stream is opened without it and the window says so", len(lg) >= 2 and "REFUSED" in lg[0] and "info=0 flags=0 ok" in lg[-1] and any("в общем режиме" in x for x in st["warn"]), "%s / %s" % (lg, st["warn"]))
dset(defaults=1)
sys.exit(0 if j.done() else 1)
