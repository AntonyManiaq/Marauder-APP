import json, time, os
from jlib import J
j = J(port=8915, wait=60); j.wait(lambda: j.st()["ready"], 60)
j("add", files=["/tmp/ba/music"])
last=-1; stable=0; t0=time.time()
while stable < 10 and time.time()-t0 < 300:
    n=j.st()["lib"]; stable = stable+1 if n==last else 0; last=n; time.sleep(0.5)
L=j("lib")["lib"]; idx={os.path.basename(t["path"]):i for i,t in enumerate(L)}
print("tracks", len(L), "cyr:", [t["name"] for t in L if "рилл" in t["path"]])
keys=[k for k in j("targets")["keys"] if any(s in k.lower() for s in ("hot","mem","cue"))]; print("targets:", keys[:40])
j("pl", do="create", name="Тест"); j("pl", do="add", name="Тест", tracks=[idx["tagged.flac"], idx["sweep.ogg"], idx["tagged.mp3"], idx["kick126.wav"], idx["key-Am.wav"]])
print("playlist:", j("pl")["lists"])
print("analysed so far:", j("eng"))
j("flush")
