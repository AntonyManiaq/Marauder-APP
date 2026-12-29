//! DJM-800 + 2x CDJ-1000MK3: native audio engine. The control surface is a Java (Swing) window that this program
//! starts itself and that talks to it over a local WebSocket; all sound is computed here and goes straight to the driver.
#![cfg_attr(all(windows, not(test)), windows_subsystem = "windows")]
mod analysis;
mod audio;
mod dsp;
mod engine;
mod graph;
mod net;
mod rec;
mod ring;
mod server;
#[cfg(test)]
mod tests;
mod track;

use std::net::TcpListener;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

fn arg_val(args: &[String], name: &str) -> Option<String> {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).cloned()
}

/// Title of the Java window (the same text as in Main.java): used to bring a running copy to the front.
#[cfg(windows)]
fn window_title() -> String {
    format!("DJM-800 DJ App {} — CDJ-1000MK3 × 2 + DJM-800", server::VERSION)
}

/// Folder for settings and logs: %LOCALAPPDATA%\DJM800 on Windows, ~/Library/Application Support/DJM800 on macOS,
/// ~/.config/DJM800 elsewhere. Store.java uses the same rule.
fn data_dir(args: &[String]) -> PathBuf {
    let env = |k: &str| std::env::var(k).ok().filter(|v| !v.is_empty());
    let d = if let Some(d) = arg_val(args, "--data-dir") {
        PathBuf::from(d)
    } else if let Some(l) = env("LOCALAPPDATA") {
        PathBuf::from(l).join("DJM800")
    } else if cfg!(target_os = "macos") {
        PathBuf::from(env("HOME").unwrap_or_else(|| ".".into())).join("Library").join("Application Support").join("DJM800")
    } else if let Some(x) = env("XDG_CONFIG_HOME") {
        PathBuf::from(x).join("DJM800")
    } else {
        PathBuf::from(env("HOME").unwrap_or_else(|| ".".into())).join(".config").join("DJM800")
    };
    let _ = std::fs::create_dir_all(&d);
    d
}

static LOG: Mutex<Option<std::fs::File>> = Mutex::new(None);

/// A line for the console (when there is one) and for engine.log (the program has no console window on Windows).
fn say(s: &str) {
    use std::io::Write;
    let _ = writeln!(std::io::stdout(), "{}", s);
    if let Ok(mut g) = LOG.lock() {
        if let Some(f) = g.as_mut() {
            let _ = writeln!(f, "{}", s);
            let _ = f.flush();
        }
    }
}

#[cfg(windows)]
mod win {
    #[link(name = "kernel32")]
    extern "system" {
        fn GetCurrentProcess() -> isize;
        fn SetPriorityClass(process: isize, class: u32) -> i32;
        fn CreateMutexW(attrs: *const u8, initial_owner: i32, name: *const u16) -> isize;
        fn GetLastError() -> u32;
    }
    #[link(name = "winmm")]
    extern "system" {
        fn timeBeginPeriod(ms: u32) -> u32;
    }
    #[link(name = "user32")]
    extern "system" {
        fn MessageBoxW(wnd: isize, text: *const u16, caption: *const u16, kind: u32) -> i32;
        fn FindWindowW(class: *const u16, title: *const u16) -> isize;
        fn ShowWindow(wnd: isize, cmd: i32) -> i32;
        fn IsIconic(wnd: isize) -> i32;
        fn SetForegroundWindow(wnd: isize) -> i32;
    }
    fn w(s: &str) -> Vec<u16> {
        s.encode_utf16().chain(std::iter::once(0)).collect()
    }
    /// High process priority and a 1 ms system timer: the control threads (meters, second-device links) react quickly.
    /// The sound itself runs in the driver's own real-time thread.
    pub fn tune() {
        unsafe {
            SetPriorityClass(GetCurrentProcess(), 0x0000_0080); // HIGH_PRIORITY_CLASS
            timeBeginPeriod(1);
        }
    }
    pub fn message(text: &str, error: bool) {
        let (t, c) = (w(text), w("DJM-800 DJ App"));
        unsafe {
            MessageBoxW(0, t.as_ptr(), c.as_ptr(), if error { 0x10 } else { 0x40 });
        }
    }
    /// False when another copy of the program already runs (the mutex lives as long as this process).
    pub fn first_instance() -> bool {
        let n = w("Local\\DJM800-DJ-App-single-instance");
        unsafe {
            let h = CreateMutexW(std::ptr::null(), 0, n.as_ptr());
            !(h != 0 && GetLastError() == 183) // ERROR_ALREADY_EXISTS
        }
    }
    /// Brings the window with this title to the front; false when there is none.
    pub fn raise(title: &str) -> bool {
        let t = w(title);
        unsafe {
            let h = FindWindowW(std::ptr::null(), t.as_ptr());
            if h == 0 {
                return false;
            }
            if IsIconic(h) != 0 {
                ShowWindow(h, 9); // SW_RESTORE
            }
            SetForegroundWindow(h);
            true
        }
    }
}

