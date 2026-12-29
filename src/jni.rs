//! The engine as a shared library for Android: libdjm800_engine.so is loaded by the app (class com.djm800.app.Engine)
//! and runs inside the app's process, so the sound goes from the mixing graph straight into AAudio.
//! Everything else is the same program as on the desktop: this file only adds the four entries the Java side calls.
//! Texts cross the border as UTF-8 byte arrays (Java's own "modified UTF-8" strings would garble some characters).
#![cfg(any(target_os = "android", all(target_os = "linux", feature = "jni")))]
#![allow(non_snake_case)]

#[allow(dead_code)]
#[path = "main.rs"]
mod app;

use std::ffi::c_void;
use std::sync::Mutex;

/// JNIEnv: a pointer to a pointer to the table of JNI functions (indices as in jni.h).
type Env = *mut *const [*const c_void; 229];
type Obj = *mut c_void;
const GET_ARRAY_LENGTH: usize = 171;
const NEW_BYTE_ARRAY: usize = 176;
const GET_BYTE_ARRAY_REGION: usize = 200;
const SET_BYTE_ARRAY_REGION: usize = 208;

unsafe fn text(env: Env, a: Obj) -> String {
    if env.is_null() || a.is_null() {
        return String::new();
    }
    let len: unsafe extern "system" fn(Env, Obj) -> i32 = std::mem::transmute((**env)[GET_ARRAY_LENGTH]);
    let get: unsafe extern "system" fn(Env, Obj, i32, i32, *mut i8) = std::mem::transmute((**env)[GET_BYTE_ARRAY_REGION]);
    let n = len(env, a).clamp(0, 1 << 20);
    let mut buf = vec![0u8; n as usize];
    if n > 0 {
        get(env, a, 0, n, buf.as_mut_ptr() as *mut i8);
    }
    String::from_utf8_lossy(&buf).into_owned()
}

unsafe fn bytes(env: Env, s: &str) -> Obj {
    if env.is_null() {
        return std::ptr::null_mut();
    }
    let new: unsafe extern "system" fn(Env, i32) -> Obj = std::mem::transmute((**env)[NEW_BYTE_ARRAY]);
    let set: unsafe extern "system" fn(Env, Obj, i32, i32, *const i8) = std::mem::transmute((**env)[SET_BYTE_ARRAY_REGION]);
    let a = new(env, s.len() as i32);
    if !a.is_null() && !s.is_empty() {
        set(env, a, 0, s.len() as i32, s.as_ptr() as *const i8);
    }
    a
}

static RUN: Mutex<Option<app::Running>> = Mutex::new(None);
static LAST_ERROR: Mutex<String> = Mutex::new(String::new());

/// A failure inside the engine must never take the app down with it.
fn guarded<T>(fallback: T, f: impl FnOnce() -> T + std::panic::UnwindSafe) -> T {
    std::panic::catch_unwind(f).unwrap_or(fallback)
}

/// `args`: the command-line options of the engine, one per line ("--port", "8800", "--data-dir", …).
/// Returns the port of the control surface (http://127.0.0.1:PORT/), or a negative number; the reason is in `info()`.
/// A second call returns the port of the engine that already runs.
#[no_mangle]
pub unsafe extern "system" fn Java_com_djm800_app_Engine_start(env: Env, _class: Obj, args: Obj) -> i32 {
    let args: Vec<String> = text(env, args).lines().map(|l| l.to_string()).filter(|l| !l.is_empty()).collect();
    guarded(-2, move || {
        let mut g = RUN.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(r) = g.as_ref() {
            return r.port as i32;
        }
        let ddir = args.iter().position(|a| a == "--data-dir").and_then(|i| args.get(i + 1)).map(std::path::PathBuf::from).unwrap_or_else(std::env::temp_dir);
        app::open_log(&ddir);
        match app::boot(&args, &ddir) {
            Ok(r) => {
                let port = r.port as i32;
                *g = Some(r);
                port
            }
            Err(e) => {
                *LAST_ERROR.lock().unwrap_or_else(|e| e.into_inner()) = e;
                -1
            }
        }
    })
}

/// The device list from AudioManager.getDevices(): "N|rate|frames per burst" and "D|id|o or i|channels|name" lines.
#[no_mangle]
pub unsafe extern "system" fn Java_com_djm800_app_Engine_devices(env: Env, _class: Obj, list: Obj) {
    let t = text(env, list);
    guarded((), move || app::android_devices(&t));
}

/// JSON text: version, port, whether the last output stream got exclusive access and the low-latency path, error text.
#[no_mangle]
pub unsafe extern "system" fn Java_com_djm800_app_Engine_info(env: Env, _class: Obj) -> Obj {
    let s = guarded(String::from("{}"), || {
        let g = RUN.lock().unwrap_or_else(|e| e.into_inner());
        match g.as_ref() {
            Some(r) => r.info(),
            None => {
                let e = LAST_ERROR.lock().unwrap_or_else(|e| e.into_inner()).clone();
                let mut o = std::collections::BTreeMap::new();
                o.insert("version", env!("CARGO_PKG_VERSION").to_string());
                o.insert("error", e);
                format!("{{{}}}", o.iter().map(|(k, v)| format!("{:?}:{:?}", k, v)).collect::<Vec<_>>().join(","))
            }
        }
    });
    bytes(env, &s)
}

/// Closes the sound streams (the app is being closed).
#[no_mangle]
pub unsafe extern "system" fn Java_com_djm800_app_Engine_stop(_env: Env, _class: Obj) {
    guarded((), || {
        if let Some(r) = RUN.lock().unwrap_or_else(|e| e.into_inner()).as_ref() {
            r.quit();
        }
    });
}
