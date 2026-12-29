#!/bin/bash
# Tools for building the Java interface and the Windows installer (no root needed), into ~/.cache/jv:
#   jdk-linux/  Temurin 21 for Linux  (javac, jar, jlink)
#   jdk-win/    Temurin 21 for Windows (its jmods -> the runtime that is shipped; same version as jdk-linux)
#   nsis/       NSIS 3 (makensis.exe, run under Wine from ~/.cache/rs/wine)
set -u
D=$HOME/.cache/jv; mkdir -p $D; cd $D
get() { curl -fsSL --retry 3 -m 900 -o "$2" "$1" && echo "got $2 $(stat -c %s "$2")" || { echo "FAILED $1"; return 1; }; }
if [ ! -x jdk-linux/bin/jlink ]; then
  get "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse" jl.tar.gz && mkdir -p jdk-linux && tar xzf jl.tar.gz -C jdk-linux --strip-components=1 && rm jl.tar.gz
fi
if [ ! -d jdk-win/jmods ]; then
  get "https://api.adoptium.net/v3/binary/latest/21/ga/windows/x64/jdk/hotspot/normal/eclipse" jw.zip && rm -rf jw && mkdir jw && unzip -q jw.zip -d jw && rm -rf jdk-win && mv jw/* jdk-win && rm -rf jw jw.zip
fi
if [ ! -f nsis/makensis.exe ]; then
  get "https://sourceforge.net/projects/nsis/files/NSIS%203/3.10/nsis-3.10.zip/download" nsis.zip && rm -rf ns && mkdir ns && unzip -q nsis.zip -d ns && rm -rf nsis && mv ns/* nsis && rm -rf ns nsis.zip
fi
jdk-linux/bin/java -version 2>&1 | head -1; cat jdk-win/release 2>/dev/null | grep JAVA_VERSION=; ls jdk-win/jmods 2>/dev/null | wc -l; ls nsis/makensis.exe nsis/Contrib/Language\ files/Russian.nlf 2>&1
[ -x jdk-linux/bin/jlink ] && [ -d jdk-win/jmods ] && [ -f nsis/makensis.exe ] && echo JAVA-SETUP-DONE || echo JAVA-SETUP-INCOMPLETE
