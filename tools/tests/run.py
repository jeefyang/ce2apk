#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools/ 属性测试入口：跑完所有 case，打印 `Tools 属性测试：N 通过 / M 失败`，失败非 0。"""
import os
import sys

# 不写 .pyc：__pycache__ 没在根 .gitignore 里，而 release.sh 会 `git add -A`
sys.dont_write_bytecode = True

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import run_all  # noqa: E402

if __name__ == "__main__":
    passed, failed = run_all()
    sys.exit(1 if failed else 0)
