#!/bin/bash
# Android app (APK) without Gradle / Android Studio:
#   cargo (engine as libdjm800_engine.so for arm64-v8a and armeabi-v7a, NDK linker) -> aapt2 -> javac -> d8 -> zipalign -> apksigner
# Needs tools/setup_android.sh (NDK, Rust std for Android, build-tools, android.jar).
#   tools/build_android.sh            everything
#   tools/build_android.sh native     only the engine libraries
#   tools/build_android.sh apk        only the packaging (the libraries must be built)
# Result: $OUT/DJM800-Android.apk (OUT defaults to /tmp/dist-android).
set -euo pipefail
cd "$(dirname "$0")/.."; ROOT=$PWD
. tools/env.sh
STAGE=${1:-all}
OUT=${OUT:-/tmp/dist-android}
NDK=$HOME/.cache/android-ndk/toolchains/llvm/prebuilt/linux-x86_64
SDK=${ANDROID_SDK_CACHE:-$HOME/.cache/android-sdk}
BT=$SDK/bt/android-14; JAR=$SDK/plat/android-34/android.jar
API=26                                   # Android 8.0: the first version with AAudio
VERSION=$(sed -n 's/^version = "\(.*\)"/\1/p' Cargo.toml | head -1)
WORK=${WORK:-/tmp/djm-apk}
[ -x $NDK/bin/clang ] || { echo "NDK not found - run tools/setup_android.sh"; exit 1; }
#       Rust target               ABI folder    NDK compiler prefix
ABIS="aarch64-linux-android:arm64-v8a:aarch64-linux-android
armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi"

if [ "$STAGE" = all ] || [ "$STAGE" = native ]; then
  python3 tools/build_ui.py >/dev/null
  for row in $ABIS; do
    IFS=: read -r T ABI PRE <<<"$row"
    U=$(echo "$T" | tr 'a-z-' 'A-Z_')
    export CARGO_TARGET_${U}_LINKER=$NDK/bin/${PRE}${API}-clang
    # 16 KB memory pages (new Android devices) need this alignment; older devices are not affected
    export CARGO_TARGET_${U}_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,--build-id=none"
    export CC_$(echo "$T" | tr '-' '_')=$NDK/bin/${PRE}${API}-clang AR_$(echo "$T" | tr '-' '_')=$NDK/bin/llvm-ar
    echo "== engine for $ABI"
    cargo build --release --lib --target "$T" 2>&1 | grep -E "^(warning|error)|Finished|-->" || true
    SO=$CARGO_TARGET_DIR/$T/release/libdjm800_engine.so
    [ -f "$SO" ] || { echo "BUILD FAILED: $SO"; exit 1; }
    mkdir -p "$WORK/lib/$ABI"
    $NDK/bin/llvm-strip --strip-unneeded -o "$WORK/lib/$ABI/libdjm800_engine.so" "$SO"
    ls -l "$WORK/lib/$ABI/libdjm800_engine.so" | awk '{print $5, $NF}'
  done
  echo BUILD-ANDROID-NATIVE-DONE
fi

if [ "$STAGE" = all ] || [ "$STAGE" = apk ]; then
  JDK=${JDK:-$HOME/.cache/jv/jdk-linux}; [ -x "$JDK/bin/javac" ] || JDK=$(dirname "$(dirname "$(readlink -f "$(which javac)")")")
  [ -x "$BT/aapt2" ] && [ -f "$JAR" ] || { echo "Android build-tools / android.jar not found - run tools/setup_android.sh"; exit 1; }
  for row in $ABIS; do IFS=: read -r T ABI PRE <<<"$row"; [ -f "$WORK/lib/$ABI/libdjm800_engine.so" ] || { echo "no engine library for $ABI - run the native stage"; exit 1; }; done
  rm -rf "$WORK/res" "$WORK/classes" "$WORK/dex" "$WORK"/*.apk "$WORK/res.zip"; mkdir -p "$WORK/res" "$WORK/classes" "$WORK/dex" "$OUT"
  cp -r android/res/. "$WORK/res/"
  rm -rf "$WORK/assets"; python3 tools/make_icon.py android "$WORK/res" "$WORK/assets" >/dev/null       # icons + the frames of the start animation
  sed "s/android:versionName=\"[^\"]*\"/android:versionName=\"$VERSION\"/; s/android:versionCode=\"[^\"]*\"/android:versionCode=\"$(echo "$VERSION" | awk -F. '{print $1*1000+$2*100+$3}')\"/" android/AndroidManifest.xml > "$WORK/AndroidManifest.xml"
  "$BT/aapt2" compile --dir "$WORK/res" -o "$WORK/res.zip"
  "$BT/aapt2" link -o "$WORK/base.apk" -I "$JAR" --manifest "$WORK/AndroidManifest.xml" --min-sdk-version $API --target-sdk-version 34 -A "$WORK/assets" "$WORK/res.zip"
  "$JDK/bin/javac" --release 8 -Xlint:-options -encoding UTF-8 -classpath "$JAR" -d "$WORK/classes" $(find android/src -name '*.java') 2>&1 | grep -v "^Note:" || true
  [ -f "$WORK/classes/com/djm800/app/MainActivity.class" ] || { echo "JAVA BUILD FAILED"; exit 1; }
  python3 tools/strip_mp.py "$WORK/classes"            # javac 21+ and d8 of build-tools 34 do not get along otherwise
  "$JDK/bin/java" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api $API --lib "$JAR" --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')
  (cd "$WORK/dex" && zip -q -j "$WORK/base.apk" classes.dex)
  (cd "$WORK" && zip -q -r "$WORK/base.apk" lib)                      # compressed; Android unpacks them at install time
  "$BT/zipalign" -f -p 4 "$WORK/base.apk" "$WORK/aligned.apk"
  KS=android/debug.keystore      # one fixed key: a new build installs over the old one without uninstalling
  if [ ! -f "$KS" ]; then
    "$JDK/bin/keytool" -genkeypair -keystore "$KS" -storepass android -keypass android -alias djm800 -keyalg RSA -keysize 2048 -validity 10000 \
      -dname "CN=DJM-800 DJ App, O=DJM-800 DJ App contributors" >/dev/null 2>&1
  fi
  APK="$OUT/DJM800-Android.apk"
  "$JDK/bin/java" -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --ks-key-alias djm800 \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true --out "$APK" "$WORK/aligned.apk"
  rm -f "$APK.idsig"
  "$JDK/bin/java" -jar "$BT/lib/apksigner.jar" verify --verbose --min-sdk-version $API "$APK" | head -5
  "$BT/zipalign" -c -p 4 "$APK" && echo "zipalign: OK"
  "$BT/aapt2" dump badging "$APK" | grep -E "^package|sdkVersion|targetSdk|application-label:|launchable-activity|native-code|uses-permission" || true
  unzip -l "$APK" | grep -E "lib/|classes.dex|AndroidManifest|assets/|ic_launcher" | awk '{print $1, $4}'
  ls -l "$APK" | awk '{print $5, $NF}'
  echo BUILD-ANDROID-DONE
fi
