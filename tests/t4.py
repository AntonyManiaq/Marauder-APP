# part 4: the program as it ships (panel compiled into the binary): engine lost and found again, HTTP guards
from lib import *
import subprocess, urllib.request, urllib.error, socket
PORT = 8830; URLX = "http://127.0.0.1:%d/" % PORT
os.environ["FAKEPA_DIR"] = "/tmp/fk/out"
def engine(): return subprocess.Popen(["/tmp/fk/djm800", "--no-ui", "--keep", "--port", str(PORT), "--rec-dir", "/tmp/fk/rec"], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, cwd="/tmp/fk")
def wait_port(up=True):
    for _ in range(100):
        s = socket.socket(); r = s.connect_ex(("127.0.0.1", PORT)); s.close()
        if (r == 0) == up: return True
        time.sleep(0.1)
    return False
e = engine(); assert wait_port()
import lib; lib.URL = URLX
t = T(); ev = t.ev; w = t.w; pg = t.pg; check = t.check
check("the panel is served from inside the program", "v11" in pg.title() and __import__("re").fullmatch(r"\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?", ev("EN.hello.version")) is not None, pg.title()[:60])
pg.click("#demoTop"); pg.wait_for_function("A.buffer&&B.buffer", timeout=20000)
if not ev("asio.state.running"): t.start()
ev("play(A)"); w(800)
def get(path, headers={}, method="GET"):
    try:
        r = urllib.request.urlopen(urllib.request.Request(URLX + path, headers=headers, method=method), timeout=5); return r.status, r.read()
    except urllib.error.HTTPError as x: return x.code, x.read()
c1 = get("", {"Origin": "http://evil.example"})[0]; c2 = get("rec/..%2F..%2F..%2Fetc%2Fpasswd")[0]; c3 = get("rec/../../etc/passwd")[0]; c4 = get("nothing")[0]
c5 = get("track?name=x.wav", {"Origin": "http://evil.example", "Content-Type": "application/octet-stream"}, "POST")[0]
check("foreign web pages cannot use the engine (403), no path escapes from the recordings folder, unknown path 404", c1 == 403 and c5 == 403 and c2 in (400, 403, 404) and c3 in (400, 403, 404) and c4 == 404, str([c1, c5, c2, c3, c4]))
c6 = get("", {"Host": "evil.example:%d" % PORT})[0]; check("a host name pointed at 127.0.0.1 is refused as well", c6 == 403, str(c6))
ls = [l for l in subprocess.run(["ss", "-ltnp"], capture_output=True, text=True).stdout.split("\n") if "djm800" in l]
check("the program listens on 127.0.0.1 only, not on the network", any("127.0.0.1:%d" % PORT in l for l in ls) and all(l.split()[3].startswith("127.0.0.1:") for l in ls), " / ".join(" ".join(l.split()[3:4]) for l in ls))
# the engine dies
e.kill(); e.wait(); w(1500)
txt = ev("(document.getElementById('enBanner')||{}).innerText||''"); check("engine gone: the panel says so in a banner", "Связь со звуковым движком потеряна" in txt and not ev("EN.open"), txt[:120])
e = engine(); assert wait_port(); pg.wait_for_function("typeof EN!=='undefined' && EN.open && typeof asio!=='undefined' && asio.got && asio.state.running", timeout=20000); w(500)
check("engine back: the panel reloads, reconnects and starts the output again by itself", ev("asio.state.running") and ev("library.length") == 0, pg.inner_text("#asioStatus")[:90])
pg.click(".tab[data-tab=devices]"); pg.click("#asioStop"); w(500)
t.errs = [x for x in t.errs if "WebSocket" not in x and "ERR_CONNECTION_REFUSED" not in x]   # expected while the engine is down
e.terminate()
try: out = e.communicate(timeout=5)[0].decode("utf-8", "replace")
except Exception: e.kill(); out = ""
print("  engine console:", out.strip().replace("\n", " | ")[:300])
t.done("PART 4")
