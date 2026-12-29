//! Local server for the control surface: serves the HTML page, accepts track uploads and keeps the WebSocket over
//! which the page drives the engine. Listens on 127.0.0.1 only (the remote control and RTP-MIDI are in net.rs).
use super::audio::{Audio, StartCfg};
use super::engine::Control;
use super::net::Net;
use super::rec::Recorder;
use super::track;
use serde_json::{json, Value};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};
use tungstenite::Message;

pub const VERSION: &str = env!("CARGO_PKG_VERSION");
const INDEX: &str = include_str!("../ui/index.html");

pub struct Shared {
    pub ctl: Mutex<Control>,
    pub audio: Audio,
    pub rec: Recorder,
    pub session: AtomicU64,
    pub clients: AtomicI32,
    pub ever: AtomicBool,
    pub last_gone: Mutex<Instant>,
    pub ui_dir: Option<PathBuf>,
    pub null: bool,
    pub net: Arc<Net>,
    /// 12.4: the library of the built-in panel (Android, browser): copies of the added files + its document
    pub lib_dir: PathBuf,
}

fn url_decode(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() + 1 {
            if let Some(v) = s.get(i + 1..i + 3).and_then(|h| u8::from_str_radix(h, 16).ok()) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(if b[i] == b'+' { b' ' } else { b[i] });
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}
fn query<'a>(q: &'a str, key: &str) -> Option<&'a str> {
    q.split('&').find_map(|kv| {
        let mut it = kv.splitn(2, '=');
        if it.next()? == key {
            Some(it.next().unwrap_or(""))
        } else {
            None
        }
    })
}
fn respond(s: &mut TcpStream, code: &str, ctype: &str, body: &[u8], extra: &str) {
    let head = format!("HTTP/1.1 {}\r\nContent-Type: {}\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n{}\r\n", code, ctype, body.len(), extra);
    let _ = s.write_all(head.as_bytes());
    let _ = s.write_all(body);
    let _ = s.flush();
}
fn local_origin(head: &str) -> bool {
    // a page of some other site must not be able to drive the engine
    // (Origin), also not through a host name that was pointed at 127.0.0.1 (Host)
    let mut ok = true;
    for line in head.lines() {
        let l = line.to_ascii_lowercase();
        if let Some(o) = l.strip_prefix("origin:") {
            let o = o.trim();
            ok &= o.starts_with("http://127.0.0.1:") || o.starts_with("http://localhost:") || o == "http://127.0.0.1" || o == "http://localhost";
        }
        if let Some(h) = l.strip_prefix("host:") {
            let h = h.trim();
            let name = h.rsplit_once(':').map(|(a, p)| if p.chars().all(|c| c.is_ascii_digit()) { a } else { h }).unwrap_or(h);
            ok &= name == "127.0.0.1" || name == "localhost";
        }
    }
    ok
}
/// 12.4: name of the copy of an added file in the library folder: content hash, length, extension
fn lib_key(body: &[u8], name: &str) -> String {
    let mut h: u64 = 0xcbf29ce484222325;
    for b in body {
        h = (h ^ *b as u64).wrapping_mul(0x100000001b3);
    }
    let ext: String = name.rsplit('.').next().filter(|e| e.len() <= 5 && *e != name).unwrap_or("bin").chars().filter(|c| c.is_ascii_alphanumeric()).collect::<String>().to_ascii_lowercase();
    format!("{:016x}-{:x}.{}", h, body.len(), if ext.is_empty() { "bin".to_string() } else { ext })
}

fn lib_usage(dir: &std::path::Path) -> (u64, u64) {
    let (mut n, mut bytes) = (0, 0);
    if let Ok(rd) = std::fs::read_dir(dir) {
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            if name == "panel.json" || name.ends_with(".part") || name.ends_with(".tmp") {
                continue;
            }
            if let Ok(m) = e.metadata() {
                if m.is_file() {
                    n += 1;
                    bytes += m.len();
                }
            }
        }
    }
    (n, bytes)
}

