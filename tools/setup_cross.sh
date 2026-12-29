#!/bin/bash
# Build environment for cross-compiling the Windows 10 x64 exe on Linux (no root needed).
# Installs: Rust stable + std for x86_64-pc-windows-gnullvm, and the llvm-mingw toolchain (clang + lld + mingw-w64, UCRT).
set -e
export RUSTUP_HOME=$HOME/.cache/rs/rustup CARGO_HOME=$HOME/.cache/rs/cargo
mkdir -p $HOME/.cache/rs && cd $HOME/.cache/rs
if [ ! -x $CARGO_HOME/bin/cargo ]; then
  curl -sSf -o rustup-init https://static.rust-lang.org/rustup/dist/x86_64-unknown-linux-gnu/rustup-init && chmod +x rustup-init
  ./rustup-init -y --no-modify-path --profile minimal --default-toolchain stable -t x86_64-pc-windows-gnullvm
fi
if [ ! -d llvm-mingw ]; then
  TAG=$(curl -sIL -o /dev/null -w '%{url_effective}' https://github.com/mstorsjo/llvm-mingw/releases/latest | sed 's|.*/||')
  URL=https://github.com$(curl -sL https://github.com/mstorsjo/llvm-mingw/releases/expanded_assets/$TAG | grep -o '/mstorsjo/[^"]*ucrt-ubuntu-[0-9.]*-x86_64.tar.xz' | head -1)
  echo "llvm-mingw: $URL"; curl -sSL -o llvm-mingw.tar.xz "$URL" && mkdir llvm-mingw && tar -xJf llvm-mingw.tar.xz -C llvm-mingw --strip-components=1 && rm llvm-mingw.tar.xz
fi
$CARGO_HOME/bin/rustc --version; $CARGO_HOME/bin/rustup target list --installed; ls llvm-mingw/bin | grep -c . ; echo SETUP-DONE
