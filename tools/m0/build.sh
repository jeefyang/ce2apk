#!/usr/bin/env bash
# M0：构建 payload dex + 打包工具（PC 侧验证用）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SDK=/d/android_sdk
BT="$SDK/build-tools/35.0.1"
AJ="$SDK/platforms/android-35/android.jar"
JDK="/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot"
JAVA="$JDK/bin/java"
JAVAC="$JDK/bin/javac"

M0="$ROOT/tools/m0"
BUILD="$M0/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/payload-classes" "$BUILD/payload-dex" "$BUILD/classes"

echo "== [1/3] compile payload (Boot + core + ui)"
# payload/java/src：Boot / core（Native、ValueFormat）
# payload/android/lib/src/main/java/com/ce2apk/ui：面板 UI（纯代码，无资源）
#   —— payload/android 里那份 Boot.java 与 core 拷贝不参与（与 payload/java 重复）
UI_SRC="$ROOT/payload/android/lib/src/main/java/com/ce2apk/ui"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" \
  -d "$BUILD/payload-classes" \
  $(find "$ROOT/payload/java/src" -name '*.java') \
  $(find "$UI_SRC" -name '*.java')

echo "== [2/3] d8 -> payload.dex"
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --lib "$AJ" --min-api 21 \
  --output "$BUILD/payload-dex" \
  $(find "$BUILD/payload-classes" -name '*.class')
mv "$BUILD/payload-dex/classes.dex" "$BUILD/payload.dex"
ls -l "$BUILD/payload.dex"

echo "== [3/3] compile PatchTool / Axml"
"$JAVAC" -encoding UTF-8 -d "$BUILD/classes" $(find "$M0/src" -name '*.java')
echo "OK -> $BUILD"
