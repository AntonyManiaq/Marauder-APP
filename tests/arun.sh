#!/bin/bash
# Android sound path on Linux: engine + stand-in libaaudio.so + HTML panel (headless Chromium).  tests/arun.sh
set -e
cd "$(dirname "$0")/.."; . tools/env.sh
BIN=${DJM_BIN:-$CARGO_TARGET_DIR/debug/djm800}
NDK=$HOME/.cache/android-ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include
rm -rf /tmp/aa; mkdir -p /tmp/aa/inc/aaudio /tmp/aa/out /tmp/aa/rec
[ -f $NDK/aaudio/AAudio.h ] && cp $NDK/aaudio/AAudio.h /tmp/aa/inc/aaudio/          # the real header, when the NDK is installed
gcc -O2 -Wall -shared -fPIC -I/tmp/aa/inc -o /tmp/aa/libaaudio.so tests/fakeaaudio/fakeaaudio.c -lpthread -lm
[ -f /tmp/media/sine1k.wav ] || python3 tests/make_media.py
(cd /tmp/aa && DJM800_AAUDIO=/tmp/aa/libaaudio.so DJM800_AAUDIO_DEVICES="N|48000|96;D|7|o|4|USB DJ Interface;D|8|i|2|USB DJ Interface;D|3|o|2|Наушники" FAKEAA_DIR=/tmp/aa/out \
  exec "$BIN" --no-ui --keep --port 8870 --rec-dir /tmp/aa/rec --data-dir /tmp/aa >/tmp/aa/log 2>&1) & P=$!
trap "kill $P 2>/dev/null" EXIT
sleep 1.2; cd tests
R=0
DJM_URL=http://127.0.0.1:8870/ python3 a1.py || R=1
DJM_URL=http://127.0.0.1:8870/ python3 a2.py || R=1
exit $R
