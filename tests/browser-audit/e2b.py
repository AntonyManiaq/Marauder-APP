import json, time, os
from jlib import J
j = J(port=8915, wait=60); j.wait(lambda: j.st()["ready"], 60)
st=j.st(log=5); print("start log:", st["log"][-2:])
L=j("lib"); lib=L["lib"]; idx={os.path.basename(t["path"]):i for i,t in enumerate(lib)}
print("after restart: tracks", len(lib), "live", sum(t["live"] for t in lib), "missing", [os.path.basename(t["path"]) for t in lib if t["missing"]], "stale", [os.path.basename(t["path"]) for t in lib if t["stale"]])
print("engine analysed after restart:", j("eng"))
P=j("pl", do="show", name="Тест"); print("playlist after restart:", P["lists"], "| shown:", P["shown"])
j("pl", do="show", name="")
# missing track -> deck
j("load", deck="A", i=idx["sweep.ogg"]); time.sleep(1.5); print("load missing:", j.st(log=3)["log"][-1])
# moved file added from the new place
n0=j.st()["lib"]; j("add", files=["/tmp/ba/moved/tagged.flac"], deck="B"); j.wait(lambda: j.st()["lib"]>n0, 20); time.sleep(1)
lib=j("lib")["lib"]; print("after adding the moved file:", len(lib), [ (os.path.dirname(t["path"]).split('/')[-1], t["missing"]) for t in lib if t["path"].endswith("tagged.flac")])
print("playlist now:", [ (n) for n in j("pl")["lists"]])
print("engine analysed:", j("eng")["analysed"])
# replaced file (other content, same path) -> stale -> analysed again on load
j("load", deck="A", i=idx["kick126.wav"]); time.sleep(4); t=j("lib")["lib"][idx["kick126.wav"]]; print("replaced file after load:", t["name"], t["bpm"], t["keyText"], t["stale"], "| analysed:", j("eng")["analysed"])
# hot cue / memory cue: set on deck A, load another track and come back
j("seek", deck="A", t=5.0); j("fire", key="hotAA"); j("fire", key="memoryA"); time.sleep(0.3)
a=j.st()["A"]; print("deck A keys:", [k for k in a.keys()]); 
hk=[k for k in a if 'hot' in k.lower() or 'mem' in k.lower() or k=='cue']; print("before:", {k:a[k] for k in hk})
j("load", deck="A", i=idx["key-Am.wav"]); time.sleep(3); j("load", deck="A", i=idx["kick126.wav"]); time.sleep(3)
a=j.st()["A"]; print("after reload:", {k:a[k] for k in hk})
j("flush")
