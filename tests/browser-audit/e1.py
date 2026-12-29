import json, time, os, sys
from jlib import J
j = J(port=8915, wait=60)
j.wait(lambda: j.st()["ready"], 60)
out = {}
t0 = time.time()
j("add", files=["/tmp/ba/music"])            # a whole folder
# wait until the adding has stopped: library size stable for 6 s and log has no "Декодирование" pending
last = -1; stable = 0
while stable < 12 and time.time() - t0 < 400:
    n = j.st()["lib"]; stable = stable + 1 if n == last else 0; last = n; time.sleep(0.5)
out["addSeconds"] = round(time.time() - t0 - 6, 1)
L = j("lib")
out["cols"] = L["cols"]; out["row0"] = L["row0"]
out["tracks"] = [dict(name=t["name"], file=os.path.basename(t["path"]), bpm=t["bpm"], key=t["keyText"], lufs=t["loudText"], dur=round(t["dur"],1), tags=t["tags"], peaks=t["peaks"], an=t["an"]) for t in L["lib"]]
out["log1"] = j.st(log=60)["log"]
n1 = len(L["lib"])
# duplicates: the same path again; the same content under another path
j("add", files=["/tmp/ba/music/tagged.mp3"]); time.sleep(2); n2 = j.st()["lib"]
j("add", files=["/tmp/ba/dup/tagged-copy.mp3"]); j.wait(lambda: j.st()["lib"] > n2, 20); time.sleep(1); n3 = j.st()["lib"]
out["dup"] = dict(before=n1, samePathAgain=n2, sameContentOtherPath=n3)
# search
def q(s):
    j("query", q=s); time.sleep(0.3); return j("pl")["shown"]
out["search"] = {s: q(s) for s in ["tagged", "TAGGED", "кириллица", "126", "techno", "flac", "8A", "am", "Test Artist", "album"]}
j("query", q="")
# playlists
names = [t["name"] for t in j("lib")["lib"]]
j("pl", do="create", name="Сет 1"); j("pl", do="add", name="Сет 1", tracks=[0, 1, 2, 3, 4])
j("pl", do="create", name="Сет 1")            # the same name again
j("pl", do="move", name="Сет 1", tracks=[0], dir=1)
j("pl", do="rename", name="Сет 1 2", to="Второй")
j("pl", do="add", name="Второй", tracks=[2, 2, 5])
P = j("pl"); out["playlists"] = P["lists"]; out["names"] = names
j("flush")
out["libraryJsonBytes"] = os.path.getsize("/tmp/ba/cfg/library.json")
json.dump(out, open("/tmp/ba/e1.json", "w"), ensure_ascii=False, indent=1)
print("done", n1, n2, n3, out["addSeconds"])
