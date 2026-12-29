#!/bin/bash
# Tools for building the macOS version on Linux (no root needed):
#   Rust std for aarch64-apple-darwin and x86_64-apple-darwin          -> ~/.cache/rs
#   zig (linker with its own libSystem stubs) + cargo-zigbuild (pip)   -> ~/.cache/mac/py
#   Temurin 21 for macOS arm64 / x64 (their jmods -> shipped runtimes) -> ~/.cache/jv/jdk-mac-arm64, jdk-mac-x64
#   libportaudio.dylib (universal: x86_64 + arm64, Core Audio)         -> third_party/ (only if it is not there yet)
# Needs tools/setup_cross.sh and tools/setup_java.sh to be run before.
set -u
cd "$(dirname "$0")/.."; ROOT=$PWD
. tools/env.sh
rustup target add aarch64-apple-darwin x86_64-apple-darwin 2>&1 | tail -2
M=$HOME/.cache/mac; mkdir -p $M
if [ ! -x $M/py/bin/cargo-zigbuild ]; then
  python3 -m pip install -q --target $M/py ziglang cargo-zigbuild 2>&1 | tail -2
fi
D=$HOME/.cache/jv; mkdir -p $D; cd $D
get() { curl -fsSL --retry 3 -m 900 -o "$2" "$1" && echo "got $2 $(stat -c %s "$2")" || { echo "FAILED $1"; return 1; }; }
for A in arm64:aarch64 x64:x64; do
  N=${A%%:*}; API=${A##*:}
  if [ ! -d jdk-mac-$N/jmods ]; then
    get "https://api.adoptium.net/v3/binary/latest/21/ga/mac/$API/jdk/hotspot/normal/eclipse" jm.tar.gz && rm -rf jm && mkdir jm && tar xzf jm.tar.gz -C jm && rm -rf jdk-mac-$N && mv jm/*/Contents/Home jdk-mac-$N && rm -rf jm jm.tar.gz
  fi
done
cd "$ROOT"
if [ ! -f third_party/libportaudio.dylib ]; then
  mkdir -p third_party
  get "https://github.com/spatialaudio/portaudio-binaries/raw/master/libportaudio.dylib" third_party/libportaudio.dylib
fi
rustup target list --installed | grep apple
PYTHONPATH=$M/py python3 -m ziglang version
ls -l $M/py/bin/cargo-zigbuild third_party/libportaudio.dylib
for N in arm64 x64; do grep JAVA_VERSION= $D/jdk-mac-$N/release; ls $D/jdk-mac-$N/jmods | wc -l; done
grep JAVA_VERSION= $D/jdk-linux/release
echo MAC-SETUP-DONE
