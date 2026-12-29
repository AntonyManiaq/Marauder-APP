#!/bin/bash
# The macOS parts of the program, checked on Linux (a Mac is not needed and not replaced by this):
#   - the program is started from a folder laid out like the macOS application bundle
#     (<name>.app/Contents/MacOS, Frameworks, Resources/app, runtime/Contents/Home), without --java / --ui-jar;
#   - PortAudio is tests/fakepa in the mode FAKEPA_MODE=mac: one host API "Core Audio", built against the real pa_mac_core.h;
#   - the Java window runs with -Ddjm.os=mac (macOS texts, settings folder ~/Library/Application Support/DJM800).
# What it cannot check: Core Audio itself, the code signature, Gatekeeper, the microphone permission, the Dock.
cd "$(dirname "$0")/.."
T=/tmp/jm; BIN=${DJM_BIN:-$HOME/.cache/rs/target-12.5/debug/djm800}; JHOME=${DJM_JAVA_HOME:-$HOME/.cache/jv/jdk-linux}
gcc -O2 -Wall -shared -fPIC -Itests/fakepa -o tests/fakepa/libportaudio.so.2 tests/fakepa/fakepa.c -lpthread -lm || exit 1
[ -f /tmp/media/sine1k.wav ] || python3 tests/make_media.py
rm -rf $T; A="$T/DJM800 DJ App.app/Contents"
mkdir -p "$A/MacOS" "$A/Frameworks" "$A/Resources/app" "$A/runtime/Contents" $T/out $T/home $T/rec
cp "$BIN" "$A/MacOS/DJM800"; cp tests/fakepa/libportaudio.so.2 "$A/Frameworks/"; cp java/out/djm800.jar "$A/Resources/app/"; ln -s "$JHOME" "$A/runtime/Contents/Home"
DD="$T/home/Library/Application Support/DJM800"
FAKEPA_MODE=mac FAKEPA_DIR=$T/out DJM800_JAVA_OPTS="-Ddjm.os=mac -Duser.home=$T/home" setsid xvfb-run -a -s "-screen 0 1760x1040x24" \
  "$A/MacOS/DJM800" --port 8831 --rec-dir $T/rec --data-dir "$DD" -- --test-port 8911 > $T/engine.out 2>&1 &
PID=$!
python3 tests/j4.py; RC=$?
python3 - <<'PY'
import sys; sys.path.insert(0, 'tests')
from jlib import J
try: J(wait=3)("quit")
except Exception as e: print("quit:", e)
PY
for i in $(seq 1 40); do kill -0 $PID 2>/dev/null || break; sleep 0.25; done
if kill -0 $PID 2>/dev/null; then echo "  FAIL the engine is still running 10 s after the window was closed"; kill -TERM -$PID 2>/dev/null; RC=1; else echo "  ok   window closed -> the engine ended by itself"; fi
grep -q "Exception\|Error" "$DD/ui.log" 2>/dev/null && { echo "  FAIL Java errors in ui.log:"; head -20 "$DD/ui.log"; RC=1; }
[ $RC = 0 ] && echo "MAC PARTS: ALL PASS" || echo "MAC PARTS: HAS FAILURES"
exit $RC
