# The engine as a library inside a Java process (the way the Android app uses it), on a desktop JVM: tests/jni1.sh
import json, subprocess, sys, os, time, websocket
java, cp, libdir, work = sys.argv[1:5]
ok = True; n = 0
def check(what, cond, note=""):
    global ok, n; n += 1; ok = ok and bool(cond); print(("PASS " if cond else "FAIL ") + what + ((" | " + str(note)) if note != "" else "")); sys.stdout.flush()
p = subprocess.Popen([java, "-Djava.library.path=" + libdir, "-cp", cp, "JniCheck", work], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, encoding="utf-8")
def until(prefix):
    while True:
        l = p.stdout.readline()
        if not l: return None
        l = l.rstrip("\n")
        if l.startswith(prefix): return l
        print(l); sys.stdout.flush()
l = until("PORT ")
check("the Java side started the engine", l is not None, l)
port = int(l.split()[1])
ws = websocket.create_connection("ws://127.0.0.1:%d/ws" % port, origin="http://127.0.0.1:%d" % port, timeout=8)
def ask(msg, want):
    ws.send(json.dumps(msg))
    for _ in range(400):
        m = json.loads(ws.recv())
        if isinstance(m, dict) and m.get("t") == want: return m
hello = None
for _ in range(50):
    m = json.loads(ws.recv())
    if isinstance(m, dict) and m.get("t") == "hello": hello = m; break
check("the engine greets its control surface", hello is not None and hello.get("version", "").startswith(("12.", "15.")), hello and hello.get("version"))
d = ask({"t": "devs"}, "devs"); devs = d["devs"]
names = [(x["name"], x["outs"], x["ins"]) for x in devs]
check("device text crossed the JNI border intact (Cyrillic and an emoji in the name, 6 channels)", ("USB Звук 🎧 Pro", 6, 0) in names and ("USB Звук 🎧 Pro", 0, 2) in names, names)
check("rate and burst from the Java side: 44.1 kHz, low latency 2 x 128 frames", abs(devs[0]["sr"] - 44100) < 1 and abs(devs[0]["lowOut"] - 256 / 44100) < 1e-6, "%s / %.5f" % (devs[0]["sr"], devs[0]["lowOut"]))
p.stdin.write("\n"); p.stdin.flush(); until("CHANGED")
d = ask({"t": "devs", "rescan": True}, "devs"); names = [x["name"] for x in d["devs"]]
check("a new device list from Java replaces the old one at the next rescan", "Bluetooth" in names and "USB Звук 🎧 Pro" not in names and abs(d["devs"][0]["sr"] - 48000) < 1, names)
ws.close(); p.stdin.write("\n"); p.stdin.flush()
tail = until("JNI BORDER"); print(tail)
check("the Java process ended cleanly after shutdown", p.wait(timeout=20) == 0 and tail and "ALL PASS" in tail, p.returncode)
print("ENGINE AS A LIBRARY (JNI) " + ("ALL PASS (%d checks)" % n if ok else "HAS FAILURES")); sys.exit(0 if ok else 1)
