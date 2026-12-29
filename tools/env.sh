# source this file: environment for building (see setup_cross.sh)
export RUSTUP_HOME=$HOME/.cache/rs/rustup CARGO_HOME=$HOME/.cache/rs/cargo
export PATH=$CARGO_HOME/bin:$HOME/.cache/rs/llvm-mingw/bin:$PATH
export CARGO_TARGET_X86_64_PC_WINDOWS_GNULLVM_LINKER=x86_64-w64-mingw32-clang
export CARGO_TARGET_DIR=$HOME/.cache/rs/target-12.5
export WIN_TARGET=x86_64-pc-windows-gnullvm
# optional: Wine (portable build, no root) to smoke-test the .exe on Linux
export WINEPREFIX=$HOME/.cache/rs/wineprefix WINEDEBUG=-all WINEDLLOVERRIDES="mscoree,mshtml=" 
export PATH=$HOME/.cache/rs/wine/bin:$PATH
