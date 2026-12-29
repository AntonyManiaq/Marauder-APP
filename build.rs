//! Windows builds: compiles res/app.rc (icon, version, manifest) and links it into DJM800.exe.
use std::path::PathBuf;
use std::process::Command;

fn main() {
    println!("cargo:rerun-if-changed=res/app.rc");
    println!("cargo:rerun-if-changed=res/app.manifest");
    println!("cargo:rerun-if-changed=res/djm800.ico");
    println!("cargo:rerun-if-changed=build.rs");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap()).join("app.res.o");
    let arch = std::env::var("CARGO_CFG_TARGET_ARCH").unwrap_or_else(|_| "x86_64".into());
    let mut done = false;
    for tool in [format!("{}-w64-mingw32-windres", arch), "windres".to_string(), "llvm-windres".to_string()] {
        let st = Command::new(&tool).args(["--include-dir", "res", "-O", "coff", "-i", "res/app.rc", "-o"]).arg(&out).status();
        if matches!(st, Ok(s) if s.success()) {
            done = true;
            break;
        }
    }
    if done {
        println!("cargo:rustc-link-arg-bins={}", out.display());
    } else {
        println!("cargo:warning=windres not found: DJM800.exe is built without icon and version resources");
    }
}
