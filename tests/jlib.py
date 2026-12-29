"""Client of the Java window's test port (option --test-port): one JSON per line."""
import json, socket, time

class J:
    def __init__(self, port=8911, wait=40):
        import os
        end = time.time() + max(wait, int(os.environ.get("J_WAIT", "0")))        # J_WAIT: slow starts (Wine)
        while True:
            try:
                self.s = socket.create_connection(("127.0.0.1", port), timeout=30)
                break
            except OSError:
                if time.time() > end: raise
                time.sleep(0.3)
        self.f = self.s.makefile("rwb")
        self.ok = 0; self.bad = 0
        if os.environ.get("J_FREEZE"): self("freeze", on=True)           # Wine: its graphics are too slow for checks with fixed timing
    def __call__(self, c, **kw):
        kw["c"] = c
        self.f.write((json.dumps(kw) + "\n").encode()); self.f.flush()
        r = json.loads(self.f.readline().decode())
        if isinstance(r, dict) and "err" in r and c != "state": raise RuntimeError(f"{c} {kw}: {r['err']}")
        return r
    def st(self, **kw): return self("state", **kw)
    def wait(self, fn, t=15, step=0.1):
        end = time.time() + t
        while time.time() < end:
            try:
                v = fn()
                if v: return v
            except Exception: pass
            time.sleep(step)
        return False
    def check(self, name, cond, info=""):
        if cond: self.ok += 1; print(f"  ok   {name}")
        else: self.bad += 1; print(f"  FAIL {name}  {info}")
        return cond
    def done(self):
        print(f"== {self.ok} passed, {self.bad} failed")
        return self.bad == 0

import wave, numpy as np
DUMP = "/tmp/jt/out.wav"
TP = __import__("os").environ.get("J_TMP", "/tmp/jt/")                # folder for screenshots as the tested program sees it (Wine: Z:/tmp/jt/)
M = __import__("os").environ.get("J_MEDIA", "/tmp/media/")          # J_MEDIA: path as the tested program sees it (Wine: Z:/tmp/media/)
def load(name=DUMP):
    w = wave.open(name); sr = w.getframerate(); ch = w.getnchannels(); sw = w.getsampwidth()
    raw = w.readframes(w.getnframes()); w.close()
    if sw == 2:
        y = np.frombuffer(raw, dtype='<i2').reshape(-1, ch) / 32768
    else:
        a = np.frombuffer(raw, dtype=np.uint8).reshape(-1, 3).astype(np.int32)
        v = a[:, 0] | (a[:, 1] << 8) | (a[:, 2] << 16); v = np.where(v >= 1 << 23, v - (1 << 24), v)
        y = v.reshape(-1, ch) / (1 << 23)
    return sr, ch, y
def rms(y, sr, c, t0=0.0, t1=None):
    seg = y[int(t0 * sr):(int(t1 * sr) if t1 else len(y)), c]; return float(np.sqrt((seg ** 2).mean())) if len(seg) else 0.0
def peakf(y, sr, c, t0=0.0, t1=None):
    v = y[int(t0 * sr):(int(t1 * sr) if t1 else len(y)), c]; S = np.abs(np.fft.rfft(v * np.hanning(len(v)))); return float(np.fft.rfftfreq(len(v), 1 / sr)[np.argmax(S)])
def tone(y, sr, c, f, t0=0.0, t1=None):
    v = y[int(t0 * sr):(int(t1 * sr) if t1 else len(y)), c]; n = len(v); t = np.arange(n) / sr; w = np.hanning(n)
    return float(2 * abs(np.sum(v * w * np.exp(-2j * np.pi * f * t))) / np.sum(w)) if n else 0.0
def db(x): return 20 * np.log10(max(x, 1e-9))

def start(j):
    j("dev", do="start"); assert j.wait(lambda: j.st()["running"], 10), "device did not start"; time.sleep(0.15)
def stop(j):
    j("dev", do="stop"); assert j.wait(lambda: not j.st()["running"], 10), "device did not stop"; time.sleep(0.3); return load()
J.start = start; J.stop = stop
J.w = lambda self, ms: time.sleep(ms / 1000)
