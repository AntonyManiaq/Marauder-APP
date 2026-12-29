//! Network side of the engine. Nothing here listens until the control surface asks for it (message "net").
//!
//!  * Remote control: a second HTTP + WebSocket listener on the local network. It serves the remote page (ui/remote.html)
//!    and relays messages between the remotes (phones, tablets) and the control surface that is connected on 127.0.0.1.
//!    The engine does not interpret these messages; the control surface draws the console for the remote and receives the
//!    touches. A remote has to send the PIN first; five wrong PINs from one address block that address for a minute.
//!    The same port answers the UDP question "DJM800?" so that the Android app finds the computer without an address.
//!  * RTP-MIDI (AppleMIDI session protocol + RFC 6295 payload): the engine answers session invitations of any network MIDI
//!    source (iPad, "Network" in Audio MIDI Setup on a Mac, rtpMIDI on Windows) on two UDP ports (control: port, data:
//!    port + 1) and hands the channel messages to the control surface, which maps them like the messages of a USB controller.
//!    The recovery journal is not used: a lost packet is a lost message.
//!  * mDNS: announces the RTP-MIDI session as _apple-midi._udp so that it shows up in the session lists by itself.

use serde_json::{json, Value};
use std::collections::{HashMap, VecDeque};
use std::hash::{BuildHasher, Hasher};
use std::io::{Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tungstenite::Message;

const REMOTE_HTML: &str = include_str!("../ui/remote.html");
pub const MAX_REMOTES: usize = 4;
const MAX_PEERS: usize = 16;
const QUEUE_LIMIT: usize = 24 << 20;

pub struct RemoteQ {
    q: Mutex<VecDeque<String>>,
    bytes: AtomicUsize,
    addr: String,
    closed: AtomicBool,
}

struct Peer {
    name: String,
    ctl: Option<SocketAddr>,
    data: Option<SocketAddr>,
    last: Instant,
    seq: u16,
    got: bool,
    acked: u16,
    msgs: u64,
}

struct RemoteRun {
    port: u16,
    stop: Arc<AtomicBool>,
    udp: bool,
}
struct RtpRun {
    port: u16,
    name: String,
    want_mdns: bool,
    stop: Arc<AtomicBool>,
    mdns: Arc<AtomicBool>,
}

pub struct Net {
    to_panel: Mutex<Vec<String>>,
    remotes: Mutex<HashMap<u64, Arc<RemoteQ>>>,
    next_id: AtomicU64,
    pin: Mutex<String>,
    fails: Mutex<HashMap<IpAddr, (u32, Instant)>>,
    remote_run: Mutex<Option<RemoteRun>>,
    remote_err: Mutex<String>,
    rtp_run: Mutex<Option<RtpRun>>,
    rtp_err: Mutex<String>,
    peers: Mutex<HashMap<u32, Peer>>,
    ssrc: u32,
    t0: Instant,
    /// set by the Android wrapper: the listeners stay when the control surface reconnects
    pub keep: AtomicBool,
    pub version: &'static str,
}

fn random() -> u64 {
    let mut h = std::collections::hash_map::RandomState::new().build_hasher();
    h.write_u128(std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0));
    h.write_u32(std::process::id());
    h.finish()
}

/// Name of the computer (shown on the remote and used as the default RTP-MIDI session name).
pub fn host_name() -> String {
    let mut n = std::env::var("COMPUTERNAME").or_else(|_| std::env::var("HOSTNAME")).unwrap_or_default();
    if n.trim().is_empty() && cfg!(unix) && !cfg!(target_os = "android") {
        if let Ok(o) = std::process::Command::new("hostname").output() {
            n = String::from_utf8_lossy(&o.stdout).trim().to_string();
        }
    }
    let n = n.split('.').next().unwrap_or("").trim().to_string();
    if n.is_empty() {
        if cfg!(target_os = "android") { "Android".into() } else { "DJM800".into() }
    } else {
        n
    }
}

/// Address of this computer on the route to `to` (no packet is sent).
fn local_ip_for(to: Ipv4Addr) -> Option<Ipv4Addr> {
    let s = UdpSocket::bind(("0.0.0.0", 0)).ok()?;
    s.connect((to, 9)).ok()?;
    match s.local_addr().ok()?.ip() {
        IpAddr::V4(a) if !a.is_unspecified() => Some(a),
        _ => None,
    }
}
pub fn primary_ip() -> Option<Ipv4Addr> {
    local_ip_for(Ipv4Addr::new(224, 0, 0, 251)).filter(|a| !a.is_loopback()).or_else(|| local_ip_for(Ipv4Addr::new(192, 0, 2, 1))).filter(|a| !a.is_loopback())
}

fn respond(s: &mut TcpStream, code: &str, ctype: &str, body: &[u8]) {
    let head = format!("HTTP/1.1 {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n", code, ctype, body.len());
    let _ = s.write_all(head.as_bytes());
    let _ = s.write_all(body);
    let _ = s.flush();
}