/// A message the user must see: a message box on Windows and macOS (there is no console), the log everywhere.
fn alert(text: &str, error: bool) {
    say(text);
    #[cfg(windows)]
    win::message(text, error);
    #[cfg(target_os = "macos")]
    {
        // the system's own dialog, shown by a separate process (this program has no window of its own)
        let q = |t: &str| t.replace('\\', "\\\\").replace('"', "\\\"");
        let script = format!("display alert \"DJM-800 DJ App\" message \"{}\" as {}", q(text), if error { "critical" } else { "informational" });
        let _ = std::process::Command::new("osascript").arg("-e").arg(script).stdin(std::process::Stdio::null()).stdout(std::process::Stdio::null()).stderr(std::process::Stdio::null()).spawn();
    }
    #[cfg(not(any(windows, target_os = "macos")))]
    let _ = error;
}

/// Where the parts of the program lie. Windows / Linux: next to the program (app/djm800.jar, runtime/). Inside a macOS
/// application bundle (the program is <name>.app/Contents/MacOS/DJM800): Contents/Resources/app/djm800.jar,
/// Contents/runtime/Contents/Home (the Java runtime, laid out as jpackage does), Contents/Resources/djm800.icns.
struct Layout {
    jar: PathBuf,
    java_home: PathBuf,
    icon: Option<PathBuf>,
    bundle: bool,
}
fn layout(exe_dir: &std::path::Path) -> Layout {
    if exe_dir.ends_with("Contents/MacOS") {
        if let Some(c) = exe_dir.parent() {
            let icon = c.join("Resources").join("djm800.icns");
            return Layout { jar: c.join("Resources").join("app").join("djm800.jar"), java_home: c.join("runtime").join("Contents").join("Home"), icon: if icon.exists() { Some(icon) } else { None }, bundle: true };
        }
    }
    Layout { jar: exe_dir.join("app").join("djm800.jar"), java_home: exe_dir.join("runtime"), icon: None, bundle: false }
}

