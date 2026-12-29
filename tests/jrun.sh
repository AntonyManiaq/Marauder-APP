#!/bin/bash
# Runs one Java-window test: jrun.sh j1.py [keep]   (engine with the NULL device + Java window under Xvfb)
# "keep" keeps the settings and recordings of the previous run (for tests of what survives a restart).
cd "$(dirname "$0")/.."
T=/tmp/jt; BIN=${DJM_BIN:-$HOME/.cache/rs/target-12.5/debug/djm800}; JAVA=${DJM_JAVA:-$HOME/.cache/jv/jdk-linux/bin/java}
[ "$2" = keep ] || rm -rf $T/rec $T/cfg
mkdir -p $T/rec $T/cfg; rm -f $T/out.wav
[ -f /tmp/media/wrongtag.mp3 ] || python3 tests/make_media.py
rm -rf $T/fb; mkdir -p $T/fb         # the screen of Xvfb as a file (tests/j9.py reads what is really shown)
setsid xvfb-run -a -s "-screen 0 1760x1040x24 -fbdir $T/fb" "$BIN" --null --port 8811 --rec-dir $T/rec --data-dir $T/cfg --dump $T/out.wav --java "$JAVA" --ui-jar java/out/djm800.jar $DJM_OPTS -- --settings $T/cfg/settings.json --test-port 8911 $DJM_JOPTS > $T/engine.out 2>&1 &
PID=$!
python3 tests/$1; RC=$?
# closing the window must end the engine by itself
python3 - <<'PY'
import sys; sys.path.insert(0, 'tests')
from jlib import J
try: J(wait=3)("quit")
except Exception as e: print("quit:", e)
PY
for i in $(seq 1 40); do kill -0 $PID 2>/dev/null || break; sleep 0.25; done
if kill -0 $PID 2>/dev/null; then echo "  FAIL the engine is still running 10 s after the window was closed"; kill -TERM -$PID 2>/dev/null; RC=1; else echo "  ok   window closed -> the engine ended by itself"; fi
grep -q "Exception\|Error" $T/cfg/ui.log 2>/dev/null && { echo "  FAIL Java errors in ui.log:"; head -20 $T/cfg/ui.log; RC=1; }
exit $RC