impl Net {
    pub fn new(version: &'static str) -> Arc<Net> {
        Arc::new(Net {
            to_panel: Mutex::new(Vec::new()),
            remotes: Mutex::new(HashMap::new()),
            next_id: AtomicU64::new(0),
            pin: Mutex::new(String::new()),
            fails: Mutex::new(HashMap::new()),
            remote_run: Mutex::new(None),
            remote_err: Mutex::new(String::new()),
            rtp_run: Mutex::new(None),
            rtp_err: Mutex::new(String::new()),
            peers: Mutex::new(HashMap::new()),
            ssrc: (random() as u32) | 1,
            t0: Instant::now(),
            keep: AtomicBool::new(false),
            version,
        })
    }

    /* ---------------------------------------------------------------- link to the control surface */

    fn push_panel(&self, s: String) {
        let mut q = self.to_panel.lock().unwrap();
        if q.len() < 4096 {
            q.push(s);
        }
    }
    /// Messages for the control surface (JSON texts), collected since the last call.
    pub fn take_panel(&self) -> Vec<String> {
        let mut q = self.to_panel.lock().unwrap();
        if q.is_empty() {
            Vec::new()
        } else {
            std::mem::take(&mut *q)
        }
    }
    /// The control surface sends a text to one remote (id) or to all of them (id 0).
    pub fn to_remote(&self, id: u64, text: &str) {
        let rs = self.remotes.lock().unwrap();
        for (k, r) in rs.iter() {
            if id != 0 && *k != id {
                continue;
            }
            if r.bytes.load(Ordering::Relaxed) + text.len() > QUEUE_LIMIT {
                r.closed.store(true, Ordering::SeqCst); // a remote that does not read: dropped, it reconnects by itself
                continue;
            }
            r.bytes.fetch_add(text.len(), Ordering::Relaxed);
            r.q.lock().unwrap().push_back(text.to_string());
        }
    }
    fn kick_all(&self) {
        for r in self.remotes.lock().unwrap().values() {
            r.closed.store(true, Ordering::SeqCst);
        }
    }
    /// A control surface connected: the remotes of the previous one reconnect and are announced to the new one.
    pub fn panel_changed(&self) {
        self.kick_all();
        self.to_panel.lock().unwrap().clear();
    }
    /// The control surface is gone: nothing may stay open on the network without it.
    pub fn panel_gone(&self) {
        self.kick_all();
        if !self.keep.load(Ordering::SeqCst) {
            self.remote_stop();
            self.rtp_stop();
        }
        self.to_panel.lock().unwrap().clear();
    }

    pub fn status(&self) -> Value {
        let rr = self.remote_run.lock().unwrap();
        let clients: Vec<Value> = self.remotes.lock().unwrap().iter().map(|(k, r)| json!({"id": k, "addr": r.addr})).collect();
        let tr = self.rtp_run.lock().unwrap();
        let mut peers: Vec<Value> = self.peers.lock().unwrap().values().filter(|p| p.data.is_some()).map(|p| json!({"name": p.name, "addr": p.data.map(|a| a.ip().to_string()).unwrap_or_default(), "msgs": p.msgs})).collect();
        peers.sort_by_key(|p| p["name"].as_str().unwrap_or("").to_string());
        json!({
            "t": "net",
            "host": host_name(),
            "ip": primary_ip().map(|a| a.to_string()),
            "remote": {"on": rr.is_some(), "port": rr.as_ref().map(|r| r.port), "discovery": rr.as_ref().map(|r| r.udp).unwrap_or(false), "err": *self.remote_err.lock().unwrap(), "clients": clients, "max": MAX_REMOTES},
            "rtp": {"on": tr.is_some(), "port": tr.as_ref().map(|r| r.port), "name": tr.as_ref().map(|r| r.name.clone()), "mdns": tr.as_ref().map(|r| r.mdns.load(Ordering::SeqCst)).unwrap_or(false), "err": *self.rtp_err.lock().unwrap(), "peers": peers},
        })
    }
    fn push_status(&self) {
        let s = self.status().to_string();
        self.push_panel(s);
    }