/// Starts the Java window: the bundled runtime (folder "runtime" next to the program) or, without it, an installed Java.
fn start_java(exe_dir: &std::path::Path, args: &[String], port: u16, log: &std::path::Path) -> Result<std::process::Child, String> {
    // absolute paths: the window is started with the program folder as its working folder
    let abs = |p: PathBuf| if p.is_relative() && p.components().count() > 1 { std::env::current_dir().map(|d| d.join(&p)).unwrap_or(p) } else { p };
    let lay = layout(exe_dir);
    let jar = arg_val(args, "--ui-jar").map(|p| abs(PathBuf::from(p))).unwrap_or_else(|| lay.jar.clone());
    if !jar.exists() {
        return Err(format!("не найден файл интерфейса {}", jar.display()));
    }
    let (gui, con) = if cfg!(windows) { ("javaw.exe", "java.exe") } else { ("java", "java") };
    let mut cands: Vec<PathBuf> = Vec::new();
    if let Some(j) = arg_val(args, "--java") {
        cands.push(abs(PathBuf::from(j)));
    }
    cands.push(lay.java_home.join("bin").join(gui));
    cands.push(lay.java_home.join("bin").join(con));
    if let Ok(h) = std::env::var("JAVA_HOME") {
        if !h.is_empty() {
            cands.push(PathBuf::from(&h).join("bin").join(gui));
        }
    }
    let mut tried = Vec::new();
    let mut list: Vec<PathBuf> = cands.into_iter().filter(|c| c.exists()).collect();
    list.push(PathBuf::from(gui)); // the last resort: Java from PATH
    let extra: Vec<String> = match args.iter().position(|a| a == "--") {
        Some(i) => args[i + 1..].to_vec(),
        None => Vec::new(),
    };
    for java in list {
        // the window's own messages go to ui.log; without the file (folder not writable) they are dropped
        let (out, err) = match std::fs::File::create(log).and_then(|f| f.try_clone().map(|g| (f, g))) {
            Ok((f, g)) => (std::process::Stdio::from(f), std::process::Stdio::from(g)),
            Err(_) => (std::process::Stdio::null(), std::process::Stdio::null()),
        };
        let mut c = std::process::Command::new(&java);
        c.args(["-Xms48m", "-Xmx512m", "-XX:+UseSerialGC", "-Dfile.encoding=UTF-8", "-Dsun.stdout.encoding=UTF-8", "-Dsun.stderr.encoding=UTF-8"]);
        // Windows: the window is drawn in software (the same on every video driver; Direct3D drawing of Java is known
        // for driver-dependent faults). More Java options: environment variable DJM800_JAVA_OPTS (they come last and win).
        if cfg!(windows) {
            c.args(["-Dsun.java2d.d3d=false", "-Dsun.awt.noerasebackground=true"]);
        }
        // macOS: name and icon in the Dock and in the menu bar, dark title bar, Cmd+Q closes the window the normal way
        // (settings are saved, a running recording is finished). These options exist only in Java for macOS.
        if cfg!(target_os = "macos") {
            c.arg("-Xdock:name=DJM800 DJ App");
            if let Some(i) = lay.icon.as_ref() {
                c.arg(format!("-Xdock:icon={}", i.display()));
            }
            c.args(["-Dapple.awt.application.name=DJM800 DJ App", "-Dapple.awt.application.appearance=NSAppearanceNameDarkAqua", "-Dapple.eawt.quitStrategy=CLOSE_ALL_WINDOWS"]);
        }
        if lay.bundle {
            c.arg("-Ddjm.bundle=true");
        }
        if let Ok(o) = std::env::var("DJM800_JAVA_OPTS") {
            c.args(o.split_whitespace());
        }
        c.arg("-cp")
            .arg(&jar)
            .arg("djm.Main")
            .arg("--port")
            .arg(port.to_string())
            .args(&extra)
            .current_dir(exe_dir)
            .stdin(std::process::Stdio::null())
            .stdout(out)
            .stderr(err);
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            c.creation_flags(0x0800_0000); // CREATE_NO_WINDOW: no console even with java.exe
        }
        match c.spawn() {
            Ok(ch) => {
                say(&format!("Окно программы: {} (журнал {})", java.display(), log.display()));
                return Ok(ch);
            }
            Err(e) => tried.push(format!("{}: {}", java.display(), e)),
        }
    }
    Err(format!("не удалось запустить Java ({})", tried.join("; ")))
}

/// (option --browser) Opens the former HTML control surface as a separate application window (Edge or Chrome in
/// "app" mode with its own profile, so that the page is not slowed down when the window is in the background).
fn open_ui(url: &str) -> bool {
    if !cfg!(windows) {
        return false;
    }
    let env = |k: &str| std::env::var(k).unwrap_or_default();
    let mut cands: Vec<PathBuf> = Vec::new();
    for base in [env("ProgramFiles(x86)"), env("ProgramFiles"), env("LOCALAPPDATA")] {
        if !base.is_empty() {
            cands.push(PathBuf::from(&base).join("Microsoft").join("Edge").join("Application").join("msedge.exe"));
        }
    }
    for base in [env("ProgramFiles"), env("ProgramFiles(x86)"), env("LOCALAPPDATA")] {
        if !base.is_empty() {
            cands.push(PathBuf::from(&base).join("Google").join("Chrome").join("Application").join("chrome.exe"));
        }
    }
    let profile = PathBuf::from(env("LOCALAPPDATA")).join("DJM800").join("browser-profile");
    let _ = std::fs::create_dir_all(&profile);
    for exe in cands {
        if exe.exists() {
            let ok = std::process::Command::new(&exe)
                .arg(format!("--app={}", url))
                .arg(format!("--user-data-dir={}", profile.display()))
                .args([
                    "--no-first-run",
                    "--no-default-browser-check",
                    "--window-size=1560,980",
                    "--disable-background-timer-throttling",
                    "--disable-renderer-backgrounding",
                    "--disable-backgrounding-occluded-windows",
                    "--disable-features=CalculateNativeWinOcclusion",
                ])
                .spawn()
                .is_ok();
            if ok {
                say(&format!("Окно панели: {}", exe.display()));
                return true;
            }
        }
    }
    // no Edge / Chrome found: the default browser
    let _ = std::process::Command::new("cmd").args(["/C", "start", "", url]).spawn();
    false
}

