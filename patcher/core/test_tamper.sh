#!/usr/bin/env bash
# 主机自测：用本机 JDK 11 编译 TamperScan + TamperScanTest，然后跑 TamperScanTest。
# 只编译 TamperScan（不碰 Patcher.java 等其它文件）。
# 用法：bash patcher/core/test_tamper.sh
set -uo pipefail

JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVAC="$JDK/bin/javac"
JAVA="$JDK/bin/java"

# 脚本自己所在目录 = patcher/core，仓库根 = 上两级，不依赖调用时的 cwd
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
SRC="$SCRIPT_DIR/src"
TEST="$SCRIPT_DIR/test"
OUT="${TMPDIR:-/tmp}/ce2apk-tamper-test-$$"

if [ ! -x "$JAVAC" ] || [ ! -x "$JAVA" ]; then
    # 兼容 Git Bash 下路径以 /d/ 开头无法直接执行的情况
    if [ -x "$JDK/bin/javac.exe" ] && [ -x "$JDK/bin/java.exe" ]; then
        JAVAC="$JDK/bin/javac.exe"
        JAVA="$JDK/bin/java.exe"
    else
        echo "找不到 JDK 11：$JDK" >&2
        exit 2
    fi
fi

rm -rf "$OUT"
mkdir -p "$OUT"

echo "== javac (-encoding UTF-8) =="
if ! "$JAVAC" -encoding UTF-8 -Xlint:all -d "$OUT" \
        "$SRC/com/ce2apk/patcher/TamperScan.java" \
        "$TEST/TamperScanTest.java"; then
    echo "编译失败" >&2
    rm -rf "$OUT"
    exit 2
fi

echo "== java (-Dfile.encoding=UTF-8) TamperScanTest =="
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.patcher.TamperScanTest "$REPO_ROOT"
rc=$?

rm -rf "$OUT"

if [ "$rc" -ne 0 ]; then
    echo "有测试失败（TamperScanTest rc=$rc）" >&2
    exit 1
fi
exit 0