    /// {"remote": {"on", "port", "pin"}, "rtp": {"on", "port", "name", "mdns"}} - parts that are missing stay as they are.
    pub fn configure(self: &Arc<Self>, m: &Value) {
        if let Some(r) = m.get("remote") {
            let on = r.get("on").and_then(|v| v.as_bool()).unwrap_or(false);
            let port = r.get("port").and_then(|v| v.as_u64()).filter(|p| *p >= 1024 && *p <= 65535).unwrap_or(8850) as u16;
            if let Some(p) = r.get("pin").and_then(|v| v.as_str()) {
                let p: String = p.chars().filter(|c| c.is_ascii_alphanumeric()).take(16).collect();
                let mut cur = self.pin.lock().unwrap();
                if *cur != p {
                    *cur = p;
                    drop(cur);
                    self.kick_all();
                    self.fails.lock().unwrap().clear();
                }
            }
            let cur = self.remote_run.lock().unwrap().as_ref().map(|x| x.port);
            if cur != if on { Some(port) } else { None } {
                self.remote_stop();
                if on {
                    self.remote_start(port);
                }
            }
        }
        if let Some(r) = m.get("rtp") {
            let on = r.get("on").and_then(|v| v.as_bool()).unwrap_or(false);
            let port = r.get("port").and_then(|v| v.as_u64()).filter(|p| *p >= 1024 && *p <= 65534).unwrap_or(5004) as u16;
            let name: String = r.get("name").and_then(|v| v.as_str()).map(|s| s.trim().replace(['.', '\0'], " ")).filter(|s| !s.is_empty()).unwrap_or_else(|| format!("DJM800 {}", host_name()));
            let name: String = name.chars().take(40).collect();
            let mdns = r.get("mdns").and_then(|v| v.as_bool()).unwrap_or(true);
            let same = self.rtp_run.lock().unwrap().as_ref().map(|x| x.port == port && x.name == name && x.want_mdns == mdns).unwrap_or(false);
            if !(on && same) {
                self.rtp_stop();
                if on {
                    self.rtp_start(port, name, mdns);
                }
            }
        }
    }

    /* ---------------------------------------------------------------- remote control */

    fn remote_stop(&self) {
        if let Some(r) = self.remote_run.lock().unwrap().take() {
            r.stop.store(true, Ordering::SeqCst);
        }
        self.kick_all();
        self.remote_err.lock().unwrap().clear();
    }
    fn remote_start(self: &Arc<Self>, port: u16) {
        if self.pin.lock().unwrap().len() < 4 {
            *self.remote_err.lock().unwrap() = "задайте PIN не короче 4 знаков".into();
            return;
        }
        let l = match TcpListener::bind(("0.0.0.0", port)) {
            Ok(l) => l,
            Err(e) => {
                *self.remote_err.lock().unwrap() = format!("порт {} занят или запрещён: {}", port, e);
                return;
            }
        };
        let _ = l.set_nonblocking(true);
        let udp = UdpSocket::bind(("0.0.0.0", port)).ok();
        if let Some(u) = udp.as_ref() {
            let _ = u.set_nonblocking(true);
        }
        let stop = Arc::new(AtomicBool::new(false));
        *self.remote_run.lock().unwrap() = Some(RemoteRun { port, stop: stop.clone(), udp: udp.is_some() });
        self.remote_err.lock().unwrap().clear();
        let me = self.clone();
        let _ = std::thread::Builder::new().name("remote".into()).spawn(move || {
            let mut buf = [0u8; 256];
            let answer = json!({"djm800": me.version, "name": host_name(), "port": port}).to_string();
            while !stop.load(Ordering::SeqCst) {
                let mut idle = true;
                if let Ok((s, peer)) = l.accept() {
                    idle = false;
                    let (me2, stop2) = (me.clone(), stop.clone());
                    let _ = std::thread::Builder::new().name("remote-client".into()).spawn(move || me2.remote_conn(s, peer, stop2));
                }
                if let Some(u) = udp.as_ref() {
                    if let Ok((n, from)) = u.recv_from(&mut buf) {
                        idle = false;
                        if buf[..n].starts_with(b"DJM800?") {
                            let _ = u.send_to(answer.as_bytes(), from);
                        }
                    }
                }
                if idle {
                    std::thread::sleep(Duration::from_millis(15));
                }
            }
        });
    }

    fn locked(&self, ip: IpAddr) -> bool {
        let mut f = self.fails.lock().unwrap();
        f.retain(|_, v| v.1.elapsed() < Duration::from_secs(60));
        f.get(&ip).map(|v| v.0 >= 5).unwrap_or(false)
    }
    fn failed(&self, ip: IpAddr) {
        let mut f = self.fails.lock().unwrap();
        let e = f.entry(ip).or_insert((0, Instant::now()));
        e.0 += 1;
        e.1 = Instant::now();
    }

