#!/bin/bash
# Builds everything for Windows x64 on Linux:
#   $OUT/pkg/                     — the program folder (DJM800.exe, DLL, app\, runtime\, README, LICENSES)
#   $OUT/DJM800-Setup-x64.exe     — installer (NSIS, compiled by makensis.exe under Wine)
#   $OUT/DJM800-Portable-x64.zip  — the same folder as an archive + source code
# Needs: tools/setup_cross.sh (Rust + llvm-mingw), tools/setup_java.sh (JDK Linux + Windows jmods + NSIS),
#        and Wine ("wine" on PATH, or a portable build in ~/.cache/rs/wine) to run makensis.exe.
# PortAudio DLL: third_party/libportaudio64bit-asio.dll (another file: PA_DLL=<file>).
set -e
cd "$(dirname "$0")/.."; ROOT=$PWD
. tools/env.sh
OUT=${OUT:-/tmp/dist12}; JV=$HOME/.cache/jv; PA_DLL=${PA_DLL:-$ROOT/third_party/libportaudio64bit-asio.dll}
VERSION=$(grep -m1 '^version' Cargo.toml | cut -d'"' -f2)
# four numbers for the version resource: 15.3.0-browser-alpha.2 -> 15.3.0.2, beta.N -> 100+N, rc.N -> 200+N, release -> 1000
VERNUM=$(python3 -c "
import re,sys; v=sys.argv[1]; b=v.split('-')[0]; m=re.search(r'(alpha|beta|rc)\.(\d+)$', v)
print(b+'.'+str({'alpha':0,'beta':100,'rc':200}[m.group(1)]+int(m.group(2)) if m else 1000 if '-' not in v else 0))" "$VERSION")
[ -f "$PA_DLL" ] || { echo "no PortAudio DLL: $PA_DLL"; exit 1; }
rm -rf "$OUT"; mkdir -p "$OUT/pkg/app"; PKG=$OUT/pkg

echo "== engine (Rust, Windows x64)"
cargo build --release --target x86_64-pc-windows-gnullvm 2>&1 | tail -1
cp "$CARGO_TARGET_DIR/x86_64-pc-windows-gnullvm/release/djm800.exe" "$PKG/DJM800.exe"
cp "$PA_DLL" "$PKG/libportaudio64bit-asio.dll"

echo "== window (Java)"
bash tools/build_java.sh | tail -1
cp java/out/djm800.jar "$PKG/app/"

echo "== Java runtime for Windows (jlink)"
# 15.3 (audit W-2): not --strip-debug. On a Linux host it also runs objcopy over the Windows launchers; java.exe and
# javaw.exe then lose a part of the file (their signature) and Windows may refuse them. Only the Java classes are stripped.
"$JV/jdk-linux/bin/jlink" --module-path "$JV/jdk-win/jmods" --add-modules java.base,java.desktop \
  --strip-java-debug-attributes --no-header-files --no-man-pages --compress zip-9 --output "$PKG/runtime"
rm -f "$PKG/runtime/bin/keytool.exe"

echo "== texts"
python3 - "$PKG" <<'PY'
import sys
for src, dst in (("installer/README.in.txt", "README.txt"), ("installer/LICENSES.in.txt", "LICENSES.txt")):
    s = open(src, encoding="utf-8").read().replace("\r\n", "\n").replace("\n", "\r\n")
    open(sys.argv[1] + "/" + dst, "w", encoding="utf-8-sig", newline="").write(s)
PY

echo "== installer (NSIS under Wine)"
W() { echo "Z:$(echo "$1" | sed 's|/|\\|g')"; }
(cd installer && wine "$JV/nsis/makensis.exe" /V2 /INPUTCHARSET UTF8 "/DSRC=$(W "$PKG")" "/DOUT=$(W "$OUT/DJM800-Setup-x64.exe")" "/DVERSION=$VERSION" "/DVERNUM=$VERNUM" djm800.nsi 2>&1 | grep -v "^ALSA" | tail -15)
wineserver -k 2>/dev/null || true
[ -f "$OUT/DJM800-Setup-x64.exe" ] || { echo "the installer was not built"; exit 1; }

echo "== portable archive with the source code"
P=$OUT/zip/DJM800-DJ-App; mkdir -p "$P"; cp -r "$PKG"/. "$P/"; mkdir -p "$P/source"
cp -r Cargo.toml Cargo.lock build.rs README.md README.en.md docs src res ui java installer tools tests third_party android "$P/source/"
rm -f "$P/source/android/"*.keystore "$P/source/android/"*.jks
if [ -f LICENSE ]; then cp LICENSE "$P/source/"; fi
rm -rf "$P/source/java/out" "$P/source/tests/__pycache__" "$P/source/tests/fakepa/"*.so* "$P/source/tools/__pycache__"
(cd "$OUT/zip" && python3 - <<'PY'
import os, zipfile
with zipfile.ZipFile("../DJM800-Portable-x64.zip", "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for d, _, fs in sorted(os.walk("DJM800-DJ-App")):
        for f in sorted(fs): z.write(os.path.join(d, f))
PY
)
rm -rf "$OUT/zip"
ls -la "$OUT"/*.exe "$OUT"/*.zip; du -sh "$PKG"
echo BUILD-INSTALLER-DONE
