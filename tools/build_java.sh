#!/bin/bash
# Compiles the Java window -> java/out/djm800.jar   (JDK from tools/setup_java.sh, or JAVA_BIN=<folder with javac and jar>)
set -e
cd "$(dirname "$0")/.."
JB=${JAVA_BIN:-$HOME/.cache/jv/jdk-linux/bin}
rm -rf java/out && mkdir -p java/out/classes
"$JB/javac" --release 17 -encoding UTF-8 -Xlint:all,-serial,-options -d java/out/classes java/src/djm/*.java
cp -r java/res/. java/out/classes/
printf 'Main-Class: djm.Main\nImplementation-Title: DJM-800 DJ App\nImplementation-Version: %s\n' "$(grep -m1 '^version' Cargo.toml | cut -d'"' -f2)" > java/out/manifest.txt
"$JB/jar" --create --file java/out/djm800.jar --manifest java/out/manifest.txt -C java/out/classes .
ls -l java/out/djm800.jar
