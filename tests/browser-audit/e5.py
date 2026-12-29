import json, time, os
from jlib import J
j = J(port=8915, wait=60); j.wait(lambda: j.st()["ready"], 60)
j("perf"); t0=time.time(); j("add", files=["/tmp/ba/imp"])
j.wait(lambda: j.st()["lib"]>=12, 300, 0.1); t=time.time()-t0
L=j("lib")["lib"]; dur=sum(x["dur"] for x in L)
p=j("perf"); e=j("eng")
print(json.dumps({"files":len(L),"audioMin":round(dur/60,1),"importSec":round(t,1),"audioSecPerSec":round(dur/t),"edtLagMaxMs":round(p["lagMaxMs"]),"engineTrackMb":round(e["trackMb"]),"liveInEngine":sum(x["live"] for x in L)}))
# second add of the same folder: nothing is analysed again
a0=j("eng")["analysed"]; t0=time.time(); j("add", files=["/tmp/ba/imp"]); time.sleep(2); print("re-add: analysed delta", j("eng")["analysed"]-a0, "tracks", j.st()["lib"])
# removing a track that is in a playlist
j("pl", do="create", name="P"); j("pl", do="add", name="P", tracks=[0,1,2]); j("pl", do="show", name="")
j("pl", rows=[1], press="del"); time.sleep(0.5); print("after removing track 1 from library:", j.st()["lib"], [len(p["tracks"]) for p in j("pl")["lists"]])
