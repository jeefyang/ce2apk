#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
"$JDK/bin/javac" --release 8 -encoding UTF-8 -d "$work" patcher/core/src/com/ce2apk/patcher/*.java patcher/core/test/PatcherPropertyTest.java
"$JDK/bin/java" -Xmx192m -Dfile.encoding=UTF-8 -cp "$work" com.ce2apk.patcher.PatcherPropertyTest "$work"