/// The engine itself, running on its own threads: sound devices, the mixing graph and the local HTTP / WebSocket server
/// for the control surface. Used by `main` and by the wrappers that load the engine as a library (Android).
pub struct Running {
    pub port: u16,
    sh: Arc<server::Shared>,
    au: audio::Audio,
}

#[allow(dead_code)] // used by the library form of the engine (src/jni.rs)
impl Running {
    /// Stops the sound devices (the streams are closed, the server threads stay until the process ends).
    pub fn quit(&self) {
        self.au.quit();
    }
    /// A few facts for the wrapper, as JSON text.
    #[cfg(any(target_os = "android", target_os = "linux"))]
    pub fn info(&self) -> String {
        let mode = audio::aaudio::LAST_MODE.load(Ordering::SeqCst);
        serde_json::json!({
            "version": server::VERSION, "port": self.port, "clients": self.sh.clients.load(Ordering::SeqCst),
            "exclusive": if mode < 0 { serde_json::Value::Null } else { (mode & 1 != 0).into() },
            "lowLatency": if mode < 0 { serde_json::Value::Null } else { (mode & 2 != 0).into() },
            "reopened": audio::aaudio::REOPENED.load(Ordering::SeqCst),
        })
        .to_string()
    }
}

/// Android: what the Java side learned from AudioManager about the sound devices (see aaudio.rs for the format).
/// The device list of the engine takes it over at the next rescan.
#[allow(dead_code)]
#[cfg(any(target_os = "android", target_os = "linux"))]
pub fn android_devices(text: &str) {
    audio::aaudio::set_devices(text);
}

/// engine.log in the data folder (the program has no console on Windows and on Android).
pub fn open_log(ddir: &std::path::Path) {
    let _ = std::fs::create_dir_all(ddir);
    if let Ok(f) = std::fs::File::create(ddir.join("engine.log")) {
        if let Ok(mut g) = LOG.lock() {
            *g = Some(f);
        }
    }
}

