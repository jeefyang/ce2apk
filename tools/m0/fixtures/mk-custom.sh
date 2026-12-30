#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
SDK="${SDK:-/d/android_sdk}"; BT="${BT:-$SDK/build-tools/35.0.1}"; AJ="${AJ:-$SDK/platforms/android-35/android.jar}"
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"; JAVA="$JDK/bin/java"; JAVAC="$JDK/bin/javac"
FIX="$ROOT/tools/m0/fixtures"; SRC="$FIX/custom"; OUT="$FIX/custom.apk"
case "${OSTYPE:-}" in msys*|cygwin*) _EXE=".exe" ;; *) _EXE="" ;; esac
AAPT2="${AAPT2:-$BT/aapt2$_EXE}"
ZIPALIGN="${ZIPALIGN:-$BT/zipalign$_EXE}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$BT/lib/apksigner.jar}"
PY="${PY:-}"; if [ -z "$PY" ]; then for c in python3 python; do command -v "$c" >/dev/null 2>&1 && { PY="$c"; break; }; done; fi
[ -n "$PY" ] || { echo "找不到 python（可用 PY=... 指定）" >&2; exit 2; }
B="$ROOT/tools/m0/build/fixture-custom"; rm -rf "$B"; mkdir -p "$B/classes" "$B/dex"
"$AAPT2" link -o "$B/base.apk" --manifest "$SRC/AndroidManifest.xml" -I "$AJ"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" -d "$B/classes" $(find "$SRC/src" -name '*.java')
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$AJ" --min-api 24 --output "$B/dex" $(find "$B/classes" -name '*.class')
"$PY" - "$B" <<'PY'
import sys, zipfile, os
b=sys.argv[1]; z=zipfile.ZipFile(os.path.join(b,'base.apk')); dst=os.path.join(b,'with-dex.apk')
with zipfile.ZipFile(dst,'w') as o:
    for it in z.infolist(): o.writestr(it, z.read(it.filename))
    o.write(os.path.join(b,'dex','classes.dex'), 'classes.dex')
PY
"$ZIPALIGN" -p -f 4 "$B/with-dex.apk" "$B/aligned.apk"
"$JAVA" -jar "$APKSIGNER_JAR" sign --ks "$ROOT/tools/m0/ce2apk.jks" --ks-pass pass:android --key-pass pass:android --out "$OUT" "$B/aligned.apk"
echo "OK -> $OUT"
