#!/usr/bin/env bash
# 主机自测：编译 VersionHistory + VersionHistoryTest 并运行。
# 用法：bash patcher/core/test_version.sh
set -uo pipefail

JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVAC="$JDK/bin/javac"
JAVA="$JDK/bin/java"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
SRC="$SCRIPT_DIR/src"
TEST="$SCRIPT_DIR/test"
OUT="${TMPDIR:-/tmp}/ce2apk-version-test-$$"

if [ ! -x "$JAVAC" ] || [ ! -x "$JAVA" ]; then
    echo "找不到 JDK 11：$JDK" >&2
    exit 2
fi

rm -rf "$OUT"
mkdir -p "$OUT"

echo "== javac (-encoding UTF-8) =="
if ! "$JAVAC" -encoding UTF-8 --release 8 -Xlint:all -d "$OUT" \
        "$SRC/com/ce2apk/patcher/VersionHistory.java" \
        "$TEST/VersionHistoryTest.java"; then
    echo "编译失败" >&2
    rm -rf "$OUT"
    exit 2
fi

echo "== java (-Dfile.encoding=UTF-8) VersionHistoryTest =="
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.patcher.VersionHistoryTest "$ROOT/CHANGELOG.json"
rc=$?

rm -rf "$OUT"

if [ "$rc" -ne 0 ]; then
    echo "有测试失败（VersionHistoryTest rc=$rc）" >&2
    exit 1
fi
exit 0
