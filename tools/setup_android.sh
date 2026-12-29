#!/bin/bash
# Tools for building the Android version on Linux (no root, no Android Studio, no Gradle):
#   Android NDK r27c - only its compiler, linker and system headers / libraries  -> ~/.cache/android-ndk
#   Rust std for aarch64-linux-android and armv7-linux-androideabi                -> ~/.cache/rs
#   Android build-tools 34 (aapt2, d8, zipalign, apksigner) and android.jar 34    -> ~/.cache/android-sdk
# Needs tools/setup_cross.sh (Rust) and tools/setup_java.sh (JDK) to be run before.
set -u
cd "$(dirname "$0")/.."
. tools/env.sh
N=$HOME/.cache/android-ndk; SDK=$HOME/.cache/android-sdk; REPO=https://dl.google.com/android/repository
P=toolchains/llvm/prebuilt/linux-x86_64
if [ ! -x $N/$P/bin/clang ]; then
  mkdir -p $N && cd $N
  curl -fsSL --retry 3 -m 1700 -o ndk.zip $REPO/android-ndk-r27c-linux.zip || { echo "NDK download failed"; exit 1; }
  ls -l ndk.zip
  unzip -q -o ndk.zip "android-ndk-r27c/$P/bin/*" "android-ndk-r27c/$P/lib/*" "android-ndk-r27c/$P/sysroot/*" "android-ndk-r27c/source.properties" -x "*/python3/*" "*/lib/python3*" "*/x86_64-linux-android/*" "*/i686-linux-android/*" "*/riscv64-linux-android/*" "*/lib/clang/*/lib/linux/*x86*" "*/lib/clang/*/lib/linux/*i686*" "*/lib/clang/*/lib/linux/*riscv*"
  mv android-ndk-r27c/* . && rmdir android-ndk-r27c; rm -f ndk.zip
  cd - >/dev/null
fi
rustup target add aarch64-linux-android armv7-linux-androideabi 2>&1 | tail -1
if [ ! -x "$SDK/bt/android-14/aapt2" ]; then
  mkdir -p "$SDK/bt"; curl -fsSL "$REPO/build-tools_r34-linux.zip" -o "$SDK/bt.zip" && unzip -q -o "$SDK/bt.zip" -d "$SDK/bt"; rm -f "$SDK/bt.zip"
fi
if [ ! -f "$SDK/plat/android-34/android.jar" ]; then
  mkdir -p "$SDK/plat"; curl -fsSL "$REPO/platform-34-ext7_r03.zip" -o "$SDK/plat.zip" && unzip -q -o "$SDK/plat.zip" 'android-34/android.jar' -d "$SDK/plat"; rm -f "$SDK/plat.zip"
fi
cat $N/source.properties | head -2
ls $N/$P/bin | grep -c . ; ls $N/$P/bin/aarch64-linux-android26-clang $N/$P/bin/armv7a-linux-androideabi26-clang $N/$P/sysroot/usr/include/aaudio/AAudio.h
rustup target list --installed | grep android
ls -l "$SDK/bt/android-14/aapt2" "$SDK/plat/android-34/android.jar" | awk '{print $5, $NF}'
du -sh $N
echo ANDROID-SETUP-DONE
