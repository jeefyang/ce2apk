#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
SDK="${SDK:-${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/d/android_sdk}}}"
BT="${BT:-$SDK/build-tools/35.0.1}"
sep=:
jar="$BT/lib/apksigner.jar"
if [[ "$OSTYPE" == msys* ]]; then
    sep=';'
    jar=$(cygpath -m "$jar")
fi
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
work_cp="$work"
if [[ "$OSTYPE" == msys* ]]; then
    work_cp=$(cygpath -m "$work")
fi
"$JDK/bin/javac" --release 8 -encoding UTF-8 -cp "$jar" -d "$work" patcher/core/src/com/ce2apk/patcher/*.java patcher/core/test/PatcherPropertyTest.java
"$JDK/bin/java" -Xmx192m -Dfile.encoding=UTF-8 -cp "$jar$sep$work_cp" com.ce2apk.patcher.PatcherPropertyTest "$work_cp"
