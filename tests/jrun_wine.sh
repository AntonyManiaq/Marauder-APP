#!/bin/bash
# Runs Java-window tests against the WINDOWS package under Wine:  jrun_wine.sh PKG_DIR j1.py [j2.py ...]
# (DJM800.exe + bundled Windows Java runtime + NULL device; needs tools/env.sh for the Wine variables)
cd "$(dirname "$0")/.."
. tools/env.sh
PKG=$1; shift
T=/tmp/jt; ALL=0
[ -f /tmp/media/wrongtag.mp3 ] || python3 tests/make_media.py
# a test may carry options: j3.py+keep (keep the settings of the run before), j3.py+keep+p2 (phase 2 of j3.py)
for SPEC in "$@"; do
  TEST=${SPEC%%+*}; PH=1; JOPTS=""
  case "$SPEC" in *+p0*) PH=0;; *+p2*) PH=2;; *+p3*) PH=3;; *+p4*) PH=4;; esac        # 15.3: j10.py has four phases, j11.py starts at 0
  export J3_PHASE=$PH J6_PHASE=$PH J7_PHASE=$PH J8_PHASE=$PH J9_PHASE=$PH J10_PHASE=$PH J11_PHASE=$PH
  case "$SPEC" in *+keep*) ;; *) rm -rf $T/rec $T/cfg;; esac
  case "$SPEC" in *+j8old*) python3 -c "import json; json.dump(json.load(open('/tmp/jt/j8-old.json'))['S'], open('/tmp/jt/cfg/library.json','w'))"; rm -f /tmp/jt/cfg/collection.json /tmp/jt/cfg/collection.json.bak /tmp/jt/cfg/collection.wave;; esac   # 12.5: a library as 12.4 saved it
  case "$SPEC" in *+cut*) python3 -c "p='/tmp/jt/cfg/collection.json'; d=open(p,'rb').read(); open(p,'wb').write(d[:len(d)*2//3])";; esac    # 15.3: the collection file is cut in the middle
  case "$SPEC" in *+junk*) for f in collection.json collection.json.bak; do echo 'not a library' > $T/cfg/$f; done;; esac                    # ... or not usable at all
  [ "$TEST" = j9.py ] && { [ $J9_PHASE = 1 ] && JOPTS="--splash 40" || JOPTS="--splash 2"; }      # 12.5.1: the start animation (tests run without it otherwise)
  mkdir -p $T/rec $T/cfg; rm -f $T/out.wav
  rm -rf $T/fb; mkdir -p $T/fb
  (cd "$PKG" && setsid xvfb-run -a -s "-screen 0 1760x1040x24 -fbdir $T/fb" wine DJM800.exe --null --port 8811 --rec-dir 'Z:\tmp\jt\rec' --data-dir 'Z:\tmp\jt\cfg' --dump 'Z:\tmp\jt\out.wav' -- --settings 'Z:\tmp\jt\cfg\settings.json' --test-port 8911 $JOPTS > $T/engine.out 2>&1 &)
  J_WAIT=150 J_WINE=1 python3 tests/$TEST; RC=$?
  python3 - <<'PY'
import sys; sys.path.insert(0, 'tests')
from jlib import J
try: J(wait=3)("quit")
except Exception as e: print("quit:", e)
PY
  for i in $(seq 1 60); do ss -ltn 2>/dev/null | grep -q "127.0.0.1:8811 " || break; sleep 0.25; done
  if ss -ltn 2>/dev/null | grep -q "127.0.0.1:8811 "; then echo "  FAIL the engine is still running 15 s after the window was closed"; RC=1; else echo "  ok   window closed -> DJM800.exe ended by itself"; fi
  grep -q "Exception\|Error" $T/cfg/ui.log 2>/dev/null && { echo "  FAIL Java errors in ui.log:"; grep -v "process group affinity" $T/cfg/ui.log | head -20; RC=1; }
  wineserver -k 2>/dev/null; sleep 2
  [ $RC = 0 ] || ALL=1
done
[ $ALL = 0 ] && echo "WINE: ALL PASS" || echo "WINE: HAS FAILURES"
exit $ALL