    fn remote_conn(self: Arc<Self>, mut stream: TcpStream, peer: SocketAddr, stop: Arc<AtomicBool>) {
        let _ = stream.set_nonblocking(false);
        let _ = stream.set_nodelay(true);
        let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
        let _ = stream.set_write_timeout(Some(Duration::from_secs(5)));
        let mut peek = vec![0u8; 8192];
        let t0 = Instant::now();
        let head_len;
        loop {
            let n = match stream.peek(&mut peek) {
                Ok(0) | Err(_) => return,
                Ok(n) => n,
            };
            if let Some(p) = peek[..n].windows(4).position(|w| w == b"\r\n\r\n") {
                head_len = p + 4;
                break;
            }
            if n == peek.len() || t0.elapsed() > Duration::from_secs(5) {
                return;
            }
            std::thread::sleep(Duration::from_millis(2));
        }
        let head = String::from_utf8_lossy(&peek[..head_len]).into_owned();
        let hdr = |name: &str| -> Option<String> {
            head.lines().skip(1).find_map(|l| {
                let i = l.find(':')?;
                if l[..i].eq_ignore_ascii_case(name) {
                    Some(l[i + 1..].trim().to_string())
                } else {
                    None
                }
            })
        };
        if head.to_ascii_lowercase().contains("upgrade: websocket") {
            // a page of another site opened in a browser of this network must not reach the engine: same origin only
            // (programs that are not browsers send no Origin)
            if let Some(o) = hdr("origin") {
                let host = hdr("host").unwrap_or_default();
                if host.is_empty() || o != format!("http://{}", host) {
                    let mut skip = vec![0u8; head_len];
                    let _ = stream.read_exact(&mut skip);
                    respond(&mut stream, "403 Forbidden", "text/plain", b"forbidden");
                    return;
                }
            }
            self.remote_ws(stream, peer, stop);
            return;
        }
        let mut skip = vec![0u8; head_len];
        if stream.read_exact(&mut skip).is_err() {
            return;
        }
        let req = head.lines().next().unwrap_or("");
        let mut parts = req.split_whitespace();
        let method = parts.next().unwrap_or("");
        let target = parts.next().unwrap_or("/");
        let path = target.split('?').next().unwrap_or("/");
        match (method, path) {
            ("GET", "/") | ("GET", "/index.html") | ("GET", "/remote") => {
                let disk = std::env::var("DJM800_REMOTE_HTML").ok().and_then(|p| std::fs::read(p).ok());
                respond(&mut stream, "200 OK", "text/html; charset=utf-8", disk.as_deref().unwrap_or(REMOTE_HTML.as_bytes()));
            }
            ("GET", "/info") => respond(&mut stream, "200 OK", "application/json", json!({"djm800": self.version, "name": host_name()}).to_string().as_bytes()),
            _ => respond(&mut stream, "404 Not Found", "text/plain", b"not found"),
        }
    }

    fn remote_ws(self: Arc<Self>, stream: TcpStream, peer: SocketAddr, stop: Arc<AtomicBool>) {
        let mut ws = match tungstenite::accept(stream) {
            Ok(w) => w,
            Err(_) => return,
        };
        let ip = peer.ip();
        let refuse = |ws: &mut tungstenite::WebSocket<TcpStream>, why: &str, code: &str| {
            let _ = ws.send(Message::Text(json!({"t": "auth", "ok": false, "why": why, "code": code}).to_string()));
            let _ = ws.close(None);
            let _ = ws.flush();
        };
        if self.locked(ip) {
            refuse(&mut ws, "слишком много неверных PIN — подождите минуту", "locked");
            return;
        }
        // the first message has to carry the PIN
        let first = loop {
            match ws.read() {
                Ok(Message::Text(s)) => break s,
                Ok(Message::Close(_)) | Err(_) => return,
                Ok(_) => {}
            }
        };
        let got = serde_json::from_str::<Value>(&first).ok().and_then(|v| v.get("pin").and_then(|p| p.as_str()).map(|s| s.to_string())).unwrap_or_default();
        let pin = self.pin.lock().unwrap().clone();
        if pin.len() < 4 || got != pin {
            self.failed(ip);
            std::thread::sleep(Duration::from_millis(400));
            refuse(&mut ws, "неверный PIN", "pin");
            return;
        }
        self.fails.lock().unwrap().remove(&ip);
        let q = Arc::new(RemoteQ { q: Mutex::new(VecDeque::new()), bytes: AtomicUsize::new(0), addr: ip.to_string(), closed: AtomicBool::new(false) });
        let id = {
            let mut rs = self.remotes.lock().unwrap();
            if rs.len() >= MAX_REMOTES {
                drop(rs);
                refuse(&mut ws, "уже подключено слишком много пультов", "full");
                return;
            }
            let id = self.next_id.fetch_add(1, Ordering::SeqCst) + 1;
            rs.insert(id, q.clone());
            id
        };
        let mut alive = ws.send(Message::Text(json!({"t": "auth", "ok": true, "id": id, "version": self.version, "name": host_name()}).to_string())).is_ok();
        self.push_panel(json!({"t": "rj", "id": id, "addr": ip.to_string()}).to_string());
        self.push_status();
        let _ = ws.get_ref().set_read_timeout(Some(Duration::from_millis(4)));
        while alive && !stop.load(Ordering::SeqCst) && !q.closed.load(Ordering::SeqCst) {
            match ws.read() {
                Ok(Message::Text(s)) => {
                    if s.len() <= 8192 {
                        if let Ok(v) = serde_json::from_str::<Value>(&s) {
                            if v.is_object() {
                                self.push_panel(format!("{{\"t\":\"rc\",\"id\":{},\"m\":{}}}", id, v));
                            }
                        }
                    }
                }
                Ok(Message::Close(_)) => break,
                Ok(_) => {}
                Err(tungstenite::Error::Io(e)) if e.kind() == std::io::ErrorKind::WouldBlock || e.kind() == std::io::ErrorKind::TimedOut => {}
                Err(_) => break,
            }
            loop {
                let next = q.q.lock().unwrap().pop_front();
                match next {
                    Some(t) => {
                        q.bytes.fetch_sub(t.len(), Ordering::Relaxed);
                        if ws.send(Message::Text(t)).is_err() {
                            alive = false;
                            break;
                        }
                    }
                    None => break,
                }
            }
        }
        let _ = ws.close(None);
        let _ = ws.flush();
        self.remotes.lock().unwrap().remove(&id);
        self.push_panel(json!({"t": "rl", "id": id}).to_string());
        self.push_status();
    }

