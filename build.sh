#!/bin/bash
# usage: build.sh <jdk25> <minecraft.jar> <libs dir, with the Mod Menu jar> <baritone.jar> <out.jar>
set -e
cd "$(dirname "$0")"; rm -rf out; mkdir out
"$1/bin/javac.exe" -nowarn --release 25 -proc:none -d out -cp "$2;$3/*;$4" src/flattener/*.java
cp src/fabric.mod.json out/
"$1/bin/jar.exe" cf "$5" -C out .
rm -rf out
