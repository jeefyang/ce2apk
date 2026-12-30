#!/usr/bin/env bash
# 主机自测：用本机 JDK 11 编译 PatcherErrors + PatcherErrorsTest，然后跑 PatcherErrorsTest。
# 只编译 PatcherErrors（不碰 Patcher.java，避免和 codex 并行改的代码互相牵连）。
# 用法：bash patcher/core/test_errors.sh
set -uo pipefail

JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVAC="$JDK/bin/javac"
JAVA="$JDK/bin/java"

# 脚本自己所在目录 = patcher/core，不依赖调用时的 cwd
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC="$SCRIPT_DIR/src"
TEST="$SCRIPT_DIR/test"
OUT="${TMPDIR:-/tmp}/ce2apk-errors-test-$$"

if [ ! -x "$JAVAC" ] || [ ! -x "$JAVA" ]; then
    echo "找不到 JDK 11：$JDK" >&2
    exit 2
fi

rm -rf "$OUT"
mkdir -p "$OUT"

echo "== javac (-encoding UTF-8) =="
if ! "$JAVAC" -encoding UTF-8 -Xlint:all -d "$OUT" \
        "$SRC/com/ce2apk/patcher/PatcherErrors.java" \
        "$TEST/PatcherErrorsTest.java"; then
    echo "编译失败" >&2
    rm -rf "$OUT"
    exit 2
fi

echo "== java (-Dfile.encoding=UTF-8) PatcherErrorsTest =="
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.patcher.PatcherErrorsTest
rc=$?

rm -rf "$OUT"

if [ "$rc" -ne 0 ]; then
    echo "有测试失败（PatcherErrorsTest rc=$rc）" >&2
    exit 1
fi
exit 0
