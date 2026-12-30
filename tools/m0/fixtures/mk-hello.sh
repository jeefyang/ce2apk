#!/usr/bin/env bash
# 构建正向测试夹具 hello.apk：
#   - 没有 android:name  → 走「插入属性」分支（Axml 的核心路径）
#   - 没有 native 库
#   - 有一个可启动 Activity（装上去能看到界面 / 看日志）
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
SDK="${SDK:-/d/android_sdk}"
BT="${BT:-$SDK/build-tools/35.0.1}"
AJ="${AJ:-$SDK/platforms/android-35/android.jar}"
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVA="$JDK/bin/java"; JAVAC="$JDK/bin/javac"

FIX="$ROOT/tools/m0/fixtures"
HELLO="$FIX/hello"
OUT="$FIX/hello.apk"
case "${OSTYPE:-}" in msys*|cygwin*) _EXE=".exe" ;; *) _EXE="" ;; esac
AAPT2="${AAPT2:-$BT/aapt2$_EXE}"
ZIPALIGN="${ZIPALIGN:-$BT/zipalign$_EXE}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$BT/lib/apksigner.jar}"
PY="${PY:-}"; if [ -z "$PY" ]; then for c in python3 python; do command -v "$c" >/dev/null 2>&1 && { PY="$c"; break; }; done; fi
[ -n "$PY" ] || { echo "找不到 python（可用 PY=... 指定）" >&2; exit 2; }
B="$ROOT/tools/m0/build/fixture-hello"
rm -rf "$B"; mkdir -p "$B/classes" "$B/dex"

echo "== aapt2 link"
"$AAPT2" link -o "$B/base.apk" --manifest "$HELLO/AndroidManifest.xml" -I "$AJ"

echo "== javac + d8"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" -d "$B/classes" \
  $(find "$HELLO/src" -name '*.java')
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$AJ" --min-api 24 \
  --output "$B/dex" $(find "$B/classes" -name '*.class')

echo "== 把 classes.dex 塞进 base.apk"
"$PY" - "$B" <<'PY'
import sys, zipfile, shutil, os
b = sys.argv[1]
src = os.path.join(b, 'base.apk')
dst = os.path.join(b, 'with-dex.apk')
zin = zipfile.ZipFile(src)
with zipfile.ZipFile(dst, 'w') as zout:
    for it in zin.infolist():
        data = zin.read(it.filename)
        zout.writestr(it, data)          # 保留原压缩方式
    zout.write(os.path.join(b, 'dex', 'classes.dex'), 'classes.dex')
print('   entries:', len(zipfile.ZipFile(dst).infolist()))
PY

echo "== zipalign + sign"
KS="$ROOT/tools/m0/ce2apk.jks"
if [ ! -f "$KS" ]; then
  "$JDK/bin/keytool" -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias ce2apk -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=CE2APK, O=CE2APK, C=CN" >/dev/null 2>&1
fi
"$ZIPALIGN" -p -f 4 "$B/with-dex.apk" "$B/aligned.apk"
"$JAVA" -jar "$APKSIGNER_JAR" sign \
  --ks "$ROOT/tools/m0/ce2apk.jks" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$B/aligned.apk"

"$JAVA" -jar "$APKSIGNER_JAR" verify "$OUT" && echo "OK -> $OUT"
ls -l "$OUT"
