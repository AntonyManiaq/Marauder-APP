#!/bin/bash
# The engine built as a library (cargo build --features jni) is loaded by a desktop JVM through the same Engine.java
# that the Android app uses; AAudio is the stand-in tests/fakeaaudio.  tests/jni1.sh
set -e
cd "$(dirname "$0")/.."; . tools/env.sh
JDK=${JDK:-$HOME/.cache/jv/jdk-linux}; [ -x $JDK/bin/javac ] || JDK=$(dirname $(dirname $(readlink -f $(which javac))))
NDK=$HOME/.cache/android-ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/include
W=/tmp/jn; rm -rf $W; mkdir -p $W/cls $W/inc/aaudio $W/out
cargo build --features jni --lib 2>&1 | grep -E "^(warning|error)|-->" || true
[ -f $NDK/aaudio/AAudio.h ] && cp $NDK/aaudio/AAudio.h $W/inc/aaudio/
gcc -O2 -Wall -shared -fPIC -I$W/inc -o $W/libaaudio.so tests/fakeaaudio/fakeaaudio.c -lpthread -lm
$JDK/bin/javac -encoding UTF-8 -d $W/cls android/src/com/djm800/app/Engine.java tests/jni/JniCheck.java
cd tests
DJM800_AAUDIO=$W/libaaudio.so FAKEAA_DIR=$W/out python3 jni1.py $JDK/bin/java $W/cls $CARGO_TARGET_DIR/debug $W
