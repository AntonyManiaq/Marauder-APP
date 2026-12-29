from playwright.sync_api import sync_playwright
import wave, numpy as np, sys, json, os, time
URL = os.environ.get("DJM_URL", "http://127.0.0.1:8800/")
DUMP = "/tmp/rs-dump.wav"
M = "/tmp/media/"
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
    """amplitude of the sine component f (Hz)"""
    v = y[int(t0 * sr):(int(t1 * sr) if t1 else len(y)), c]; n = len(v); t = np.arange(n) / sr; w = np.hanning(n)
    return float(2 * abs(np.sum(v * w * np.exp(-2j * np.pi * f * t))) / np.sum(w)) if n else 0.0
def lag_ms(y, sr, ca, cb, t0, t1, maxlag=1.1):
    a = y[int(t0 * sr):int(t1 * sr), ca]; b = y[int(t0 * sr):int(t1 * sr), cb]; n = len(a); F = np.fft.rfft(a, 2 * n); Gf = np.fft.rfft(b, 2 * n)
    cc = np.fft.irfft(np.conj(F) * Gf); m = int(maxlag * sr); k = int(np.argmax(cc[:m])); return 1000.0 * k / sr
def db(x): return 20 * np.log10(max(x, 1e-9))
class T:
    def __init__(self, headless=True):
        self.ok = True; self.n = 0; self.fails = []
        # 12.4: the panel keeps its library between starts; every test part starts with an empty one
        __import__("shutil").rmtree(os.environ.get("DJM_LIB", "/tmp/nl/data/panel-library"), ignore_errors=True)
        self.p = sync_playwright().start(); self.b = self.p.chromium.launch()
        self.cx = self.b.new_context(viewport={"width": 1500, "height": 1100}); self.errs = []
        self.pg = self.page()
    def page(self):
        pg = self.cx.new_page()
        pg.on("pageerror", lambda e: self.errs.append("PAGEERROR " + str(e)))
        pg.on("console", lambda m: self.errs.append(m.type + ": " + m.text) if m.type in ("error", "warning") else None)
        pg.on("dialog", lambda d: d.accept())
        pg.goto(URL); pg.wait_for_function("typeof EN!=='undefined' && EN.open && typeof asio!=='undefined' && asio.got", timeout=15000); pg.wait_for_timeout(400); pg.click(".tab[data-tab=devices]")
        return pg
    def ev(self, s): return self.pg.evaluate(s)
    def w(self, ms): self.pg.wait_for_timeout(ms)
    def check(self, name, cond, detail=""):
        self.n += 1; self.ok &= bool(cond); print(("PASS " if cond else "FAIL ") + name, "|", detail, flush=True)
        if not cond: self.fails.append(name)
    def start(self):
        self.pg.click("#asioStart"); self.pg.wait_for_function("asio.state.running", timeout=8000); self.w(150)
    def stop(self):
        self.pg.click("#asioStop"); self.pg.wait_for_function("!asio.state.running", timeout=8000); self.w(250); return load()
    def done(self, title):
        for e in self.errs: print("   ", e[:300])
        self.check("no page errors / console errors", not self.errs, "%d" % len(self.errs))
        print(title, "ALL PASS (%d checks)" % self.n if self.ok else "HAS FAILURES: " + "; ".join(self.fails)); self.b.close(); self.p.stop(); sys.exit(0 if self.ok else 1)
