#!/usr/bin/env bash
set -euo pipefail
export PATH="/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot/bin:$PATH"
cd "$(dirname "$0")/.."
m=../../tools/m0
bt=/d/android_sdk/build-tools/35.0.1
android=/d/android_sdk/platforms/android-35/android.jar
out=out/m9
CE2_OUT="$PWD/$out" CE2_SMOKE=1 bash build.sh x86_64
mkdir -p "$out"
javac -encoding UTF-8 --release 8 -cp "$android" -d "$out" smoke/Boot.java ../java/src/com/ce2apk/core/Native.java
java -cp "$bt/lib/d8.jar" com.android.tools.r8.D8 --min-api 24 --lib "$android" --output "$out" "$out/com/ce2apk/Boot.class" "$out/com/ce2apk/core/Native.class"
java -cp "$m/build/classes" com.ce2apk.m0.PatchTool patch "$m/fixtures/hello.apk" "$out/raw.apk" "$out/classes.dex" com.ce2apk.Boot "$out"/libscan-x86_64.so
java -jar "$bt/lib/apksigner.jar" sign --ks "$m/ce2apk.jks" --ks-pass pass:android --key-pass pass:android --out "$out/hello.apk" "$out/raw.apk"
bash "$m/verify.sh" "$out/hello.apk" com.ce2apk.hello | tee "$out/log"
grep -q 'm8_snap=.* PASS' "$out/log"
grep -q 'm9_sigguard=true' "$out/log"
grep -q 'm9_guard_fault=ok' "$out/log"