fn safe_name(n: &str) -> bool {
    !n.is_empty() && !n.contains("..") && n.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '_' || c == '.')
}

pub fn serve(listener: TcpListener, sh: Arc<Shared>) {
    for conn in listener.incoming() {
        if let Ok(stream) = conn {
            let sh = sh.clone();
            let _ = std::thread::Builder::new().name("client".into()).spawn(move || handle(stream, sh));
        }
    }
}

fn handle(mut stream: TcpStream, sh: Arc<Shared>) {
    let _ = stream.set_nodelay(true);
    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
    let mut peek = vec![0u8; 16384];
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
    if !local_origin(&head) {
        let mut skip = vec![0u8; head_len];
        let _ = stream.read_exact(&mut skip);
        respond(&mut stream, "403 Forbidden", "text/plain", b"forbidden", "");
        return;
    }
    if head.to_ascii_lowercase().contains("upgrade: websocket") {
        ws_session(stream, sh);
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
    let (path, q) = match target.find('?') {
        Some(i) => (&target[..i], &target[i + 1..]),
        None => (target, ""),
    };
    let hdr = |name: &str| -> Option<String> {
        head.lines().find_map(|l| {
            let i = l.find(':')?;
            if l[..i].eq_ignore_ascii_case(name) {
                Some(l[i + 1..].trim().to_string())
            } else {
                None
            }
        })
    };
    match (method, path) {
        ("GET", "/") | ("GET", "/index.html") => {
            let disk = sh.ui_dir.as_ref().and_then(|d| std::fs::read(d.join("index.html")).ok());
            match disk {
                Some(b) => respond(&mut stream, "200 OK", "text/html; charset=utf-8", &b, ""),
                None => respond(&mut stream, "200 OK", "text/html; charset=utf-8", INDEX.as_bytes(), ""),
            }
        }
        ("POST", "/track") => {
            let len: usize = hdr("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
            let name = url_decode(query(q, "name").unwrap_or("track"));
            let fast = query(q, "meta") == Some("0");
            let keep = query(q, "keep") == Some("1");
            // 12.5: "only=1" = analysis without keeping the decoded sound (filling in the key and loudness of a library)
            let only = query(q, "only") == Some("1");
            let out = if len == 0 || len > (2usize << 30) {
                json!({"ok": false, "err": "пустой или слишком большой файл"})
            } else {
                let mut body = Vec::new();
                let _ = stream.set_read_timeout(Some(Duration::from_secs(60)));
                if body.try_reserve_exact(len).is_err() {
                    json!({"ok": false, "err": "не хватает памяти"})
                } else {
                    body.resize(len, 0);
                    match stream.read_exact(&mut body) {
                        Err(e) => json!({"ok": false, "err": format!("файл не дочитан: {}", e)}),
                        Ok(()) => {
                          // 12.4: "keep=1" = the panel cannot read the file again later (Android, browser): the engine
                          // keeps a copy in its library folder and gives the name of the copy back
                          let mut kept: Option<Result<String, String>> = None;
                          if keep {
                              let key = lib_key(&body, &name);
                              let part = sh.lib_dir.join(format!("{}.part", key));
                              kept = Some(std::fs::create_dir_all(&sh.lib_dir).and_then(|_| std::fs::write(&part, &body)).map(|_| key).map_err(|e| e.to_string()));
                          }
                          let keep_done = |ok: bool| -> serde_json::Value {
                              match &kept {
                                  None => serde_json::Value::Null,
                                  Some(Ok(key)) => {
                                      let part = sh.lib_dir.join(format!("{}.part", key));
                                      if ok && std::fs::rename(&part, sh.lib_dir.join(key)).is_ok() {
                                          json!({"key": key})
                                      } else {
                                          let _ = std::fs::remove_file(&part);
                                          json!({"err": "копия файла не сохранена"})
                                      }
                                  }
                                  Some(Err(e)) => json!({"err": e}),
                              }
                          };
                          match std::panic::catch_unwind(|| track::decode(body, &name, 0)) {
                            // 12.4: "meta=0" = the caller knows this file already (its analysis is kept in the library):
                            // decode only, no BPM search and no waveform - a deck is waiting for the sound
                            Ok(Ok(t)) if fast => {
                                let arc = sh.ctl.lock().unwrap().add_track(t);
                                json!({"ok": true, "track": {"id": arc.id, "name": arc.name, "duration": arc.duration(), "sampleRate": arc.sr, "channels": arc.src_channels}})
                            }
                            Ok(Ok(t)) => {
                                let bpm = track::detect_bpm(&t);
                                if only {
                                    sh.ctl.lock().unwrap().analysed += 1;
                                    let mut m = track::meta(&t, Some(bpm));
                                    m["id"] = json!(0);
                                    json!({"ok": true, "track": m, "keep": keep_done(true)})
                                } else {
                                    let arc = {
                                        let mut c = sh.ctl.lock().unwrap();
                                        c.analysed += 1;
                                        c.add_track(t)
                                    };
                                    json!({"ok": true, "track": track::meta(&arc, Some(bpm)), "keep": keep_done(true)})
                                }
                            }
                            Ok(Err(e)) => {
                                keep_done(false);
                                json!({"ok": false, "err": e})
                            }
                            Err(_) => {
                                keep_done(false);
                                json!({"ok": false, "err": "ошибка декодера (повреждённый файл?)"})
                            }
                          }
                        }
                    }
                }
            };
            respond(&mut stream, "200 OK", "application/json; charset=utf-8", out.to_string().as_bytes(), "");
        }
        // 12.4: library of the built-in panel. /lib/doc = its document (tracks with analysis, playlists), kept as it is;
        // /lib/open = decode a kept copy (no analysis); /lib/drop = delete a kept copy; /lib/info = disk use
        ("GET", "/lib/doc") => {
            let body = std::fs::read(sh.lib_dir.join("panel.json")).unwrap_or_else(|_| b"{}".to_vec());
            respond(&mut stream, "200 OK", "application/json; charset=utf-8", &body, "");
        }
        ("POST", "/lib/doc") => {
            let len: usize = hdr("content-length").and_then(|v| v.parse().ok()).unwrap_or(0);
            let mut body = vec![0u8; len.min(64 << 20)];
            let _ = stream.set_read_timeout(Some(Duration::from_secs(20)));
            let out = if len == 0 || len > (64 << 20) || stream.read_exact(&mut body).is_err() {
                json!({"ok": false, "err": "документ не получен"})
            } else if serde_json::from_slice::<serde_json::Value>(&body).is_err() {
                json!({"ok": false, "err": "документ повреждён"})
            } else {
                let tmp = sh.lib_dir.join("panel.json.tmp");
                match std::fs::create_dir_all(&sh.lib_dir).and_then(|_| std::fs::write(&tmp, &body)).and_then(|_| std::fs::rename(&tmp, sh.lib_dir.join("panel.json"))) {
                    Ok(()) => json!({"ok": true}),
                    Err(e) => json!({"ok": false, "err": e.to_string()}),
                }
            };
            respond(&mut stream, "200 OK", "application/json; charset=utf-8", out.to_string().as_bytes(), "");
        }
        ("GET", "/lib/info") => {
            let (n, bytes) = lib_usage(&sh.lib_dir);
            let out = json!({"files": n, "bytes": bytes, "dir": sh.lib_dir.to_string_lossy()});
            respond(&mut stream, "200 OK", "application/json; charset=utf-8", out.to_string().as_bytes(), "");
        }
        ("POST", "/lib/open") | ("POST", "/lib/drop") => {
            let key = url_decode(query(q, "key").unwrap_or(""));
            let out = if !safe_name(&key) || key == "panel.json" {
                json!({"ok": false, "err": "неверное имя"})
            } else if path == "/lib/drop" {
                let _ = std::fs::remove_file(sh.lib_dir.join(&key));
                json!({"ok": true})
            } else {
                match std::fs::read(sh.lib_dir.join(&key)) {
                    Err(_) => json!({"ok": false, "missing": true, "err": "копия файла не найдена"}),
                    Ok(body) => match std::panic::catch_unwind(|| track::decode(body, &key, 0)) {
                        // 12.5: "analyse=1" = the analysis again (a library made by 12.4 has no key and loudness yet)
                        Ok(Ok(t)) if query(q, "analyse") == Some("1") => {
                            let bpm = track::detect_bpm(&t);
                            let mut m = track::meta(&t, Some(bpm));
                            sh.ctl.lock().unwrap().analysed += 1;
                            if query(q, "only") == Some("1") {
                                m["id"] = json!(0);
                            } else {
                                let arc = sh.ctl.lock().unwrap().add_track(t);
                                m["id"] = json!(arc.id);
                            }
                            json!({"ok": true, "track": m})
                        }
                        Ok(Ok(t)) => {
                            let arc = sh.ctl.lock().unwrap().add_track(t);
                            json!({"ok": true, "track": {"id": arc.id, "name": arc.name, "duration": arc.duration(), "sampleRate": arc.sr, "channels": arc.src_channels}})
                        }
                        Ok(Err(e)) => json!({"ok": false, "err": e}),
                        Err(_) => json!({"ok": false, "err": "ошибка декодера (повреждённый файл?)"}),
                    },
                }
            };
            respond(&mut stream, "200 OK", "application/json; charset=utf-8", out.to_string().as_bytes(), "");
        }
        ("GET", p) if p.starts_with("/rec/") => {
            let name = url_decode(&p[5..]);
            if !safe_name(&name) {
                respond(&mut stream, "400 Bad Request", "text/plain", b"bad name", "");
                return;
            }
            let file = sh.rec.dir.join(&name);
            match std::fs::read(&file) {
                Ok(data) => {
                    let total = data.len();
                    let range = hdr("range").and_then(|r| {
                        let r = r.strip_prefix("bytes=")?.to_string();
                        let mut it = r.splitn(2, '-');
                        let a: usize = it.next()?.parse().ok()?;
                        let b: usize = it.next().and_then(|x| x.parse().ok()).unwrap_or(total.saturating_sub(1));
                        if a < total && a <= b {
                            Some((a, b.min(total - 1)))
                        } else {
                            None
                        }
                    });
                    let dl = if query(q, "dl").is_some() { format!("Content-Disposition: attachment; filename=\"{}\"\r\n", name) } else { String::new() };
                    match range {
                        Some((a, b)) => respond(&mut stream, "206 Partial Content", "audio/wav", &data[a..=b], &format!("Accept-Ranges: bytes\r\nContent-Range: bytes {}-{}/{}\r\n{}", a, b, total, dl)),
                        None => respond(&mut stream, "200 OK", "audio/wav", &data, &format!("Accept-Ranges: bytes\r\n{}", dl)),
                    }
                }
                Err(_) => respond(&mut stream, "404 Not Found", "text/plain", b"not found", ""),
            }
        }
        _ => respond(&mut stream, "404 Not Found", "text/plain", b"not found", ""),
    }
}

fn rec_list(sh: &Shared) -> Value {
    let mut v: Vec<(u64, Value)> = Vec::new();
    if let Ok(rd) = std::fs::read_dir(&sh.rec.dir) {
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            if !name.to_ascii_lowercase().ends_with(".wav") || !safe_name(&name) {
                continue;
            }
            if let Ok(m) = e.metadata() {
                let mt = m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
                v.push((mt, json!({"name": name, "size": m.len(), "mtime": mt})));
            }
        }
    }
    v.sort_by(|a, b| b.0.cmp(&a.0));
    json!({"t": "recs", "dir": sh.rec.dir.display().to_string(), "files": v.into_iter().map(|x| x.1).collect::<Vec<Value>>()})
}

fn stop_rec(sh: &Shared, out: &mut Vec<Value>, why: &str) {
    if let Some(d) = sh.rec.stop() {
        out.push(json!({"t": "rec", "on": false, "name": d.name, "size": d.bytes, "sec": d.seconds, "err": d.err, "why": why}));
        out.push(rec_list(sh));
    }
}

fn on_message(sh: &Shared, m: &Value, out: &mut Vec<Value>) {
    match m.get("t").and_then(|v| v.as_str()).unwrap_or("") {
        "devs" => out.push(sh.audio.list(m.get("rescan").and_then(|v| v.as_bool()).unwrap_or(false))),
        "start" => {
            stop_rec(sh, out, "устройство перезапущено");
            let cfg = StartCfg::from_json(m);
            match sh.audio.start(cfg) {
                Ok(info) => {
                    if let Some(sr) = info.get("sr").and_then(|v| v.as_f64()) {
                        sh.ctl.lock().unwrap().sr = sr as f32;
                    }
                    out.push(json!({"t": "state", "ok": true, "state": info}));
                }
                Err(e) => out.push(json!({"t": "state", "ok": false, "err": e, "state": sh.audio.state()})),
            }
        }
        "stop" => {
            stop_rec(sh, out, "вывод остановлен");
            out.push(json!({"t": "state", "ok": true, "state": sh.audio.stop()}));
        }
        "panel" => {
            let e = sh.audio.panel(m.get("dev").and_then(|v| v.as_i64()).unwrap_or(-1) as i32);
            out.push(json!({"t": "panel", "err": e}));
        }
        "rec" => {
            if m.get("on").and_then(|v| v.as_bool()).unwrap_or(false) {
                let st = sh.audio.state();
                let sr = st.get("sr").and_then(|v| v.as_f64()).unwrap_or(48000.0) as u32;
                let stamp: String = m.get("stamp").and_then(|v| v.as_str()).unwrap_or("set").chars().filter(|c| c.is_ascii_digit() || *c == '-' || *c == '_').take(24).collect();
                let bits = m.get("bits").and_then(|v| v.as_u64()).unwrap_or(16) as u16;
                match sh.rec.start(sr, bits, &stamp) {
                    Ok(name) => out.push(json!({"t": "rec", "on": true, "name": name, "sr": sr, "bits": bits, "dir": sh.rec.dir.display().to_string()})),
                    Err(e) => out.push(json!({"t": "rec", "on": false, "err": e})),
                }
            } else {
                stop_rec(sh, out, "");
            }
        }
        "recs" => out.push(rec_list(sh)),
        "recdel" => {
            if let Some(n) = m.get("name").and_then(|v| v.as_str()) {
                if safe_name(n) && !sh.rec.active() {
                    let _ = std::fs::remove_file(sh.rec.dir.join(n));
                }
            }
            out.push(rec_list(sh));
        }
        "recdir" => {
            let _ = std::fs::create_dir_all(&sh.rec.dir);
            if cfg!(windows) {
                let _ = std::process::Command::new("explorer").arg(&sh.rec.dir).spawn();
            }
            // macOS and Linux: the Java window opens the folder itself (Finder / file manager)
        }
        "demo" => {
            let bpm = m.get("bpm").and_then(|v| v.as_f64()).unwrap_or(124.0).max(60.0).min(200.0);
            let root = m.get("root").and_then(|v| v.as_f64()).unwrap_or(55.0);
            let name = m.get("name").and_then(|v| v.as_str()).unwrap_or("Demo");
            let t = track::demo(bpm, root, 0, name, 64);
            let arc = sh.ctl.lock().unwrap().add_track(t);
            out.push(json!({"t": "track", "rid": m.get("rid"), "track": track::meta(&arc, Some(bpm))}));
        }
        "free" => {
            if let Some(id) = m.get("id").and_then(|v| v.as_u64()) {
                sh.ctl.lock().unwrap().tracks.remove(&(id as u32));
            }
        }
        "net" => {
            // remote control and RTP-MIDI: switched on and off by the control surface (off until it asks)
            sh.net.configure(m);
            out.push(sh.net.status());
        }
        "ping" => out.push(json!({"t": "pong", "id": m.get("id")})),
        _ => {}
    }
}

fn ws_session(stream: TcpStream, sh: Arc<Shared>) {
    let _ = stream.set_read_timeout(Some(Duration::from_secs(5)));
    let mut ws = match tungstenite::accept(stream) {
        Ok(w) => w,
        Err(_) => return,
    };
    let _ = ws.get_ref().set_read_timeout(Some(Duration::from_millis(4)));
    let me = sh.session.fetch_add(1, Ordering::SeqCst) + 1;
    sh.clients.fetch_add(1, Ordering::SeqCst);
    sh.ever.store(true, Ordering::SeqCst);
    sh.ctl.lock().unwrap().reset();
    sh.net.panel_changed();
    let st = sh.audio.state();
    let hello = json!({"t": "hello", "version": VERSION, "state": st, "null": sh.null, "recDir": sh.rec.dir.display().to_string(), "os": std::env::consts::OS, "recording": sh.rec.active(),
        "host": super::net::host_name(), "net": sh.net.status()});
    let mut alive = ws.send(Message::Text(hello.to_string())).is_ok();
    let mut last_m = Instant::now();
    let mut out: Vec<Value> = Vec::new();
    while alive {
        if sh.session.load(Ordering::SeqCst) != me {
            let _ = ws.send(Message::Text(json!({"t": "bye", "why": "панель управления открыта в другом окне"}).to_string()));
            let _ = ws.close(None);
            break;
        }
        match ws.read() {
            Ok(Message::Text(s)) => {
                if let Some(rest) = s.strip_prefix('>') {
                    // ">ID text": the control surface speaks to a remote (0 = to all of them); passed on as it is
                    if let Some((id, text)) = rest.split_once(' ') {
                        if let Ok(id) = id.parse::<u64>() {
                            sh.net.to_remote(id, text);
                        }
                    }
                } else if s.starts_with('[') {
                    if let Ok(Value::Array(ops)) = serde_json::from_str::<Value>(&s) {
                        let mut c = sh.ctl.lock().unwrap();
                        c.batch(&ops);
                        for e in c.errors.drain(..) {
                            out.push(json!({"t": "err", "msg": e}));
                        }
                    }
                } else if let Ok(v) = serde_json::from_str::<Value>(&s) {
                    on_message(&sh, &v, &mut out);
                }
            }
            Ok(Message::Close(_)) => break,
            Ok(_) => {}
            Err(tungstenite::Error::Io(e)) if e.kind() == std::io::ErrorKind::WouldBlock || e.kind() == std::io::ErrorKind::TimedOut => {}
            Err(_) => break,
        }
        if last_m.elapsed() >= Duration::from_millis(20) {
            last_m = Instant::now();
            let c = sh.ctl.lock().unwrap();
            c.collect_garbage();
            let mut m = c.meters_json();
            drop(c);
            m["rec"] = json!(sh.rec.active());
            out.push(m);
        }
        for v in out.drain(..) {
            if ws.send(Message::Text(v.to_string())).is_err() {
                alive = false;
                break;
            }
        }
        // remotes and network MIDI -> control surface
        for t in sh.net.take_panel() {
            if ws.send(Message::Text(t)).is_err() {
                alive = false;
                break;
            }
        }
    }
    sh.clients.fetch_sub(1, Ordering::SeqCst);
    if sh.session.load(Ordering::SeqCst) == me {
        // the page was closed: finish a running recording properly, silence the graph
        let mut tmp = Vec::new();
        stop_rec(&sh, &mut tmp, "панель закрыта");
        sh.ctl.lock().unwrap().reset();
        sh.net.panel_gone();
        *sh.last_gone.lock().unwrap() = Instant::now();
    }
}