    /* ---------------------------------------------------------------- RTP-MIDI */

    fn rtp_stop(&self) {
        if let Some(r) = self.rtp_run.lock().unwrap().take() {
            r.stop.store(true, Ordering::SeqCst);
        }
        self.peers.lock().unwrap().clear();
        self.rtp_err.lock().unwrap().clear();
    }
    fn rtp_start(self: &Arc<Self>, port: u16, name: String, want_mdns: bool) {
        let bind = |p: u16| UdpSocket::bind(("0.0.0.0", p)).map_err(|e| format!("порт UDP {} занят или запрещён: {}", p, e));
        let (ctl, data) = match (bind(port), bind(port + 1)) {
            (Ok(a), Ok(b)) => (a, b),
            (Err(e), _) | (_, Err(e)) => {
                *self.rtp_err.lock().unwrap() = e;
                return;
            }
        };
        let _ = ctl.set_read_timeout(Some(Duration::from_millis(200)));
        let _ = data.set_read_timeout(Some(Duration::from_millis(200)));
        let stop = Arc::new(AtomicBool::new(false));
        let mdns = Arc::new(AtomicBool::new(false));
        *self.rtp_run.lock().unwrap() = Some(RtpRun { port, name: name.clone(), want_mdns, stop: stop.clone(), mdns: mdns.clone() });
        self.rtp_err.lock().unwrap().clear();
        let ctl = Arc::new(ctl);
        for (is_data, sock) in [(false, ctl.clone()), (true, Arc::new(data))] {
            let (me, stop, name, ctl) = (self.clone(), stop.clone(), name.clone(), ctl.clone());
            let _ = std::thread::Builder::new().name(if is_data { "rtp-data" } else { "rtp-ctl" }.into()).spawn(move || {
                let mut buf = [0u8; 2048];
                let mut house = Instant::now();
                while !stop.load(Ordering::SeqCst) {
                    if let Ok((n, from)) = sock.recv_from(&mut buf) {
                        me.rtp_packet(&buf[..n], from, is_data, &sock, &name);
                    }
                    if !is_data && house.elapsed() > Duration::from_millis(900) {
                        house = Instant::now();
                        me.rtp_house(&ctl);
                    }
                }
                if !is_data {
                    // leaving: tell the peers that the session is over
                    let peers: Vec<SocketAddr> = me.peers.lock().unwrap().values().filter_map(|p| p.ctl).collect();
                    for a in peers {
                        let mut b = vec![0xFF, 0xFF, b'B', b'Y', 0, 0, 0, 2, 0, 0, 0, 0];
                        b.extend_from_slice(&me.ssrc.to_be_bytes());
                        let _ = sock.send_to(&b, a);
                    }
                }
            });
        }
        if want_mdns {
            let (me, stop2) = (self.clone(), stop.clone());
            let _ = std::thread::Builder::new().name("mdns".into()).spawn(move || mdns_thread(me, stop2, mdns, name, port));
        }
    }

    /// Receiver feedback (the sender may then forget its journal up to that packet) and peers that fell silent.
    fn rtp_house(&self, ctl: &UdpSocket) {
        let mut changed = false;
        {
            let mut peers = self.peers.lock().unwrap();
            let before = peers.len();
            peers.retain(|_, p| p.last.elapsed() < Duration::from_secs(75));
            changed |= peers.len() != before;
            for p in peers.values_mut() {
                if p.got && p.seq != p.acked {
                    if let Some(a) = p.ctl {
                        let mut b = vec![0xFF, 0xFF, b'R', b'S'];
                        b.extend_from_slice(&self.ssrc.to_be_bytes());
                        b.extend_from_slice(&p.seq.to_be_bytes());
                        b.extend_from_slice(&[0, 0]);
                        let _ = ctl.send_to(&b, a);
                        p.acked = p.seq;
                    }
                }
            }
        }
        if changed {
            self.push_status();
        }
    }

