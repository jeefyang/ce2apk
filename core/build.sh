#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
rm -rf build && mkdir -p build
"$JDK/bin/javac" -encoding UTF-8 -d build $(find src -name '*.java')
echo "== core SelfTest"
"$JDK/bin/java" -Dfile.encoding=UTF-8 -cp build com.ce2apk.core.SelfTest
