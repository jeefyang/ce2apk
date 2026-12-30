#!/usr/bin/env bash
# 主机自测：tools/ 层（发版脚本 / 生成器 / Release 说明 / CI workflow / dist 一致性）的「漏洞 → 属性测试」。
# 用法：bash tools/test_tools.sh
# 全部在临时目录里跑，不污染真实仓库，可重复执行。
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

PY="${PY:-}"
if [[ -z "$PY" ]]; then
    if command -v python >/dev/null 2>&1; then PY=python
    elif command -v python3 >/dev/null 2>&1; then PY=python3
    else echo "找不到 python" >&2; exit 2; fi
fi

PYTHONIOENCODING=utf-8 PYTHONDONTWRITEBYTECODE=1 "$PY" "$SCRIPT_DIR/tests/run.py"
rc=$?
if [[ $rc -ne 0 ]]; then
    echo "tools 属性测试失败（rc=$rc）" >&2
fi
exit $rc