    fn rtp_packet(&self, b: &[u8], from: SocketAddr, is_data: bool, sock: &UdpSocket, name: &str) {
        let be32 = |o: usize| u32::from_be_bytes([b[o], b[o + 1], b[o + 2], b[o + 3]]);
        if b.len() >= 4 && b[0] == 0xFF && b[1] == 0xFF {
            match &b[2..4] {
                b"IN" if b.len() >= 16 => {
                    let ssrc = be32(12);
                    let peer_name = String::from_utf8_lossy(b[16..].split(|c| *c == 0).next().unwrap_or(&[])).trim().to_string();
                    let mut peers = self.peers.lock().unwrap();
                    let full = !peers.contains_key(&ssrc) && peers.len() >= MAX_PEERS;
                    let mut out = vec![0xFF, 0xFF, if full { b'N' } else { b'O' }, if full { b'O' } else { b'K' }, 0, 0, 0, 2];
                    out.extend_from_slice(&b[8..12]);
                    out.extend_from_slice(&self.ssrc.to_be_bytes());
                    if !full {
                        out.extend_from_slice(name.as_bytes());
                        out.push(0);
                        let p = peers.entry(ssrc).or_insert(Peer { name: String::new(), ctl: None, data: None, last: Instant::now(), seq: 0, got: false, acked: 0, msgs: 0 });
                        if !peer_name.is_empty() {
                            p.name = peer_name;
                        } else if p.name.is_empty() {
                            p.name = from.ip().to_string();
                        }
                        p.last = Instant::now();
                        let was = p.data.is_some();
                        if is_data {
                            p.data = Some(from);
                        } else {
                            p.ctl = Some(from);
                        }
                        let now = p.data.is_some();
                        drop(peers);
                        if now != was {
                            self.push_status();
                        }
                    }
                    let _ = sock.send_to(&out, from);
                }
                b"BY" if b.len() >= 16 => {
                    if self.peers.lock().unwrap().remove(&be32(12)).is_some() {
                        self.push_status();
                    }
                }
                b"CK" if b.len() >= 36 => {
                    let ssrc = be32(4);
                    if let Some(p) = self.peers.lock().unwrap().get_mut(&ssrc) {
                        p.last = Instant::now();
                    } else {
                        return;
                    }
                    if b[8] == 0 {
                        let now = (self.t0.elapsed().as_micros() / 100) as u64;
                        let mut out = vec![0xFF, 0xFF, b'C', b'K'];
                        out.extend_from_slice(&self.ssrc.to_be_bytes());
                        out.extend_from_slice(&[1, 0, 0, 0]);
                        out.extend_from_slice(&b[12..20]);
                        out.extend_from_slice(&now.to_be_bytes());
                        out.extend_from_slice(&[0; 8]);
                        let _ = sock.send_to(&out, from);
                    }
                }
                _ => {}
            }
            return;
        }
        if !is_data || b.len() < 13 || (b[0] & 0xC0) != 0x80 {
            return;
        }
        let seq = u16::from_be_bytes([b[2], b[3]]);
        let ssrc = be32(8);
        let mut h = 12 + 4 * (b[0] & 0x0F) as usize;
        if b[0] & 0x10 != 0 {
            if b.len() < h + 4 {
                return;
            }
            h += 4 + 4 * u16::from_be_bytes([b[h + 2], b[h + 3]]) as usize;
        }
        if b.len() <= h {
            return;
        }
        let src = {
            let mut peers = self.peers.lock().unwrap();
            let p = match peers.get_mut(&ssrc) {
                Some(p) => p,
                None => return, // no session with this sender
            };
            let d = seq.wrapping_sub(p.seq) as i16;
            if p.got && d <= 0 && d > -64 {
                return; // a repeated or late packet
            }
            p.seq = seq;
            p.got = true;
            p.last = Instant::now();
            p.name.clone()
        };
        let msgs = parse_midi_section(&b[h..]);
        if msgs.is_empty() {
            return;
        }
        if let Some(p) = self.peers.lock().unwrap().get_mut(&ssrc) {
            p.msgs += msgs.len() as u64;
        }
        self.push_panel(json!({"t": "midi", "src": format!("RTP-MIDI · {}", src), "l": msgs}).to_string());
    }
}

