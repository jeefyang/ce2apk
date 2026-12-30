#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""极简属性测试框架（tools/tests 用）。

一个 case = 一个属性（可能含多条 check）；任一条 check 不成立 → case 失败。
运行入口：python tools/tests/run.py 或 bash tools/test_tools.sh
"""
import os
import re
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

CASES = []
_BASH = None


def case(name):
    """注册一个属性测试。"""

    def deco(fn):
        CASES.append((name, fn))
        return fn

    return deco


class Checker:
    def __init__(self):
        self.ok_count = 0
        self.fails = []

    def ok(self, cond, msg):
        if cond:
            self.ok_count += 1
        else:
            self.fails.append(msg)
        return bool(cond)

    def eq(self, got, want, msg):
        return self.ok(got == want, "%s（期望 %r，实际 %r）" % (msg, want, got))

    def fail(self, msg):
        self.fails.append(msg)


def bash_exe():
    """定位真正的 Git-Bash：Windows 上 shutil.which('bash') 会先碰到 System32 里的 WSL 存根。"""
    global _BASH
    if _BASH:
        return _BASH
    import shutil

    cands = [os.environ.get("GIT_BASH") or ""]
    cands += [
        "C:/Program Files/Git/bin/bash.exe",
        "C:/Program Files/Git/usr/bin/bash.exe",
        "/d/program/cmder/vendor/git-for-windows/bin/bash.exe",
        shutil.which("bash") or "",
        shutil.which("bash.exe") or "",
    ]
    for cand in cands:
        if not cand or not os.path.isfile(cand):
            continue
        try:
            p = subprocess.run(
                [cand, "-c", "echo __CE2APK_BASH__$BASH_VERSION"],
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                timeout=60,
            )
        except Exception:  # noqa: BLE001
            continue
        if p.stdout.startswith(b"__CE2APK_BASH__") and p.stdout.strip() != b"__CE2APK_BASH__":
            _BASH = cand
            return cand
    raise RuntimeError("找不到可用的 Git-Bash（可用 GIT_BASH=... 指定）")


def run(cmd, cwd=None, env=None, timeout=300, shell=False):
    """执行命令，返回 (rc, stdout, stderr)，stdout/stderr 为 UTF-8 文本（容错解码）。"""
    e = dict(os.environ)
    e.setdefault("PYTHONIOENCODING", "utf-8")
    if env:
        e.update(env)
    if cmd and cmd[0] == "bash":
        cmd = [bash_exe()] + list(cmd[1:])
    p = subprocess.run(
        cmd,
        cwd=cwd or ROOT,
        env=e,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        timeout=timeout,
        shell=shell,
    )
    return (
        p.returncode,
        p.stdout.decode("utf-8", "replace"),
        p.stderr.decode("utf-8", "replace"),
    )


def run_bytes(args, cwd=None, env=None, timeout=300):
    """同 run，但返回原始字节 stdout（用于含特殊字符的往返比对）。"""
    e = dict(os.environ)
    e.setdefault("PYTHONIOENCODING", "utf-8")
    if env:
        e.update(env)
    p = subprocess.run(
        args, cwd=cwd or ROOT, env=e, stdout=subprocess.PIPE,
        stderr=subprocess.PIPE, timeout=timeout,
    )
    return p.returncode, p.stdout, p.stderr.decode("utf-8", "replace")


def _norm_path(p):
    """把 MSYS 风格路径（/d/xxx 或 /c/xxx）转成 Windows 可用路径，其它原样返回。"""
    if os.name == "nt" and re.match(r"^/[A-Za-z]/", p):
        return p[1].upper() + ":" + p[2:]
    return p


def find_javac():
    """定位 javac：优先搜索 PATH（与后续 java 同一 JDK），其次 $JDK，再其次常见安装位置。"""
    import shutil

    cands = [shutil.which("javac") or ""]
    jdk = os.environ.get("JDK")
    if jdk:
        cands.append(os.path.join(jdk, "bin", "javac"))
    cands += [
        "/d/Program Files/Eclipse Adoptium/jdk-21.0.6.7-hotspot/bin/javac",
        "/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot/bin/javac",
    ]
    for c in cands:
        c = _norm_path(c)
        if c and os.path.isfile(c) and os.access(c, os.X_OK):
            return c
    return None


def find_java():
    """定位 java：必须与 javac 同一个 JDK（否则高版本 class 文件跑不起来）。"""
    import shutil

    javac = find_javac()
    if javac:
        d = os.path.dirname(javac)
        for name in ("java", "java.exe"):
            j = os.path.join(d, name)
            if os.path.isfile(j):
                return j
    return shutil.which("java")


def run_all():
    """跑全部已注册的 case，返回 (通过数, 失败数)。"""
    import importlib
    import sys

    sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
    for mod in ("test_release_sh", "test_gen_changelog", "test_release_notes", "test_ci_workflow",
                "test_pack_pc_tool", "test_pc_gui_build"):
        importlib.import_module(mod)

    passed = 0
    failed = 0
    fail_detail = []
    for name, fn in CASES:
        c = Checker()
        try:
            fn(c)
        except Exception as exc:  # noqa: BLE001 — 测试自身异常算失败，不吞
            import traceback

            c.fail("测试异常：%s: %s\n%s" % (type(exc).__name__, exc, traceback.format_exc()))
        if c.fails:
            failed += 1
            fail_detail.append((name, c.fails))
            print("[FAIL] %s（%d 项检查，%d 项失败）" % (name, c.ok_count + len(c.fails), len(c.fails)))
            for f in c.fails:
                print("       - %s" % f.replace("\n", "\n         "))
        else:
            passed += 1
            print("[ OK ] %s（%d 项检查）" % (name, c.ok_count))
    print("")
    print("Tools 属性测试：%d 通过 / %d 失败" % (passed, failed))
    return passed, failed
