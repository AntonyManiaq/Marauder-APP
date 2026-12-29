"""Network side of the engine without the Java window: remote-control relay (PIN, lock-out, origin check, discovery),
RTP-MIDI session + payload, mDNS answer. Starts its own engine on port 8841."""
import json, os, socket, struct, subprocess, sys, time, urllib.request
import websocket

BIN = os.environ.get("DJM_BIN", os.path.expanduser("~/.cache/rs/target-12.5/debug/djm800"))
P, RP, MP = 8841, 8851, 5104
ok = bad = 0
def check(name, cond, info=""):
    global ok, bad
    if cond: ok += 1; print(f"  ok   {name}")
    else: bad += 1; print(f"  FAIL {name}  {info}")
    return cond

os.makedirs("/tmp/nt", exist_ok=True)
eng = subprocess.Popen([BIN, "--no-ui", "--null", "--port", str(P), "--rec-dir", "/tmp/nt/rec", "--data-dir", "/tmp/nt"], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
try:
    panel = None
    for _ in range(50):
        try: panel = websocket.create_connection(f"ws://127.0.0.1:{P}/ws", timeout=5, origin=f"http://127.0.0.1:{P}"); break
        except OSError: time.sleep(0.1)
    def pget(want, t=4.0):
        """next message of the control surface for which want(m) is true (meters are skipped)"""
        end = time.time() + t
        while time.time() < end:
            panel.settimeout(max(0.05, end - time.time()))
            try: m = json.loads(panel.recv())
            except (websocket.WebSocketTimeoutException, socket.timeout): break
            if m.get("t") != "m" and want(m): return m
        return None
    hello = pget(lambda m: m["t"] == "hello")
    check("hello tells that nothing is open on the network", hello and hello["net"]["remote"]["on"] is False and hello["net"]["rtp"]["on"] is False, hello and hello.get("net"))
    def refused(port):
        try: socket.create_connection(("127.0.0.1", port), timeout=1).close(); return False
        except OSError: return True
    check("remote port is closed before it is switched on", refused(RP))

    panel.send(json.dumps({"t": "net", "remote": {"on": True, "port": RP, "pin": "12"}}))
    st = pget(lambda m: m["t"] == "net" and m["remote"]["err"])
    check("a PIN shorter than 4 signs is refused", st and not st["remote"]["on"] and "PIN" in st["remote"]["err"], st)
    panel.send(json.dumps({"t": "net", "remote": {"on": True, "port": RP, "pin": "4321"}, "rtp": {"on": True, "port": MP, "name": "DJM Test"}}))
    st = pget(lambda m: m["t"] == "net" and m["remote"]["on"] and m["rtp"]["on"])
    check("remote and RTP-MIDI switched on", st and st["remote"]["on"] and st["remote"]["port"] == RP and st["rtp"]["on"] and st["rtp"]["port"] == MP and st["rtp"]["name"] == "DJM Test", st)

    page = urllib.request.urlopen(f"http://127.0.0.1:{RP}/", timeout=5)
    body = page.read()
    check("remote page is served", page.status == 200 and b"<html" in body.lower() or b"<!doctype" in body.lower(), body[:80])
    try: urllib.request.urlopen(f"http://127.0.0.1:{RP}/track", timeout=5); code = 200
    except urllib.error.HTTPError as e: code = e.code
    check("nothing else is served on the remote port", code == 404, code)
    # the engine port itself still refuses other hosts
    try: urllib.request.urlopen(urllib.request.Request(f"http://127.0.0.1:{P}/", headers={"Host": f"192.168.1.5:{P}"}), timeout=5); code = 200
    except urllib.error.HTTPError as e: code = e.code
    check("engine port answers only as 127.0.0.1", code == 403, code)

    def remote(pin, origin=None):
        ws = websocket.create_connection(f"ws://127.0.0.1:{RP}/ws", timeout=5, origin=origin or f"http://127.0.0.1:{RP}")
        ws.send(json.dumps({"pin": pin}))
        return ws, json.loads(ws.recv())
    try: remote("4321", origin="http://evil.example"); foreign = True
    except Exception: foreign = False
    check("a page of another site cannot open the socket", not foreign)
    ws, a = remote("0000")
    check("wrong PIN is refused", a["t"] == "auth" and a["ok"] is False and a["code"] == "pin", a)
    r1, a = remote("4321")
    check("right PIN is accepted", a["ok"] is True and a["id"] >= 1 and a["version"], a)
    rid = a["id"]
    j = pget(lambda m: m["t"] == "rj")
    check("control surface is told about the remote", j and j["id"] == rid and j["addr"] == "127.0.0.1", j)
    r1.send(json.dumps({"p": "d", "x": 1.5}))
    c = pget(lambda m: m["t"] == "rc")
    check("remote -> control surface", c and c["id"] == rid and c["m"] == {"p": "d", "x": 1.5}, c)
    r1.send("not json"); r1.send("[1,2]"); r1.send(json.dumps({"n": 2}))
    c = pget(lambda m: m["t"] == "rc")
    check("only JSON objects are passed on", c and c["m"] == {"n": 2}, c)
    panel.send(f'>{rid} {{"t":"f","q":1}}')
    r1.settimeout(3); m = json.loads(r1.recv())
    check("control surface -> one remote", m == {"t": "f", "q": 1}, m)
    r2, a2 = remote("4321")
    pget(lambda m: m["t"] == "rj")
    panel.send('>0 {"t":"all"}'); panel.send(f'>{a2["id"]} {{"t":"two"}}')
    r2.settimeout(3)
    got1 = json.loads(r1.recv()); got2 = [json.loads(r2.recv()), json.loads(r2.recv())]
    check("broadcast and addressed messages", got1 == {"t": "all"} and got2 == [{"t": "all"}, {"t": "two"}], (got1, got2))
    big = "x" * 300000
    panel.send(f'>{rid} ' + json.dumps({"t": "img", "d": big}))
    m = json.loads(r1.recv())
    check("a 300 KB message arrives whole", m["d"] == big)
    st = None
    panel.send(json.dumps({"t": "net"}))
    st = pget(lambda m: m["t"] == "net" and len(m["remote"]["clients"]) == 2)
    check("status lists both remotes", st is not None)
    r2.close()
    l = pget(lambda m: m["t"] == "rl")
    check("control surface is told when a remote leaves", l and l["id"] == a2["id"], l)
    extra = [remote("4321") for _ in range(3)]
    over, a5 = remote("4321")
    check("a fifth remote is refused", all(x[1]["ok"] for x in extra) and a5["ok"] is False and a5["code"] == "full", a5)
    for x in extra: x[0].close()

    u = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); u.settimeout(2)
    u.sendto(b"DJM800?", ("127.0.0.1", RP))
    d = json.loads(u.recvfrom(500)[0])
    check("discovery answer on UDP", d["port"] == RP and d["djm800"] == hello["version"] and d["name"], d)

    # ---- RTP-MIDI: this test plays the session initiator (what an iPad or rtpMIDI does)
    ctl = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); ctl.settimeout(2); ctl.bind(("127.0.0.1", 0))
    dat = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); dat.settimeout(2); dat.bind(("127.0.0.1", 0))
    SSRC, TOKEN = 0x11223344, 0xA1B2C3D4
    inv = b"\xff\xffIN" + struct.pack(">III", 2, TOKEN, SSRC) + "Тест iPad".encode() + b"\0"
    ctl.sendto(inv, ("127.0.0.1", MP)); r = ctl.recvfrom(200)[0]
    their = struct.unpack(">I", r[12:16])[0]
    check("invitation on the control port is accepted", r[:4] == b"\xff\xffOK" and struct.unpack(">II", r[4:12]) == (2, TOKEN) and r[16:].rstrip(b"\0") == b"DJM Test", r)
    dat.sendto(inv, ("127.0.0.1", MP + 1)); r = dat.recvfrom(200)[0]
    check("invitation on the data port is accepted", r[:4] == b"\xff\xffOK" and struct.unpack(">I", r[12:16])[0] == their, r)
    st = pget(lambda m: m["t"] == "net" and m["rtp"]["peers"])
    check("control surface sees the session", st and st["rtp"]["peers"][0]["name"] == "Тест iPad", st and st["rtp"])
    dat.sendto(b"\xff\xffCK" + struct.pack(">IB3xQQQ", SSRC, 0, 123456, 0, 0), ("127.0.0.1", MP + 1)); r = dat.recvfrom(200)[0]
    ssrc, cnt, t1, t2, t3 = struct.unpack(">IB3xQQQ", r[4:36])
    check("clock synchronisation is answered", r[:4] == b"\xff\xffCK" and ssrc == their and cnt == 1 and t1 == 123456 and t2 > 0, (cnt, t1, t2))
    def rtp(seq, midi, flags=0):
        return struct.pack(">BBHII", 0x80, 0x61, seq, 1000 + seq, SSRC) + bytes([flags | len(midi)]) + midi
    dat.sendto(rtp(10, bytes([0x90, 60, 100, 0x00, 0xB1, 7, 99, 0x05, 8, 42])), ("127.0.0.1", MP + 1))
    m = pget(lambda m: m["t"] == "midi")
    check("MIDI messages reach the control surface", m and m["l"] == [[0x90, 60, 100], [0xB1, 7, 99], [0xB1, 8, 42]] and m["src"] == "RTP-MIDI · Тест iPad", m)
    dat.sendto(rtp(10, bytes([0x90, 61, 100])), ("127.0.0.1", MP + 1))            # repeated packet
    dat.sendto(rtp(11, bytes([0x80, 60, 0]) + b"\x99\x88\x77", flags=0x40), ("127.0.0.1", MP + 1))   # with a journal after the list
    m = pget(lambda m: m["t"] == "midi")
    check("repeated packet dropped, journal ignored", m and m["l"] == [[0x80, 60, 0]], m)
    other = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    other.sendto(struct.pack(">BBHII", 0x80, 0x61, 1, 1, 0x99999999) + bytes([3, 0x90, 1, 1]), ("127.0.0.1", MP + 1))
    check("packets without a session are ignored", pget(lambda m: m["t"] == "midi", 0.5) is None)
    try:
        r = ctl.recvfrom(200)[0]
        check("receiver feedback is sent", r[:4] == b"\xff\xffRS" and struct.unpack(">IH", r[4:10]) == (their, 11), r)
    except socket.timeout: check("receiver feedback is sent", False, "nothing in 2 s")
    ctl.sendto(b"\xff\xffBY" + struct.pack(">III", 2, TOKEN, SSRC), ("127.0.0.1", MP))
    st = pget(lambda m: m["t"] == "net" and not m["rtp"]["peers"])
    check("end of session removes the peer", st is not None)

    # ---- mDNS: a one-shot question straight to the responder
    time.sleep(0.3); panel.send(json.dumps({"t": "net", "x": 1})); st = pget(lambda m: m["t"] == "net" and not m["rtp"]["peers"])
    if st["rtp"]["mdns"]:
        q = b"\x55\x66\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00" + b"".join(bytes([len(x)]) + x for x in [b"_apple-midi", b"_udp", b"local"]) + b"\x00\x00\x0c\x00\x01"
        u.sendto(q, ("127.0.0.1", 5353))
        try:
            r = u.recvfrom(1500)[0]
            check("mDNS answers with the session name and port", r[:2] == b"\x55\x66" and b"DJM Test" in r and struct.pack(">H", MP) in r, r)
        except socket.timeout: check("mDNS answers with the session name and port", False, "nothing in 2 s")
    else:
        print("  --   mDNS could not be opened here (port 5353): not checked")

    # ---- lock-out and shutdown
    for _ in range(5):
        w, a = remote("9999"); w.close()
    w, a = remote("4321")
    check("five wrong PINs lock the address", a["ok"] is False and a["code"] == "locked", a)
    panel.send(json.dumps({"t": "net", "remote": {"on": True, "port": RP, "pin": "777777"}}))
    try: r1.settimeout(2); kicked = r1.recv() == ""
    except Exception: kicked = True
    check("a new PIN disconnects the remotes", kicked)
    w, a = remote("777777")
    check("a new PIN clears the lock", a["ok"] is True, a)
    panel.send(json.dumps({"t": "net", "remote": {"on": False}, "rtp": {"on": False}}))
    st = pget(lambda m: m["t"] == "net" and not m["remote"]["on"])
    time.sleep(0.4)
    check("switched off: ports closed", st and not st["remote"]["on"] and not st["rtp"]["on"] and refused(RP), st)
    panel.send(json.dumps({"t": "net", "remote": {"on": True, "port": RP, "pin": "777777"}}))
    pget(lambda m: m["t"] == "net" and m["remote"]["on"])
    check("switched on again", not refused(RP))
    panel.close(); time.sleep(0.6)
    check("control surface gone: nothing stays open on the network", refused(RP))
finally:
    eng.terminate()
print(f"== {ok} passed, {bad} failed")
sys.exit(1 if bad else 0)