/// MIDI command section of an RTP-MIDI packet (RFC 6295, section 3): header with the length of the list, then the commands
/// separated by delta times. Returns the channel and system messages; SysEx is skipped, the journal after the list ignored.
pub fn parse_midi_section(b: &[u8]) -> Vec<Vec<u8>> {
    let mut out = Vec::new();
    if b.is_empty() {
        return out;
    }
    let flags = b[0];
    let (len, start) = if flags & 0x80 != 0 {
        if b.len() < 2 {
            return out;
        }
        ((((flags & 0x0F) as usize) << 8) | b[1] as usize, 2)
    } else {
        ((flags & 0x0F) as usize, 1)
    };
    let z = flags & 0x20 != 0;
    let end = (start + len).min(b.len());
    let l = &b[start..end];
    let mut pos = 0;
    let mut first = true;
    let mut status = 0u8;
    while pos < l.len() {
        if !first || z {
            // delta time: 1 to 4 bytes, the top bit says that another one follows
            let mut n = 0;
            while pos < l.len() && n < 4 {
                let c = l[pos];
                pos += 1;
                n += 1;
                if c & 0x80 == 0 {
                    break;
                }
            }
        }
        first = false;
        if pos >= l.len() {
            break;
        }
        let c = l[pos];
        if c & 0x80 != 0 {
            pos += 1;
            if c >= 0xF8 {
                out.push(vec![c]); // real-time: one byte, running status stays
                continue;
            }
            if c == 0xF0 || c == 0xF7 {
                // SysEx (or a continued segment of one): up to the byte that ends the segment
                while pos < l.len() && l[pos] & 0x80 == 0 {
                    pos += 1;
                }
                if pos < l.len() {
                    pos += 1;
                }
                status = 0;
                continue;
            }
            status = c;
        } else if status == 0 {
            break; // data without a status byte
        }
        let need = match status & 0xF0 {
            0x80 | 0x90 | 0xA0 | 0xB0 | 0xE0 => 2,
            0xC0 | 0xD0 => 1,
            _ => match status {
                0xF1 | 0xF3 => 1,
                0xF2 => 2,
                _ => 0,
            },
        };
        if pos + need > l.len() || l[pos..pos + need].iter().any(|d| d & 0x80 != 0) {
            break;
        }
        let mut m = vec![status];
        m.extend_from_slice(&l[pos..pos + need]);
        pos += need;
        out.push(m);
        if status >= 0xF0 {
            status = 0;
        }
    }
    out
}

/* -------------------------------------------------------------------- mDNS (announces the RTP-MIDI session) */

const MDNS_GROUP: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 251);
const SERVICE: &str = "_apple-midi._udp.local";
const META: &str = "_services._dns-sd._udp.local";

fn dns_name(out: &mut Vec<u8>, labels: &[&str]) {
    for l in labels {
        let b = l.as_bytes();
        let n = b.len().min(63);
        out.push(n as u8);
        out.extend_from_slice(&b[..n]);
    }
    out.push(0);
}
fn dns_rr(out: &mut Vec<u8>, name: &[&str], ty: u16, class: u16, ttl: u32, data: &[u8]) {
    dns_name(out, name);
    out.extend_from_slice(&ty.to_be_bytes());
    out.extend_from_slice(&class.to_be_bytes());
    out.extend_from_slice(&ttl.to_be_bytes());
    out.extend_from_slice(&(data.len() as u16).to_be_bytes());
    out.extend_from_slice(data);
}
/// Reads a name at `pos` (follows compression pointers); returns the lower-case name and the position after it.
pub fn dns_read_name(b: &[u8], mut pos: usize) -> Option<(String, usize)> {
    let mut name = String::new();
    let mut after = None;
    let mut hops = 0;
    loop {
        let n = *b.get(pos)? as usize;
        if n == 0 {
            pos += 1;
            break;
        }
        if n & 0xC0 == 0xC0 {
            let p = ((n & 0x3F) << 8) | *b.get(pos + 1)? as usize;
            if after.is_none() {
                after = Some(pos + 2);
            }
            hops += 1;
            if hops > 16 {
                return None;
            }
            pos = p;
            continue;
        }
        let l = b.get(pos + 1..pos + 1 + n)?;
        if !name.is_empty() {
            name.push('.');
        }
        name.push_str(&String::from_utf8_lossy(l).to_lowercase());
        pos += 1 + n;
    }
    Some((name, after.unwrap_or(pos)))
}

/// The answer to an mDNS question about the session: all records (or only the service type for the browse-all question).
pub fn mdns_answer(id: u16, inst: &str, host: &str, port: u16, ip: Ipv4Addr, ttl: u32, meta_only: bool) -> Vec<u8> {
    let svc = ["_apple-midi", "_udp", "local"];
    let mut rr = Vec::new();
    let mut n = 0u16;
    let mut svc_name = Vec::new();
    dns_name(&mut svc_name, &svc);
    dns_rr(&mut rr, &["_services", "_dns-sd", "_udp", "local"], 12, 1, ttl.min(4500), &svc_name);
    n += 1;
    if !meta_only {
        let mut inst_name = Vec::new();
        dns_name(&mut inst_name, &[inst, svc[0], svc[1], svc[2]]);
        dns_rr(&mut rr, &svc, 12, 1, ttl.min(4500), &inst_name);
        let mut srv = vec![0, 0, 0, 0];
        srv.extend_from_slice(&port.to_be_bytes());
        dns_name(&mut srv, &[host, "local"]);
        dns_rr(&mut rr, &[inst, svc[0], svc[1], svc[2]], 33, 0x8001, ttl.min(120), &srv);
        dns_rr(&mut rr, &[inst, svc[0], svc[1], svc[2]], 16, 0x8001, ttl.min(4500), &[0]);
        dns_rr(&mut rr, &[host, "local"], 1, 0x8001, ttl.min(120), &ip.octets());
        n += 4;
    }
    let mut out = Vec::with_capacity(12 + rr.len());
    out.extend_from_slice(&id.to_be_bytes());
    out.extend_from_slice(&[0x84, 0x00, 0, 0]);
    out.extend_from_slice(&n.to_be_bytes());
    out.extend_from_slice(&[0, 0, 0, 0]);
    out.extend_from_slice(&rr);
    out
}

