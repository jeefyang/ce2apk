#!/usr/bin/env bash
# 主机自测：用本机 JDK 11 编译 payload/java/src 的相关类 + test，然后依次跑
#   ValueFormatTest （ValueFormat 自测）
#   HexCodecTest    （HexCodec 自测）
#   ProbeResultTest （ProbeResult 自测）
#   BytesPatternTest（BytesPattern 自测）
#   StepInferTest   （StepInfer 自测）
#   RuleSetTest     （RuleSet 自测）
#   CwCheatTest     （CwCheat 自测）
#   StructLayoutTest（StructLayout 自测）
#   ChangelogDataTest（注入端版本记录数据自测）
#   RegressionPropertiesTest（历史修复属性测试）
# 用法：bash payload/java/test.sh
set -uo pipefail

JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVAC="$JDK/bin/javac"
JAVA="$JDK/bin/java"

# 脚本自己所在目录 = payload/java，不依赖调用时的 cwd
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SRC="$SCRIPT_DIR/src"
TEST="$SCRIPT_DIR/test"
OUT="${TMPDIR:-/tmp}/ce2apk-codec-test-$$"

if [ ! -x "$JAVAC" ] || [ ! -x "$JAVA" ]; then
    echo "找不到 JDK 11：$JDK" >&2
    exit 2
fi

rm -rf "$OUT"
mkdir -p "$OUT"

echo "== javac (-encoding UTF-8) =="
if ! "$JAVAC" -encoding UTF-8 -Xlint:all -d "$OUT" \
        "$SRC/com/ce2apk/core/ValueFormat.java" \
        "$SRC/com/ce2apk/core/Native.java" \
        "$SRC/com/ce2apk/core/HexCodec.java" \
        "$SRC/com/ce2apk/core/ProbeResult.java" \
        "$SRC/com/ce2apk/core/BytesPattern.java" \
        "$SRC/com/ce2apk/core/StepInfer.java" \
        "$SRC/com/ce2apk/core/RuleSet.java" \
        "$SRC/com/ce2apk/core/CwCheat.java" \
        "$SRC/com/ce2apk/core/StructLayout.java" \
        "$SRC/com/ce2apk/core/ChangelogData.java" \
        "$SRC/com/ce2apk/core/RegionHelper.java" \
        "$SRC/com/ce2apk/core/GroupPattern.java" \
        "$SRC/com/ce2apk/core/CheatTable.java" \
        "$SRC/com/ce2apk/core/GbaCheat.java" \
        "$TEST/ValueFormatTest.java" \
        "$TEST/HexCodecTest.java" \
        "$TEST/ProbeResultTest.java" \
        "$TEST/BytesPatternTest.java" \
        "$TEST/StepInferTest.java" \
        "$TEST/RuleSetTest.java" \
        "$TEST/CwCheatTest.java" \
        "$TEST/StructLayoutTest.java" \
        "$TEST/RegressionPropertiesTest.java" \
        "$TEST/ChangelogDataTest.java" \
        "$TEST/RegionHelperTest.java" \
        "$TEST/GroupAndTableTest.java" \
        "$TEST/GbaCheatTest.java"; then
    echo "编译失败" >&2
    rm -rf "$OUT"
    exit 2
fi

echo "== java (-Dfile.encoding=UTF-8) ValueFormatTest + HexCodecTest + ProbeResultTest + BytesPatternTest + StepInferTest + RuleSetTest + CwCheatTest + StructLayoutTest + ChangelogDataTest + RegressionPropertiesTest =="
"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.ValueFormatTest
rc_vf=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.HexCodecTest
rc_hc=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.ProbeResultTest
rc_pr=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.BytesPatternTest
rc_bp=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.StepInferTest
rc_si=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.RuleSetTest
rc_rs=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.CwCheatTest
rc_cc=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.StructLayoutTest
rc_sl=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.ChangelogDataTest
rc_cd=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.RegressionPropertiesTest
rc_prop=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.RegionHelperTest
rc_rh=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.GroupAndTableTest
rc_gt=$?

"$JAVA" -Dfile.encoding=UTF-8 -cp "$OUT" com.ce2apk.core.GbaCheatTest
rc_gc=$?

rm -rf "$OUT"

if [ "$rc_vf" -ne 0 ] || [ "$rc_hc" -ne 0 ] || [ "$rc_pr" -ne 0 ] || [ "$rc_bp" -ne 0 ] || [ "$rc_si" -ne 0 ] \
        || [ "$rc_rs" -ne 0 ] || [ "$rc_cc" -ne 0 ] || [ "$rc_sl" -ne 0 ] || [ "$rc_cd" -ne 0 ] || [ "$rc_prop" -ne 0 ] || [ "$rc_rh" -ne 0 ] || [ "$rc_gt" -ne 0 ] || [ "$rc_gc" -ne 0 ]; then
    echo "有测试失败（ValueFormat rc=$rc_vf, HexCodec rc=$rc_hc, ProbeResult rc=$rc_pr, BytesPattern rc=$rc_bp, StepInfer rc=$rc_si, RuleSet rc=$rc_rs, CwCheat rc=$rc_cc, StructLayout rc=$rc_sl, ChangelogData rc=$rc_cd, RegressionProperties rc=$rc_prop, RegionHelper rc=$rc_rh, GroupAndTable rc=$rc_gt, GbaCheat rc=$rc_gc）" >&2
    exit 1
fi
exit 0
