#!/bin/bash
# Every automated check, one line of result each (about 15 minutes). Logs: /tmp/all-*.log
cd "$(dirname "$0")/.."; . tools/env.sh; RC=0
run() { local name=$1; shift; if "$@" > /tmp/all-$name.log 2>&1; then echo "OK    $name: $(grep -E 'ALL PASS|test result|passed' /tmp/all-$name.log | tail -1 | cut -c1-110)"; else RC=1; echo "FAIL  $name (see /tmp/all-$name.log): $(grep -E '^FAIL|FAILED|panicked' /tmp/all-$name.log | head -3 | cut -c1-200)"; fi; }
python3 tools/build_ui.py >/dev/null
cargo build 2>&1 | grep -E "^(warning|error)" && RC=1
bash tools/build_java.sh >/dev/null 2>&1
run engine-unit      cargo test
run engine-network   python3 tests/n1.py
run html-panel       bash tests/run_all.sh
run android-audio    bash tests/arun.sh
run android-jni      bash tests/jni1.sh
run java-window      bash tests/jrun_all.sh
run java-window-mac  bash tests/jrun_mac.sh
run large-library    bash tests/jbig.sh 20000        # 15.3: browser with 20 000 tracks (50 000: bash tests/jbig.sh 50000)
[ $RC = 0 ] && echo "EVERYTHING PASSES" || echo "THERE ARE FAILURES"
exit $RC