/// Which of our names a query asks for: None = none, Some(true) = only the list of service types.
pub fn mdns_wanted(q: &[u8], inst: &str, host: &str) -> Option<bool> {
    if q.len() < 12 || q[2] & 0x80 != 0 {
        return None;
    }
    let n = u16::from_be_bytes([q[4], q[5]]) as usize;
    let inst_full = format!("{}.{}", inst.to_lowercase(), SERVICE);
    let host_full = format!("{}.local", host.to_lowercase());
    let mut pos = 12;
    let mut res = None;
    for _ in 0..n.min(32) {
        let (name, p) = dns_read_name(q, pos)?;
        pos = p + 4;
        if pos > q.len() {
            return None;
        }
        if name == SERVICE || name == inst_full || name == host_full {
            return Some(false);
        }
        if name == META {
            res = Some(true);
        }
    }
    res
}

fn mdns_socket(primary: Option<Ipv4Addr>) -> std::io::Result<UdpSocket> {
    use socket2::{Domain, Protocol, Socket, Type};
    let s = Socket::new(Domain::IPV4, Type::DGRAM, Some(Protocol::UDP))?;
    s.set_reuse_address(true)?;
    #[cfg(unix)]
    let _ = s.set_reuse_port(true);
    s.bind(&SocketAddr::from((Ipv4Addr::UNSPECIFIED, 5353)).into())?;
    let mut joined = s.join_multicast_v4(&MDNS_GROUP, &Ipv4Addr::UNSPECIFIED).is_ok();
    if let Some(ip) = primary {
        joined |= s.join_multicast_v4(&MDNS_GROUP, &ip).is_ok();
        let _ = s.set_multicast_if_v4(&ip);
    }
    if !joined {
        return Err(std::io::Error::new(std::io::ErrorKind::Other, "no multicast"));
    }
    let _ = s.set_multicast_ttl_v4(255);
    let _ = s.set_multicast_loop_v4(true);
    s.set_read_timeout(Some(Duration::from_millis(250)))?;
    Ok(s.into())
}

fn mdns_thread(net: Arc<Net>, stop: Arc<AtomicBool>, ok: Arc<AtomicBool>, inst: String, port: u16) {
    let host = format!("djm800-{:06x}", net.ssrc & 0xFF_FFFF);
    let sock = match mdns_socket(primary_ip()) {
        Ok(s) => s,
        Err(_) => {
            net.push_status(); // "mdns": false - the session has to be added by address on the other side
            return;
        }
    };
    ok.store(true, Ordering::SeqCst);
    net.push_status();
    let group = SocketAddr::from((MDNS_GROUP, 5353));
    let my_ip = |to: Option<Ipv4Addr>| to.and_then(local_ip_for).or_else(primary_ip).unwrap_or(Ipv4Addr::LOCALHOST);
    let mut announce = 3;
    let mut next = Instant::now();
    let mut buf = [0u8; 1500];
    while !stop.load(Ordering::SeqCst) {
        if announce > 0 && Instant::now() >= next {
            announce -= 1;
            next = Instant::now() + Duration::from_secs(1);
            let _ = sock.send_to(&mdns_answer(0, &inst, &host, port, my_ip(None), 4500, false), group);
        }
        if let Ok((n, from)) = sock.recv_from(&mut buf) {
            if let Some(meta) = mdns_wanted(&buf[..n], &inst, &host) {
                let to = match from.ip() {
                    IpAddr::V4(a) => Some(a),
                    _ => None,
                };
                let ip = my_ip(to);
                let _ = sock.send_to(&mdns_answer(0, &inst, &host, port, ip, 4500, meta), group);
                if from.port() != 5353 {
                    // a one-shot question from an ordinary port: answered directly, with the number of the question
                    let id = u16::from_be_bytes([buf[0], buf[1]]);
                    let _ = sock.send_to(&mdns_answer(id, &inst, &host, port, ip, 10, meta), from);
                }
            }
        }
    }
    let _ = sock.send_to(&mdns_answer(0, &inst, &host, port, my_ip(None), 0, false), group); // goodbye
}
