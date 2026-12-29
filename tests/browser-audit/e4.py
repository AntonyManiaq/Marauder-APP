import json, time, os, subprocess
from jlib import J
t0=float(os.environ["T0"])
j = J(port=8915, wait=240); j.wait(lambda: j.st()["ready"], 240, 0.2)
r={"startSec":round(time.time()-t0,1)}
st=j.st(log=40); r["tracks"]=st["lib"]; r["log"]=[l for l in st["log"] if "(!)" in l or "Библиотека" in l]
def step(key, c, **kw):
    t=time.time()
    try: j(c, **kw); r[key]=round((time.time()-t)*1000)
    except Exception as e: r[key]="ERR "+str(e)[-60:]
j("perf")
for i,s in enumerate(["t","title 12",""]): step(f"query{i}Ms","query",q=s)
time.sleep(0.5); r["lagTypingMs"]=round(j("perf")["lagMaxMs"])
step("plCreateMs","pl",do="create",name="NEW-PLAYLIST"); time.sleep(4); r["lagAfterChangeMs"]=round(j("perf")["lagMaxMs"])
step("flushMs","flush")
try:
    pid=subprocess.check_output(["pgrep","-f","djm.Main --port 8815"]).decode().split()[0]
    r["javaRssMB"]=int([l for l in open(f"/proc/{pid}/status") if l.startswith("VmRSS")][0].split()[1])//1024
except Exception as e: r["javaRssMB"]=str(e)
print(json.dumps(r, ensure_ascii=False))
