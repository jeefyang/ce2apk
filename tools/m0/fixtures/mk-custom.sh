#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../../.." && pwd)"
SDK=/d/android_sdk; BT="$SDK/build-tools/35.0.1"; AJ="$SDK/platforms/android-35/android.jar"
JDK="/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot"; JAVA="$JDK/bin/java"; JAVAC="$JDK/bin/javac"
FIX="$ROOT/tools/m0/fixtures"; SRC="$FIX/custom"; OUT="$FIX/custom.apk"
B="$ROOT/tools/m0/build/fixture-custom"; rm -rf "$B"; mkdir -p "$B/classes" "$B/dex"
"$BT/aapt2.exe" link -o "$B/base.apk" --manifest "$SRC/AndroidManifest.xml" -I "$AJ"
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" -d "$B/classes" $(find "$SRC/src" -name '*.java')
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$AJ" --min-api 24 --output "$B/dex" $(find "$B/classes" -name '*.class')
/c/Python313/python.exe - "$B" <<'PY'
import sys, zipfile, os
b=sys.argv[1]; z=zipfile.ZipFile(os.path.join(b,'base.apk')); dst=os.path.join(b,'with-dex.apk')
with zipfile.ZipFile(dst,'w') as o:
    for it in z.infolist(): o.writestr(it, z.read(it.filename))
    o.write(os.path.join(b,'dex','classes.dex'), 'classes.dex')
PY
"$BT/zipalign.exe" -p -f 4 "$B/with-dex.apk" "$B/aligned.apk"
"$JAVA" -jar "$BT/lib/apksigner.jar" sign --ks "$ROOT/tools/m0/ce2apk.jks" --ks-pass pass:android --key-pass pass:android --out "$OUT" "$B/aligned.apk"
echo "OK -> $OUT"
