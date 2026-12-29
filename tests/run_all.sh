#!/bin/bash
# Host tests of the DJM800 engine + panel (Linux, headless Chromium through Playwright).
#   unit tests of the DSP / graph / decks .................. cargo test
#   t1, t2, t5: panel + engine on the NULL device ........... the sound the device "receives" is written to a WAV and measured
#   t3, t4: panel + engine + tests/fakepa ................... a stand-in for PortAudio built against the real portaudio.h
# Needs: tools/env.sh (Rust), python3 with playwright + numpy, gcc, /tmp/media (made by tests/make_media.py).
set -e
cd "$(dirname "$0")/.."; . tools/env.sh
cargo build 2>&1 | tail -1; cargo test 2>&1 | grep "test result"
BIN=$CARGO_TARGET_DIR/debug/djm800
gcc -O2 -Wall -shared -fPIC -Itests/fakepa -o tests/fakepa/libportaudio.so.2 tests/fakepa/fakepa.c -lpthread -lm
python3 tests/make_media.py
rm -rf /tmp/nl /tmp/fk; mkdir -p /tmp/nl /tmp/fk/out /tmp/fk/rec /tmp/rs-rec
cp $BIN /tmp/nl/; cp $BIN tests/fakepa/libportaudio.so.2 /tmp/fk/
(cd /tmp/nl && exec ./djm800 --null --no-ui --keep --port 8800 --data-dir /tmp/nl/data --rec-dir /tmp/rs-rec --dump /tmp/rs-dump.wav >/tmp/nl/log 2>&1) & P1=$!
(cd /tmp/fk && FAKEPA_DIR=/tmp/fk/out exec ./djm800 --no-ui --keep --port 8820 --data-dir /tmp/fk/data --rec-dir /tmp/fk/rec >/tmp/fk/log 2>&1) & P2=$!
trap "kill $P1 $P2 2>/dev/null || true" EXIT
sleep 1.5; cd tests; R=0
for T in t1 t2 t5 t6; do python3 $T.py > /tmp/$T.log 2>&1 || R=1; tail -1 /tmp/$T.log; done
DJM_URL=http://127.0.0.1:8820/ DJM_LIB=/tmp/fk/data/panel-library python3 t3.py > /tmp/t3.log 2>&1 || R=1; tail -1 /tmp/t3.log
python3 t4.py > /tmp/t4.log 2>&1 || R=1; tail -1 /tmp/t4.log
# t7 and t8 start their own engines: stop the two above first and drop their output (the sound dump grows in /tmp by 16 MB a minute)
kill $P1 $P2 2>/dev/null || true; wait $P1 $P2 2>/dev/null || true; rm -rf /tmp/rs-dump.wav /tmp/nl /tmp/fk /tmp/rs-rec
DJM_BIN=$BIN python3 t7.py > /tmp/t7.log 2>&1 || R=1; tail -1 /tmp/t7.log     # 12.4: playlists, kept library, memory budget (own engine, port 8830)
rm -rf /tmp/t7
DJM_BIN=$BIN python3 t8.py > /tmp/t8.log 2>&1 || R=1; tail -1 /tmp/t8.log     # 12.5: key, loudness, tags, a whole folder (own engine, port 8831)
[ $R = 0 ] && echo "ALL TESTS PASS" || echo "SOME TESTS FAILED (see /tmp/t*.log)"; exit $R