pub fn boot(args: &[String], exe_dir: &std::path::Path) -> Result<Running, String> {
    let has = |n: &str| args.iter().any(|a| a == n);
    let port0: u16 = arg_val(&args, "--port").and_then(|v| v.parse().ok()).unwrap_or(8800);
    let rec_dir = arg_val(&args, "--rec-dir").map(PathBuf::from).unwrap_or_else(|| match std::env::var("USERPROFILE") {
        Ok(h) if cfg!(windows) => PathBuf::from(h).join("Music").join("DJM800 Recordings"),
        // macOS: the program folder is inside the application bundle and must stay untouched -> ~/Music
        _ if cfg!(target_os = "macos") => PathBuf::from(std::env::var("HOME").unwrap_or_else(|_| ".".into())).join("Music").join("DJM800 Recordings"),
        _ => exe_dir.join("recordings"),
    });
    let mut listener = None;
    let mut port = port0;
    for p in port0..port0.saturating_add(10) {
        if let Ok(l) = TcpListener::bind(("127.0.0.1", p)) {
            listener = Some(l);
            port = p;
            break;
        }
    }
    let listener = match listener {
        Some(l) => l,
        None => return Err(format!("Не удалось открыть порт {}…{} на 127.0.0.1 — возможно, программа уже запущена.", port0, port0.saturating_add(9))),
    };
    #[cfg(windows)]
    win::tune();
    let (ctl, renderer) = engine::new_engine(48000.0);
    let meters = ctl.meters.clone();
    let rec_sh = ctl.rec.clone();
    let renderer = Arc::new(Mutex::new(renderer));
    let opts = audio::Opts {
        exe_dir: exe_dir.to_path_buf(),
        null_dev: has("--null"),
        dump: arg_val(&args, "--dump").map(PathBuf::from),
        null_block: arg_val(&args, "--null-block").and_then(|v| v.parse().ok()).unwrap_or(256),
    };
    let au = audio::Audio::spawn(renderer, meters, opts);
    let sh = Arc::new(server::Shared {
        ctl: Mutex::new(ctl),
        audio: au.clone(),
        rec: rec::Recorder::new(rec_sh, rec_dir),
        session: AtomicU64::new(0),
        clients: AtomicI32::new(0),
        ever: AtomicBool::new(false),
        last_gone: Mutex::new(Instant::now()),
        ui_dir: arg_val(&args, "--ui-dir").map(PathBuf::from),
        null: has("--null"),
        net: net::Net::new(server::VERSION),
        lib_dir: data_dir(args).join("panel-library"),
    });
    say(&format!("DJM-800 DJ App {} — звуковой движок запущен, порт {}", server::VERSION, port));
    let list = au.list(false);
    match list.get("lib").and_then(|v| v.as_str()) {
        Some(l) => say(&format!("Звуковые драйверы: {} — устройств: {}", l, list.get("devs").and_then(|d| d.as_array()).map(|a| a.len()).unwrap_or(0))),
        None => say(&format!("ВНИМАНИЕ: библиотека PortAudio не найдена — звуковые устройства недоступны. {}", list.get("log").map(|l| l.to_string()).unwrap_or_default())),
    }
    let s2 = sh.clone();
    std::thread::Builder::new().name("http".into()).spawn(move || server::serve(listener, s2)).expect("thread");
    Ok(Running { port, sh, au })
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let has = |n: &str| args.iter().any(|a| a == n);
    if has("--help") || has("-h") {
        println!("DJM-800 DJ App {} - звуковой движок\n", server::VERSION);
        println!("  --port N        порт связи с окном (по умолчанию 8800)");
        println!("  --no-ui         не открывать окно программы (только движок)");
        println!("  --browser       вместо окна Java открыть прежнюю HTML-панель (без лимитера)");
        println!("  --keep          не завершаться, когда окно закрыто");
        println!("  --java FILE     какой java / javaw запускать (по умолчанию — среда Java, поставляемая с программой)");
        println!("  --ui-jar FILE   файл интерфейса djm800.jar (по умолчанию — из поставки программы)");
        println!("  -- ...          остальное передаётся окну Java");
        println!("  --rec-dir DIR   папка для записей");
        println!("  --data-dir DIR  папка журналов engine.log и ui.log");
        println!("                  (Windows: %LOCALAPPDATA%\\DJM800, macOS: ~/Library/Application Support/DJM800)");
        println!("  --null          добавить тестовое устройство NULL (без звука)");
        println!("  --dump F.wav    (тест) записывать в файл то, что получает устройство NULL");
        println!("  --ui-dir DIR    (разработка) брать index.html из папки");
        return;
    }
    let exe_dir = std::env::current_exe().ok().and_then(|p| p.parent().map(|d| d.to_path_buf())).unwrap_or_else(|| PathBuf::from("."));
    let ddir = data_dir(&args);
    open_log(&ddir);
    let java_ui = !has("--no-ui") && !has("--browser");
    #[cfg(windows)]
    if java_ui && arg_val(&args, "--port").is_none() && !win::first_instance() {
        if !win::raise(&window_title()) {
            win::message("DJM-800 DJ App уже запущен (или ещё запускается).", false);
        }
        return;
    }
    let Running { port, sh, au } = match boot(&args, &exe_dir) {
        Ok(r) => r,
        Err(e) => {
            alert(&e, true);
            std::process::exit(2);
        }
    };
    let url = format!("http://127.0.0.1:{}/", port);
    let mut child = None;
    let mut app_window = false;
    if java_ui {
        match start_java(&exe_dir, &args, port, &ddir.join("ui.log")) {
            Ok(c) => child = Some(c),
            Err(e) => {
                alert(&format!("Окно программы не запустилось: {}.\n\nПереустановите программу. Журнал: {}", e, ddir.join("engine.log").display()), true);
                au.quit();
                std::process::exit(3);
            }
        }
    } else if has("--browser") {
        say(&format!("Панель управления: {}", url));
        app_window = open_ui(&url);
    }
    let auto_exit = app_window && !has("--keep");
    if child.is_none() && !auto_exit {
        say("Чтобы выйти, завершите процесс (Ctrl+C).");
    }
    let started = Instant::now();
    loop {
        std::thread::sleep(Duration::from_millis(200));
        if let Some(c) = child.as_mut() {
            if let Ok(Some(st)) = c.try_wait() {
                say(&format!("Окно программы закрыто ({}) — выход.", st));
                if !st.success() && (!sh.ever.load(Ordering::SeqCst) || started.elapsed() < Duration::from_secs(5)) {
                    alert(&format!("Окно программы закрылось с ошибкой ({}).\n\nПодробности — в файле {}", st, ddir.join("ui.log").display()), true);
                }
                if has("--keep") {
                    child = None;
                    continue;
                }
                au.quit();
                return;
            }
        }
        if auto_exit && sh.ever.load(Ordering::SeqCst) && sh.clients.load(Ordering::SeqCst) <= 0 && sh.last_gone.lock().map(|t| t.elapsed() > Duration::from_secs(4)).unwrap_or(false) {
            say("Панель закрыта — выход.");
            au.quit();
            return;
        }
    }
}
