import json, os, sys, random
N=int(sys.argv[1]); random.seed(1)
d="/tmp/ba/big"; os.makedirs(d, exist_ok=True)
src="/tmp/ba/music/mono16.wav"; st=os.stat(src)
genres=["House","Techno","Drum & Bass","Trance","Hip-Hop","Disco","Ambient","Dubstep"]
tr=[]
for i in range(N):
    p=f"{d}/track{i:06d}.wav"
    if not os.path.exists(p): os.link(src,p)
    s=os.stat(p)
    cam=f"{random.randint(1,12)}{random.choice('AB')}"
    tr.append({"path":p,"size":s.st_size,"mtime":int(s.st_mtime*1000),"name":f"Artist {i%997} — Title {i}","bpm":round(random.uniform(80,175),1),"dur":random.randint(120,480),
      "sr":44100,"ch":2,"cue":0.1,"peaks":[random.randint(0,1000) for _ in range(560)],"an":2,"key":"Am","cam":cam,"keyConf":0.4,"lufs":round(random.uniform(-16,-6),1),"peakDb":-0.3,
      "tags":{"title":f"Title {i}","artist":f"Artist {i%997}","album":f"Album {i%2000}","genre":random.choice(genres),"year":"2020"}})
pl=[{"name":f"PL {k}","tracks":[t["path"] for t in random.sample(tr,min(200,N))]} for k in range(20)]
os.makedirs("/tmp/ba/cfg",exist_ok=True)
json.dump({"v":1,"tracks":tr,"playlists":pl,"view":""},open("/tmp/ba/cfg/library.json","w"),ensure_ascii=False,separators=(",",":"))
json.dump({},open("/tmp/ba/cfg/settings.json","w"))
print(N, os.path.getsize("/tmp/ba/cfg/library.json")//1024, "KB")
