#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
SDK="${SDK:-/d/android_sdk}"
BT="${BT:-$SDK/build-tools/35.0.1}"
AJ="$SDK/platforms/android-35/android.jar"
T=patcher/core/test
B="$T/build"
mkdir -p "$B"
W=$(mktemp -d "$B/run.XXXXXX")
cleanup() {
    case "$(cd "$W" && pwd -P)" in
        "$(cd "$B" && pwd -P)"/run.??????) rm -rf -- "$W" ;;
    esac
}
trap cleanup EXIT
mkdir "$W/classes" "$W/stub" "$W/payload"
JAVA="$JDK/bin/java"
JAVAC="$JDK/bin/javac"
"$JAVAC" --release 8 -encoding UTF-8 -d "$W/classes" patcher/core/src/com/ce2apk/patcher/*.java "$T/PatcherTest.java"

# Compile the customized Boot against the fixture, keeping MyApp out of the payload.
"$JAVAC" -encoding UTF-8 -cp "$AJ" -d "$W/stub" tools/m0/fixtures/custom/src/com/ce2apk/custom/MyApp.java
sed 's/Boot extends Application/Boot extends com.ce2apk.custom.MyApp/' payload/java/src/com/ce2apk/Boot.java > "$W/Boot.java"
sep=:
if [[ "$OSTYPE" == msys* ]]; then sep=';'; AJ=$(cygpath -m "$AJ"); fi
"$JAVAC" -encoding UTF-8 --release 8 -cp "$AJ$sep$W/stub" -d "$W/payload" "$W/Boot.java" \
    payload/java/src/com/ce2apk/core/*.java payload/android/lib/src/main/java/com/ce2apk/ui/*.java
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$AJ" --min-api 24 \
    --classpath "$W/stub" --output "$W" $(find "$W/payload" -name '*.class')
jar="$BT/lib/apksigner.jar"
if [[ "$OSTYPE" == msys* ]]; then jar=$(cygpath -m "$jar"); fi
N=$("$JAVA" -Dfile.encoding=UTF-8 "-Dce2apk.apksigner=$jar" -cp "$W/classes" com.ce2apk.patcher.PatcherTest "$W" "$B" | tr -d '\r')
for apk in "$B/out.apk" "$B/custom-out.apk"; do
    "$BT/zipalign" -c -P 16 4 "$apk"
    echo "$apk zipalign -c -P 16 4 OK"
    "$JAVA" -jar "$jar" verify --min-sdk-version 23 --verbose "$apk" > "$W/verify"
    for v in 1 2 3; do grep -q "^Verified using v$v scheme .*: true" "$W/verify"; done
    grep -E '^Verifies|^Verified using v[123] scheme' "$W/verify"
    "$BT/aapt2" dump xmltree "$apk" --file AndroidManifest.xml | grep 'android:name.*com.ce2apk.Boot'
done
echo "Patcher 自测：$N 通过 / 0 失败"
