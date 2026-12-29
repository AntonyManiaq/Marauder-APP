# 12.4, not part of all.sh: many long tracks in the Java window - the memory of the engine must stay bounded.
#   bash tests/jrun.sh soak_memory.py      (SOAK_DIR = folder with long tracks, SOAK_MB = budget, default 512)
import sys, os, time, subprocess; sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from jlib import *
j = J(); check = j.check; w = j.w
assert j.wait(lambda: j.st()["ready"], 30)
DIR = os.environ.get("SOAK_DIR", os.path.expanduser("~/.cache/media-long/many")); MB = int(os.environ.get("SOAK_MB", "512"))
files = sorted(os.listdir(DIR)); n = len(files)
def rss():
    out = subprocess.run("ps -C djm800 -o rss=", shell=True, capture_output=True, text=True).stdout.split()
    return max(int(x) for x in out) / 1024 if out else 0
j("budget", mb=MB); r0 = rss(); peak = 0; t0 = time.time(); j("add", files=[DIR]); log = []
while True:
    k = len(j("lib")["lib"]); r = rss(); peak = max(peak, r)
    if not log or log[-1][0] != k: log.append((k, round(r)))
    if k >= n or time.time() - t0 > 600: break
    time.sleep(0.25)
w(1000); L = j("lib"); e = j("eng"); r1 = rss(); dur = sum(t["dur"] for t in L["lib"]) / 60
print("   tracks in library: engine memory, MB:", " ".join("%d:%d" % x for x in log))
check("%d tracks (%.0f minutes of music, %.0f MB if all were kept decoded) are in the library" % (n, dur, sum(t["mb"] for t in L["lib"])), len(L["lib"]) == n, str(len(L["lib"])))
check("decoded sound within the budget of %d MB" % MB, L["liveMb"] <= MB and e["trackMb"] <= MB + 1, "window %.0f, engine %.0f MB in %s tracks" % (L["liveMb"], e["trackMb"], e["tracks"]))
check("memory of the engine process stays bounded (budget + one track being decoded)", peak < MB + 450, "start %.0f MB, peak %.0f MB, end %.0f MB" % (r0, peak, r1))
# a set: every track through the decks, alternating, each played for a moment
j("ctl", key="fader1", v=1); bad = ""; pk2 = 0; t0 = time.time()
for i in range(n):
    d = "AB"[i % 2]; j("load", deck=d, i=i)
    if not j.wait(lambda: j.st()[d]["name"] == L["lib"][i]["name"], 60): bad += " no load %d;" % i; continue
    if i == 0: j("click", key="playA")
    pk2 = max(pk2, rss())
e = j("eng"); s = j.st()
check("all %d tracks loaded one after another into the decks (%.0f s)" % (n, time.time() - t0), bad == "", bad)
check("memory still bounded after the whole set, no audio fault", pk2 < MB + 450 and e["faults"] == 0 and e["trackMb"] <= MB + 1, "peak %.0f MB, engine holds %.0f MB, faults %s, xruns %s" % (pk2, e["trackMb"], e["faults"], e["xr"]))
sys.exit(0 if j.done() else 1)
