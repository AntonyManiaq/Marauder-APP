# DJM-800 DJ App — Rust engine + Java window (Windows 10/11 x64 installer, macOS 11+ app with Core Audio)

[Русский](README.md)

![Program window](docs/screenshot.png)

`DJM800.exe` (Rust, GUI subsystem, icon + manifest) is the launcher **and** the audio engine: decks, mixer, effects,
master limiter, recording, device I/O. It starts the window — a Java (Swing) program, `app\djm800.jar`, run by the
bundled runtime `runtime\bin\javaw.exe` — and ends when the window is closed. The window talks to the engine over
WebSocket on `127.0.0.1`. Audio never passes through Java.

| Path | What |
|---|---|
| `src/main.rs` | launcher: data folder, single instance, starts Java (`--java`, `runtime\`, `JAVA_HOME`, PATH), error boxes, `--browser` = old HTML panel |
| `src/graph.rs` | real-time node graph rendered inside the device callback; `Node::Limiter` = master limiter (look-ahead 1.5 ms, release 120 ms) |
| `src/engine.rs` | control side: graph operations, tracks, meters |
| `src/audio.rs` | PortAudio through `libloading` (ASIO / WASAPI / DirectSound / MME), second devices with clock-drift correction, NULL test device |
| `src/track.rs`, `src/dsp.rs`, `src/rec.rs`, `src/ring.rs` | decoding (symphonia), BPM / peaks, filters, reverb, WAV writer, lock-free rings |
| `src/server.rs` | HTTP + WebSocket server (127.0.0.1 only) |
| `build.rs`, `res/` | Windows resources: icon, version, manifest (`windres`); `res/djm800.icns` = macOS icon |
| `java/src/djm/` | the window: `Main` (frame, bars, tabs), `Rig` (painted CDJ / DJM faces, repaints only what changed), `App` (rig logic), `EN` (engine link), `Dev` (devices, recordings), `Midi` (MIDI + keyboard mapping), `Store` (settings), `UI` (theme), `Json`, `TestPort` (automation port for the tests) |
| `installer/djm800.nsi` | NSIS installer (per-user, Russian); `README.in.txt`, `LICENSES.in.txt` = texts shipped with the program |
| `ui/` | HTML panel of version 11 (only for `--browser`) |
| `third_party/` | prebuilt PortAudio 19.7: `libportaudio64bit-asio.dll` (Windows, ASIO) and `libportaudio.dylib` (macOS, Core Audio, x86_64 + arm64); licence in `installer/LICENSES.in.txt` |
| `installer/mac/` | `Info.plist` templates and the texts shipped in the macOS package |
| `tools/` | `setup_cross.sh` (Rust + llvm-mingw), `setup_java.sh` (JDK for Linux, Windows jmods, NSIS), `build_java.sh`, `build_installer.sh`, `make_icon.py`, `build_ui.py` |
| `tests/` | `jrun_all.sh`: 74 checks of the Java window + engine under Xvfb (`j1.py`, `j2.py`, `j3.py`); `jrun_wine.sh`: the same against the Windows package under Wine; `run_all.sh`: checks of the HTML panel |

## Build (on Linux, no root)

Needs `curl`, `unzip`, `python3` and Wine (`wine` on PATH; it runs the installer compiler `makensis.exe`).

```
bash tools/setup_cross.sh && bash tools/setup_java.sh      # once: toolchains into ~/.cache/rs and ~/.cache/jv
. tools/env.sh && cargo test                     # 14 unit tests
bash tools/build_java.sh && cargo build && bash tests/jrun_all.sh
bash tools/build_installer.sh
```

`build_installer.sh` writes `DJM800-Setup-x64.exe`, `DJM800-Portable-x64.zip` and the program folder `pkg/` into `$OUT`
(default `/tmp/dist12`). The Windows Java runtime is made with `jlink` (modules `java.base`, `java.desktop`).

On Windows: `cargo build --release` (MSVC or gnullvm target), `javac --release 17 -encoding UTF-8 -d classes java\src\djm\*.java` +
`jar --create --file djm800.jar --main-class djm.Main -C classes . -C java\res .`, `jlink` from a JDK 21, then
`makensis /DSRC=<program folder> installer\djm800.nsi`. This Windows route has not been tried.

## macOS version (Core Audio)

`DJM800 DJ App.app`: `Contents/MacOS/DJM800` (engine, `LSUIElement` — no window of its own), `Contents/Frameworks/libportaudio.dylib`,
`Contents/Resources/app/djm800.jar`, `Contents/runtime/Contents/Home` (Temurin 21 for macOS, `jlink`). The engine starts
`java` with `-Xdock:name` / `-Xdock:icon`, so the window owns the Dock icon. Data: `~/Library/Application Support/DJM800`,
recordings: `~/Music/DJM800 Recordings`.

Core Audio (PortAudio host API 5) is treated like ASIO: inputs and outputs of the main device run in one callback; other
devices are separate streams coupled with clock-drift correction; streams are opened with `PaMacCoreStreamInfo` /
`paMacCorePro` (the chosen rate and buffer are set on the device), with a fallback to the shared mode; channel names and
the buffer range come from `PaMacCore_GetChannelName` / `PaMacCore_GetBufferSizeRange`.

Built on Linux without a Mac, Xcode or Apple's SDK (Zig as the linker through `cargo-zigbuild`):

```
bash tools/setup_mac.sh      # once: Rust targets, zig + cargo-zigbuild, Temurin for macOS, libportaudio.dylib
bash tools/build_mac.sh      # -> ~/.cache/mac/dist/DJM800-macOS-arm64.zip, DJM800-macOS-x64.zip
bash tests/jrun_mac.sh       # 26 checks of the macOS parts on Linux (bundle layout, Core Audio logic against tests/fakepa in FAKEPA_MODE=mac)
```

The package is not signed with a Developer ID (users remove the quarantine flag: `xattr -dr com.apple.quarantine <app>`).
**It has never been started on a real Mac**: launch, real Core Audio, Gatekeeper, the microphone prompt, the Dock icon,
Retina and CoreMIDI are unverified.

## Start animation and icon (12.5.1)

- `res/splash.gif` (9 frames, 120 ms each) is the start animation, `res/icon-src.png` (512 × 512) the icon. `tools/make_icon.py`
  turns the picture into `res/djm800.ico`, `res/djm800.icns`, the window icons, the installer pictures and the Android
  launcher icons, and lays the frames of the GIF out as one PNG (grid of 3 columns): `java/res/djm/splash.png` and
  `assets/splash.png` of the APK. The programs draw the frames themselves; no GIF decoder is involved.
- Desktop (`java/src/djm/Splash.java`): a small undecorated window in the middle of the screen. The program is built as
  soon as the first frame is painted; its window is shown when the animation has run twice (2160 ms) or at a click.
  `--no-splash` (after `--` on the command line of the launcher) starts without it; `--splash N` plays it N times (tests).
  With `--test-port` there is no animation unless `--splash` is given.
- Android (`MainActivity.SplashView`): a view above everything on a fresh start of the app (not after a rotation), white
  background, two rounds or a touch. The theme's window background is white so that Android's own start picture matches.
  Compiled, never run on a device.
- Tests: `tests/j9.py` (two phases).

## Key, loudness, tags; whole folders on Android (12.5)

- **Analysis** (`src/analysis.rs`, no new dependency). Key: Goertzel filters on 48 semitones from C3, folded to 12 pitch
  classes and correlated with 24 key profiles; the result is a key (`Am`), its Camelot code (`8A`) and a confidence
  0…1 (below 0.05 the interfaces put a `?` after the key). Loudness: integrated LUFS after ITU-R BS.1770-4
  (K-weighting, 400 ms blocks, gates at −70 LUFS and −10 LU) and the sample peak in dBFS.
- **Tags**: title, artist, album, genre, year, BPM and key are read from ID3v2, Vorbis comments, MP4 atoms and RIFF INFO.
  A key tag may be written as `Am`, `A minor`, `F#m`, `Hm`, Camelot `8A` or Open Key `1m`. The measured key and tempo
  are the main values; a tag that differs is shown beside them in brackets. A BPM tag is used only when no tempo was
  measured. ReplayGain tags are not read.
- **Engine**: `meta` of a track carries `key`, `camelot`, `keyConf`, `lufs`, `peakDb`, `tags`, `an: 2`.
  `POST /track?name=…&only=1` analyses without keeping the sound; `POST /lib/open?key=K&analyse=1[&only=1]` analyses a
  stored file again (used for libraries written by 12.4).
- **Interfaces**: the desktop table has the columns `# | Трек | BPM | Тональность | LUFS | Длина | Дека`; the panel shows
  the same in the row text. Tracks kept by 12.4 have no key or loudness: the button «Анализ: N» fills them in, one by one,
  without keeping decoded sound; a track is also analysed in full when it is loaded into a deck.
- **Android**: «+ ПАПКА» opens the system folder chooser (`ACTION_OPEN_DOCUMENT_TREE`); the sound files of the folder and
  its sub-folders (8 levels, at most 5000 files) are listed through `DocumentsContract` and handed to the page.
  «+ ADD» now opens the system file picker (`ACTION_OPEN_DOCUMENT` with `EXTRA_ALLOW_MULTIPLE`). In a desktop browser
  «+ ПАПКА» uses `<input webkitdirectory>`. A line «Добавление: n из N» shows the progress.
- **Not verified**: the key detector was checked on synthetic chord progressions only, not on real music; the Android
  choosers were compiled but never run on a device; the loudness is shown only — no automatic gain.
- Tests: `tests/j8.py` (window, two phases), `tests/t8.py` (panel), four unit tests in `src/analysis.rs`.

## Playlists, kept library, bounded memory (12.4)

- **Playlists** in the Library tab (create, rename, delete, add tracks, order, remove); TRACK SEARCH steps inside the shown list.
- **The library is kept between starts** with the analysis of every track (BPM, length, first sound, waveform), so a known
  file is never analysed again. Java window: `library.json` beside `settings.json`, tracks referenced by path and checked
  by size + modification time (`java/src/djm/Lib.java`). HTML panel / Android: the page cannot reopen a file, so the engine
  keeps a copy of every added file in `<data dir>/panel-library` (`POST /track?keep=1`, `/lib/open`, `/lib/drop`,
  `/lib/doc`, `/lib/info`; `ui/src/library.js`).
- **Decoded sound is bounded.** Up to 12.3 every library track stayed decoded in the engine (two channels of f32, about
  100 MB per five minutes) without any limit; a large library exhausted the memory. Now: the tracks on the decks plus the
  most recently used ones up to a budget (default 1024 MB, Android 512 MB); any other track is decoded again without
  analysis (`meta=0`) when it is loaded into a deck, while the deck keeps playing.
- A panic inside an audio block no longer leaves the output silent until restart (poisoned lock is taken back; counter
  `faults` in the status).
- Tests: `tests/j7.py` (Java window, two phases), `tests/t7.py` (HTML panel, restarts its own engine),
  `tests/soak_memory.py` (24 five-minute tracks: engine stays near the budget instead of 2.4 GB).

## Jog settings (12.3)

Two knobs per deck replace JOG ADJUST: **JOG SENS** (1 % … 40 % of tempo per unit of wheel speed, unit = 33⅓ rpm) and
**JOG ACCEL** (0 … 3). Pitch bend of a playing deck = `SENS · v · (1 + ACCEL · |v|)`, limited to ±60 %. SENS fully right
with ACCEL fully left is the behaviour of 12.2. Both are kept between starts and can be MIDI-mapped; scratch and search
are unchanged. Nothing else differs from 12.2. Tests: `tests/j6.py` (Java window), `tests/t6.py` (HTML panel).

## Remote control, network MIDI, Android (12.2)

- **Remote**: tab "Remote / Net MIDI" in the window. Switch "Remote" on, open `http://<computer>:8850/` on a phone or
  tablet in the same network (or use the Android app), enter the PIN. Up to 4 remotes, multi-touch. Nothing listens
  on the network until it is switched on. `src/net.rs`, `ui/remote.html`, `java/src/djm/Remote.java`.
- **Network MIDI**: the engine accepts RTP-MIDI (AppleMIDI) sessions, default port 5004, announced by mDNS; messages
  go where those of a hardware controller go (MIDI Learn works).
- **Android app** (`android/`, Android 8.0+, arm64-v8a / armeabi-v7a): the same Rust engine as a library inside the app
  (`src/jni.rs`), sound through AAudio (`src/aaudio.rs`: low-latency mode, exclusive when granted, reopen on
  disconnect), the engine's own page in a WebView in phone mode (`ui/src/phone.js`), and a "remote for the computer"
  mode. Build: `bash tools/setup_android.sh` once, then `bash tools/build_android.sh` (no Gradle).
- Checks: `bash tests/all.sh` runs everything. The Android parts are checked on Linux only: AAudio against a stand-in
  built with the real `AAudio.h` (`tests/fakeaaudio`), JNI on a desktop JVM, the screen in mobile Chromium.
  **No Android device or emulator was available: the app has never been started on real hardware.**

## Not verified here (no Windows, no sound card)

Real Windows 10 / 11, real ASIO / WASAPI hardware, a real MIDI controller, display scaling above 100 %. The Windows
package and the installer were run under Wine with the real PortAudio DLL on the NULL device only.

## Licences

The code of this project is under the [MIT](LICENSE) licence. It does not cover the third-party parts that are
stored in the repository or shipped in the installer; they keep their own licences.

Third-party parts: see [installer/LICENSES.in.txt](installer/LICENSES.in.txt). Pioneer, DJM-800 and CDJ-1000MK3 are
trademarks of their owners; this program is an independent work and is not affiliated with them.
