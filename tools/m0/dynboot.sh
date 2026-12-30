#!/usr/bin/env bash
# 动态 Bootstrap：生成一个 extends <目标 Application> 的 Boot 类，编译成 dex
#   用法：dynboot.sh <target.application.Class> <out.dex>
#
# 关键点（codex 评审）：目标类只作为「编译期桩」放进 --classpath，
# 绝不能把桩也打进产物 dex，否则会和 APK 里真正的那个类重复定义。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# 路径均可用环境变量覆盖（run.sh 会把同一套 SDK/BT/AJ/JDK 传进来）
SDK="${SDK:-/d/android_sdk}"
BT="${BT:-$SDK/build-tools/35.0.1}"
AJ="${AJ:-$SDK/platforms/android-35/android.jar}"
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVA="$JDK/bin/java"; JAVAC="$JDK/bin/javac"

TARGET="${1:?usage: dynboot.sh <targetClass> <out.dex>}"
OUT="${2:?usage: dynboot.sh <targetClass> <out.dex>}"
W="$(mktemp -d "${TMPDIR:-/tmp}/ce2apk-dyn.XXXXXX")"
trap 'rm -rf "$W"' EXIT
mkdir -p "$W/stub-src" "$W/stub-classes" "$W/boot-src" "$W/boot-classes" "$W/dex"

PKG="${TARGET%.*}"
CLS="${TARGET##*.}"

[[ $TARGET =~ ^([a-zA-Z_$][a-zA-Z0-9_$]*\.)+[a-zA-Z_$][a-zA-Z0-9_$]*$ ]] || {
  echo "Invalid target: $TARGET" >&2
  exit 2
}
stub="$W/stub-src/$CLS.java"
printf 'package %s; public class %s extends android.app.Application {}\n' "$PKG" "$CLS" > "$stub"
compile=("$JAVAC" -encoding UTF-8 -source 8 -target 8)
"${compile[@]}" -classpath "$AJ" -d "$W/stub-classes" "$stub"

src="$ROOT/payload/java/src"
ui="$ROOT/payload/android/lib/src/main/java/com/ce2apk/ui"
sed "s/public class Boot extends Application/public class Boot extends $TARGET/" \
  "$src/com/ce2apk/Boot.java" > "$W/boot-src/Boot.java"
mapfile -d '' sources < <(find "$src" -name '*.java' ! -name Boot.java -print0)
cpArg="$AJ:$W/stub-classes"
if [[ $OSTYPE == msys* ]]; then
  cpArg="$(cygpath -m "$AJ");$(cygpath -m "$W/stub-classes")"
fi
"${compile[@]}" -classpath "$cpArg" -d "$W/boot-classes" \
  "$W/boot-src/Boot.java" "${sources[@]}" "$ui"/*.java

# Use a single jar to keep Windows command lines short.
"$JDK/bin/jar" cf "$W/program.jar" -C "$W/boot-classes" .
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$AJ" --min-api 21 \
  --classpath "$W/stub-classes" --output "$W/dex" "$W/program.jar"
dex="$W/dex/classes.dex"
[[ ! -e "$W/dex/classes2.dex" ]] || exit 3
"$JAVAC" -encoding UTF-8 -d "$W" "$ROOT/tools/m0/src/com/ce2apk/m0/DexInfo.java"
"$JAVA" -cp "$W" com.ce2apk.m0.DexInfo "$dex" list > "$W/classes"
parent="L${TARGET//.//};"
for cls in Boot ui/Overlay core/Native; do
  grep -F "Lcom/ce2apk/$cls;  flags=" "$W/classes" | grep '^Lcom/ce2apk/'
done
grep '^Lcom/ce2apk/Boot;' "$W/classes" | grep -Fq "super=$parent"
if grep -Fq "$parent  flags=" "$W/classes"; then
  echo "Unexpected stub: $parent" >&2
  exit 3
fi
mkdir -p "$(dirname "$OUT")"
cp "$dex" "$OUT"
echo "[dyn] Boot extends $TARGET -> $OUT ($(stat -c%s "$OUT") bytes)"
