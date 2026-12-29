#!/bin/bash
# Builds the macOS version on Linux (no Mac, no Xcode, no Apple SDK):
#   $OUT/DJM800-macOS-arm64.zip   Apple Silicon      $OUT/DJM800-macOS-x64.zip   Intel
#   each: folder with "DJM800 DJ App.app" (engine + PortAudio/Core Audio + Java window + Java runtime), README, LICENSES
# Needs: tools/setup_cross.sh, tools/setup_java.sh, tools/setup_mac.sh.   One architecture only: ARCHS=arm64 (or x64).
# The result is NOT signed with an Apple developer certificate and was never started here: Linux cannot run it.
set -e
cd "$(dirname "$0")/.."; ROOT=$PWD
. tools/env.sh
export PYTHONPATH=$HOME/.cache/mac/py${PYTHONPATH:+:$PYTHONPATH} PATH=$HOME/.cache/mac/py/bin:$PATH
export MACOSX_DEPLOYMENT_TARGET=11.0          # the Java runtime (Temurin 21) needs macOS 11 as well
OUT=${OUT:-$HOME/.cache/mac/dist}; JV=$HOME/.cache/jv; ARCHS=${ARCHS:-arm64 x64}
VERSION=$(grep -m1 '^version' Cargo.toml | cut -d'"' -f2)
PA=${PA_DYLIB:-$ROOT/third_party/libportaudio.dylib}
[ -f "$PA" ] || { echo "no PortAudio library: $PA (run tools/setup_mac.sh)"; exit 1; }
[ -f res/djm800.icns ] || python3 tools/make_icon.py
rm -rf "$OUT"; mkdir -p "$OUT"

echo "== window (Java)"
bash tools/build_java.sh | tail -1

for A in $ARCHS; do
  case $A in
    arm64) TRIPLE=aarch64-apple-darwin; MARCH=arm64; ARCHNAME="Apple Silicon (arm64)";;
    x64)   TRIPLE=x86_64-apple-darwin;  MARCH=x86_64; ARCHNAME="Intel (x86_64)";;
    *) echo "unknown architecture $A"; exit 1;;
  esac
  [ -d "$JV/jdk-mac-$A/jmods" ] || { echo "no Java for macOS $A (run tools/setup_mac.sh)"; exit 1; }
  TOP=$OUT/$A/DJM800-DJ-App-macOS-$A; APP="$TOP/DJM800 DJ App.app"; C="$APP/Contents"
  mkdir -p "$C/MacOS" "$C/Frameworks" "$C/Resources/app" "$C/runtime/Contents/MacOS"

  echo "== engine (Rust, macOS $A)"
  cargo zigbuild --release --target $TRIPLE 2>&1 | grep -v "xcrun\|^  |\|= note\|= help\|^$\|generated 1 warning" | tail -2
  cp "$CARGO_TARGET_DIR/$TRIPLE/release/djm800" "$C/MacOS/DJM800"; chmod 755 "$C/MacOS/DJM800"
  # the shipped library holds both architectures: take the one of this package (a plain byte copy of that part, so the
  # code signature inside the arm64 part stays valid)
  python3 tools/macho.py thin "$PA" $MARCH "$C/Frameworks/libportaudio.dylib"; chmod 644 "$C/Frameworks/libportaudio.dylib"
  cp java/out/djm800.jar "$C/Resources/app/"; cp res/djm800.icns "$C/Resources/"

  echo "== Java runtime for macOS $A (jlink)"
  # no --strip-debug here: the native files must stay byte for byte as Adoptium signed them
  "$JV/jdk-linux/bin/jlink" --module-path "$JV/jdk-mac-$A/jmods" --add-modules java.base,java.desktop \
    --strip-java-debug-attributes --no-header-files --no-man-pages --compress zip-9 --output "$C/runtime/Contents/Home"
  rm -f "$C/runtime/Contents/Home/bin/keytool"
  cp "$C/runtime/Contents/Home/lib/libjli.dylib" "$C/runtime/Contents/MacOS/libjli.dylib"     # as jpackage lays the runtime out

  echo "== bundle texts"
  python3 - "$TOP" "$C" "$VERSION" "$ARCHNAME" <<'PY'
import sys
top, c, ver, arch = sys.argv[1:5]
sub = lambda s: s.replace("@VERSION@", ver).replace("@MINOS@", "11.0").replace("@ARCHNAME@", arch)
rd = lambda p: open(p, encoding="utf-8").read()
open(c + "/Info.plist", "w", encoding="utf-8").write(sub(rd("installer/mac/Info.plist.in")))
open(c + "/runtime/Contents/Info.plist", "w", encoding="utf-8").write(sub(rd("installer/mac/Runtime-Info.plist.in")))
open(c + "/PkgInfo", "w").write("APPL????")
open(top + "/README.txt", "w", encoding="utf-8").write(sub(rd("installer/mac/README.in.txt")))
open(top + "/LICENSES.txt", "w", encoding="utf-8").write(sub(rd("installer/mac/LICENSES.in.txt")))
import plistlib
for p in (c + "/Info.plist", c + "/runtime/Contents/Info.plist"): plistlib.load(open(p, "rb"))       # must be well-formed
PY

  echo "== checks"
  python3 tools/macho.py check-app "$APP" $MARCH
  for f in "$C/MacOS/DJM800" "$C/runtime/Contents/Home/bin/java" "$C/runtime/Contents/Home/lib/jspawnhelper"; do [ -x "$f" ] || { echo "not executable: $f"; exit 1; }; done

  echo "== archive"
  python3 - "$OUT/$A" "DJM800-DJ-App-macOS-$A" "$OUT/DJM800-macOS-$A.zip" <<'PY'
import os, stat, sys, zipfile
base, top, out = sys.argv[1:4]
# a zip that keeps what macOS needs: the "executable" bits and the symbolic links
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for d, dirs, files in os.walk(os.path.join(base, top)):
        dirs.sort()
        for name in sorted(dirs) + sorted(files):
            p = os.path.join(d, name); rel = os.path.relpath(p, base); st = os.lstat(p)
            if stat.S_ISLNK(st.st_mode):
                zi = zipfile.ZipInfo(rel); zi.create_system = 3; zi.external_attr = (stat.S_IFLNK | 0o755) << 16
                z.writestr(zi, os.readlink(p))
            elif stat.S_ISDIR(st.st_mode):
                zi = zipfile.ZipInfo(rel + "/"); zi.create_system = 3; zi.external_attr = ((stat.S_IFDIR | 0o755) << 16) | 0x10
                z.writestr(zi, b"")
            else:
                zi = zipfile.ZipInfo.from_file(p, rel); zi.create_system = 3; zi.compress_type = zipfile.ZIP_DEFLATED
                zi.external_attr = (stat.S_IFREG | (0o755 if st.st_mode & 0o111 else 0o644)) << 16
                with open(p, "rb") as f: z.writestr(zi, f.read(), compresslevel=9)
PY
  du -sh "$APP" | sed 's/^/   /'
done
ls -l "$OUT"/*.zip
echo BUILD-MAC-DONE
