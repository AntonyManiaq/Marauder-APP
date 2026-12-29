#!/bin/bash
# run.sh <script.py> [keep]  — starts engine (NULL device) + Java window under Xvfb with data dir /tmp/ba/cfg, runs the script, quits
R=/home/user/Marauder-APP-15.3; T=/tmp/ba
BIN=$HOME/.cache/rs/target-12.5/debug/djm800; JAVA=$HOME/.cache/jv/jdk-linux/bin/java
[ "$2" = keep ] || rm -rf $T/cfg $T/rec
mkdir -p $T/cfg $T/rec
cd $R
setsid xvfb-run -a -s "-screen 0 1760x1040x24" "$BIN" --null --port 8815 --rec-dir $T/rec --data-dir $T/cfg --java "$JAVA" --ui-jar java/out/djm800.jar $DJM_OPTS -- --settings $T/cfg/settings.json --test-port 8915 --splash 0 > $T/app.log 2>&1 &
PID=$!
cd $T; PYTHONPATH=$R/tests python3 $1; RC=$?
PYTHONPATH=$R/tests python3 - <<'PY'
from jlib import J
try: J(port=8915, wait=3)("quit")
except Exception as e: print("quit:", e)
PY
for i in $(seq 1 60); do kill -0 $PID 2>/dev/null || break; sleep 0.25; done
kill -0 $PID 2>/dev/null && { echo "STILL RUNNING -> kill"; kill -TERM -$PID 2>/dev/null; }
grep -n "Exception\|Error" $T/cfg/ui.log 2>/dev/null | head -5
exit $RC
