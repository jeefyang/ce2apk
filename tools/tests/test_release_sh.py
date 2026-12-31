#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools/release.sh 的属性测试。

覆盖的历史修复点：
  - 2f35194 fix(release): 先备份 CHANGELOG.json 再写入，失败时才能正确回滚
  - ed4059f release: v0.8.0 版本号产物名（dist/CE2APK-*-v<VER>-*）+ 注入端 ChangelogData 同步
  - 参数 / 版本校验（重复版本、<= 当前版本、缺 --title、空 --note、非法版本号）必须被拒且不落盘
  - --dry-run 不改任何文件
  - 成功路径：versionCode+1、releases 倒序、date=YYYY-MM-DD、commit + tag
  - PC 桌面版 GUI 联动：Windows 上自动跑 tools/pc-gui/build.sh --no-selftest（透传 JDK/SDK、
    PC_GUI_SKIP_M0_BUILD=1）、把 win64 zip 同步进 dist/ 并清旧版、SHA256SUMS 含它、不入库；
    --no-pc-gui / SKIP_PC_GUI=1 / 非 Windows / 缺 jpackage 四种情况友好跳过
全部在临时仓库副本里跑，不碰真实仓库。

注意：所有与「当前仓库版本」有关的期望值（version / versionCode / 下一个版本号）都由
真实 CHANGELOG.json 现读现算（见 baseline() / next_version() / lower_unreleased()），
不得写死具体版本号或 versionCode —— 否则每次发版 bump 都会挂。
"""
import datetime
import hashlib
import json
import os
import re
import shutil
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import ROOT, case, run  # noqa: E402

STUB_TEST = "#!/usr/bin/env bash\necho '== stub 自测 =='\nexit 0\n"
STUB_TEST_FAIL = "#!/usr/bin/env bash\necho '== stub 自测（故意失败）=='\nexit 1\n"
STUB_BUILD = """#!/usr/bin/env bash
set -euo pipefail
# 可选：CE2APK_STUB_LOG 指向仓库外的文件时记下 release.sh 透传的 SDK/JDK
if [[ -n "${CE2APK_STUB_LOG:-}" ]]; then
  echo "m0_build sdk=${SDK:-} jdk=${JDK:-}" >> "$CE2APK_STUB_LOG"
fi
mkdir -p "$(dirname "$0")/build"
printf 'FAKEDEX' > "$(dirname "$0")/build/payload.dex"
echo "stub build ok"
"""
STUB_RUN = """#!/usr/bin/env bash
set -euo pipefail
cp "$1" "$2"
echo "stub run ok -> $2"
"""
STUB_GRADLE = """#!/usr/bin/env bash
set -euo pipefail
# 假 gradle：release.sh 只检查 app-debug.apk 存在（cwd = patcher/android）
mkdir -p app/build/outputs/apk/debug
printf 'FAKEAPK' > app/build/outputs/apk/debug/app-debug.apk
echo "stub gradle ok: $*"
"""

# 假 tools/pc-gui/build.sh：把参数与环境记到 dist/call.txt，再产出假的 win64 zip。
# release.sh 的 [4c/5] 会在 cwd=$ROOT 下调它：bash tools/pc-gui/build.sh --no-selftest
STUB_PC_GUI = """#!/usr/bin/env bash
set -euo pipefail
mkdir -p tools/pc-gui/dist
{
  echo "args=$*"
  echo "skip_m0=${PC_GUI_SKIP_M0_BUILD:-}"
  echo "jdk=${JDK:-}"
  echo "sdk=${SDK:-}"
  echo "py=${PY:-}"
} > tools/pc-gui/dist/call.txt
VER=$("${PY:-python}" -c 'import json;print(json.load(open("CHANGELOG.json",encoding="utf-8"))["version"])')
printf 'PKZIP' > "tools/pc-gui/dist/ce2apk-pc-gui-v${VER}-win64.zip"
echo "stub pc-gui ok (v${VER})"
"""


def _install_pc_gui_stub(tmp):
    """在临时仓库里装一份假的 tools/pc-gui/build.sh + 假 JDK（只有 bin/jpackage 一个文件）。"""
    script = os.path.join(tmp, "tools", "pc-gui", "build.sh")
    _w(script, STUB_PC_GUI)
    os.chmod(script, 0o755)
    fake_jdk = os.path.join(tmp, "fakejdk")
    _w(os.path.join(fake_jdk, "bin", "jpackage"), "#!/bin/sh\nexit 0\n")
    return fake_jdk


def _build_env(tmp, fake_jdk, **extra):
    """构建分支需要的 env：假 gradle、假的 JDK（带 bin/jpackage），OSTYPE 可覆盖。"""
    fake_gradle = os.path.join(tmp, "fake-gradle.sh")
    if not os.path.isfile(fake_gradle):
        _w(fake_gradle, STUB_GRADLE)
        os.chmod(fake_gradle, 0o755)
    env = {
        "GRADLE": fake_gradle,
        "SDK": "/d/android_sdk",
        "JAVA_HOME": "/tmp/fake-java-home",
        "JDK": fake_jdk,
        "OSTYPE": "msys",
    }
    env.update(extra)
    return env


def _copy_pack_inputs(tmp):
    """release.sh 的 [4b/5] 会调 tools/pack_pc_tool.py，它需要这些输入（按真仓库复制）。"""
    def cp(rel, is_dir=False):
        src, dst = os.path.join(ROOT, rel), os.path.join(tmp, rel)
        os.makedirs(os.path.dirname(dst), exist_ok=True)
        if is_dir:
            shutil.copytree(src, dst, dirs_exist_ok=True)
        else:
            shutil.copy2(src, dst)

    cp("tools/pack_pc_tool.py")
    for rel in ("dynboot.sh", "verify.sh", "ce2apk.jks", "README.md"):
        cp(os.path.join("tools", "m0", rel))
    cp(os.path.join("tools", "m0", "src"), True)
    cp(os.path.join("payload", "java", "src"), True)
    cp(os.path.join("payload", "android", "lib", "src", "main", "java", "com", "ce2apk", "ui"), True)
    # 注入端 Android 库里的 ChanglogData.java（gen_changelog_java.py 会同时写这两份）
    cp(os.path.join("payload", "android", "lib", "src", "main", "java", "com", "ce2apk", "core",
                    "ChangelogData.java"))
    for rel in ("ce2apk_core.c", "ce2apk_core.h"):
        cp(os.path.join("core", "c", rel))
    for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
        cp(os.path.join("payload", "native", "out", "libscan-%s.so" % abi))


# --------------------------------------------------------------------------- #
# 基准值：全部从真实 CHANGELOG.json 动态派生
# --------------------------------------------------------------------------- #
def baseline():
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        return json.load(f)


def _core(v):
    s = str(v)
    s = s[1:] if s[:1] in ("v", "V") else s
    nums = re.split(r"[-+]", s, maxsplit=1)[0].split(".")
    out = [int(x) if x.isdigit() else 0 for x in nums]
    while len(out) < 3:
        out.append(0)
    return out[:3]


def _vkey(v):
    """与 release.sh / VersionHistory 同口径：同核心号时 正式版 > 预发布版。"""
    s = str(v)
    s = s[1:] if s[:1] in ("v", "V") else s
    parts = re.split(r"[-+]", s, maxsplit=1)
    core = [int(x) if x.isdigit() else 0 for x in parts[0].split(".")]
    pre = parts[1] if len(parts) > 1 else ""
    return (core, 0 if pre else 1, pre)


def _released(data):
    return {str(r.get("version")) for r in (data.get("releases") or [])}


def next_version(data, step=1):
    """比 data['version'] 大、且不在 releases 里的版本号（优先 patch 位 +step，撞车再进位）。"""
    have = _released(data)
    a, b, c = _core(data["version"])
    for cand in ("%d.%d.%d" % (a, b, c + step), "%d.%d.0" % (a, b + step), "%d.0.0" % (a + 1)):
        if cand not in have:
            return cand
    raise AssertionError("找不到可用的下一个版本号")


def lower_unreleased(data):
    """比 data['version'] 小、且不在 releases 里的版本号（用来验证「必须大于当前版本」）。"""
    have = _released(data)
    a, b, c = _core(data["version"])
    for cand in (
        ("%d.%d.%d" % (a, b, c - 1)) if c > 0 else None,
        ("%d.%d.0" % (a, b - 1)) if b > 0 else None,
        ("%d.0.0" % (a - 1)) if a > 0 else None,
        "0.0.1",
    ):
        if cand and cand not in have and _vkey(cand) < _vkey(data["version"]):
            return cand
    raise AssertionError("找不到可用的低版本号")


def _w(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def make_repo(test_script=STUB_TEST, changelog=None):
    """建一个能真跑 release.sh 的最小临时仓库（真实 release.sh / gen_changelog_java.py，
    CHANGELOG.json 默认用真实仓库那份，可用 changelog=... 换成自造基准；JDK/构建用 stub 顶替）。"""
    tmp = tempfile.mkdtemp(prefix="ce2apk-release-")
    if changelog is None:
        shutil.copy2(os.path.join(ROOT, "CHANGELOG.json"), os.path.join(tmp, "CHANGELOG.json"))
    else:
        with open(os.path.join(tmp, "CHANGELOG.json"), "w", encoding="utf-8", newline="\n") as f:
            json.dump(changelog, f, ensure_ascii=False, indent=2)
            f.write("\n")
    shutil.copy2(os.path.join(ROOT, ".gitignore"), os.path.join(tmp, ".gitignore"))
    shutil.copy2(os.path.join(ROOT, "README.md"), os.path.join(tmp, "README.md"))
    os.makedirs(os.path.join(tmp, "tools"), exist_ok=True)
    shutil.copy2(os.path.join(ROOT, "tools", "release.sh"), os.path.join(tmp, "tools", "release.sh"))
    shutil.copy2(
        os.path.join(ROOT, "tools", "gen_changelog_java.py"),
        os.path.join(tmp, "tools", "gen_changelog_java.py"),
    )
    _copy_pack_inputs(tmp)  # release.sh [4b/5] 的 PC 工具 zip 需要这些
    # stub 掉 JDK 自测与构建（release.sh 第 2/3 步）
    _w(os.path.join(tmp, "patcher", "core", "test_version.sh"), test_script)
    _w(os.path.join(tmp, "payload", "java", "test.sh"), STUB_TEST)
    _w(os.path.join(tmp, "tools", "m0", "build.sh"), STUB_BUILD)
    _w(os.path.join(tmp, "tools", "m0", "run.sh"), STUB_RUN)
    _w(os.path.join(tmp, "tools", "m0", "fixtures", "game.apk"), "FAKEAPK")
    _w(os.path.join(tmp, "payload", "native", "out", "libscan-arm64-v8a.so"), "FAKESO")
    os.makedirs(os.path.join(tmp, "patcher", "android", "app", "src", "main", "assets", "payload"), exist_ok=True)
    os.makedirs(os.path.join(tmp, "dist"), exist_ok=True)
    for cmd in (
        ["git", "init", "-q", "-b", "main"],
        ["git", "config", "user.email", "pi@localhost"],
        ["git", "config", "user.name", "pi"],
        ["git", "config", "commit.gpgsign", "false"],
        ["git", "add", "-A"],
        ["git", "commit", "-q", "-m", "init"],
    ):
        rc, out, err = run(cmd, cwd=tmp)
        if rc != 0:
            raise RuntimeError("git 初始化失败：%s %s %s" % (cmd, out, err))
    return tmp


def read_changelog(tmp):
    with open(os.path.join(tmp, "CHANGELOG.json"), "rb") as f:
        return f.read()


def read_changelog_json(tmp):
    with open(os.path.join(tmp, "CHANGELOG.json"), encoding="utf-8") as f:
        return json.load(f)


def snapshot(tmp):
    """除 .git 外全树 sha256 快照。"""
    snap = {}
    for dirpath, dirnames, filenames in os.walk(tmp):
        dirnames[:] = [d for d in dirnames if d != ".git"]
        for fn in filenames:
            p = os.path.join(dirpath, fn)
            with open(p, "rb") as f:
                snap[os.path.relpath(p, tmp)] = hashlib.sha256(f.read()).hexdigest()
    return snap


def git(tmp, *args):
    return run(["git"] + list(args), cwd=tmp)


def release(tmp, args, env=None):
    return run(["bash", "tools/release.sh"] + list(args), cwd=tmp, env=env)


# --------------------------------------------------------------------------- #
# 1. 参数与版本校验：非法输入必须被拒，且 CHANGELOG.json 一个字节都不能变
# --------------------------------------------------------------------------- #
@case("release.sh 校验：非法版本号/重复版本/<=当前版本/缺 title/空 note/未知参数 全部被拒且 CHANGELOG.json 字节不变")
def _(c):
    data = baseline()
    cur = str(data["version"])
    nv = next_version(data, 1)
    lower = lower_unreleased(data)
    pre_cand = cur + "-beta.1"
    tmp = make_repo()
    try:
        before = read_changelog(tmp)
        cases = [
            (["abc", "--title", "T", "--note", "N"], "2", "版本号格式不对"),
            (["0.9", "--title", "T", "--note", "N"], "2", "版本号格式不对"),
            (["1.2.3.4", "--title", "T", "--note", "N"], "2", "版本号格式不对"),
            ([nv, "--title", "T", "--note", "N", "--bogus"], "2", "未知参数"),
            ([nv, "--note", "N"], "2", "缺少 --title"),
            ([nv, "--title", "", "--note", "N"], "2", "缺少 --title"),
            ([nv, "--title", "T"], "2", "至少传一条 --note"),
            ([nv, "--title", "T", "--note", ""], "2", "--note 不能为空"),
            ([nv, "--title", "T", "--note", "   "], "2", "--note 不能为空"),
            # 空白（制表符）也算空 —— 旧实现只 strip 空格，会漏
            ([nv, "--title", "T", "--note", "\t"], "2", "--note 不能为空"),
            # 等于当前版本（同时也在 releases 里）→ 重复
            ([cur, "--title", "T", "--note", "N"], "1", "已存在于 CHANGELOG.json"),
            # 低于当前版本、且不在 releases 里
            ([lower, "--title", "T", "--note", "N"], "1", "必须大于当前版本"),
        ]
        # 当前版本的预发布版（同核心号，语义上 < 当前版本）→ 也必须被拒
        if pre_cand not in _released(data) and _vkey(pre_cand) <= _vkey(cur):
            cases.append(([pre_cand, "--title", "T", "--note", "N"], "1", "必须大于当前版本"))
        # 历史里已存在但低于当前版本的某个版本（若存在）
        old = sorted((v for v in _released(data) if _vkey(v) < _vkey(cur)), key=_vkey)
        if old:
            cases.append(([old[-1], "--title", "T", "--note", "N"], "1", "已存在于 CHANGELOG.json"))

        for args, want_rc, want_msg in cases:
            rc, out, err = release(tmp, args)
            c.eq(str(rc), want_rc, "参数 %r 的退出码" % (args,))
            c.ok(want_msg in (out + err), "参数 %r 的错误信息应含 %r，实际：%s" % (args, want_msg, (out + err).strip()[:200]))
            c.eq(read_changelog(tmp), before, "参数 %r 失败后 CHANGELOG.json 必须字节不变" % (args,))
        # 没有产生任何 commit / tag
        rc, out, _ = git(tmp, "rev-list", "--count", "HEAD")
        c.eq(out.strip(), "1", "失败路径不应产生提交")
        rc, out, _ = git(tmp, "tag", "-l")
        c.eq(out.strip(), "", "失败路径不应产生 tag")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh --help / 无参数：exit 0，打印用法，不改文件")
def _(c):
    tmp = make_repo()
    try:
        before = snapshot(tmp)
        for args in (["--help"], ["-h"], []):
            rc, out, _ = release(tmp, args)
            c.eq(rc, 0, "%r 应 exit 0" % (args,))
            c.ok("release.sh" in out and "--dry-run" in out, "%r 应打印用法，实际前 80 字：%r" % (args, out[:80]))
        c.eq(snapshot(tmp), before, "--help 不应改动任何文件")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# --------------------------------------------------------------------------- #
# 2. --dry-run：一个字节都不能落盘
# --------------------------------------------------------------------------- #
@case("release.sh --dry-run：不改任何文件、不提交、不打 tag，但打印将写入的版本记录（versionCode = 当前+1）")
def _(c):
    data = baseline()
    nv = next_version(data, 1)
    want_code = int(data["versionCode"]) + 1
    tmp = make_repo()
    try:
        before = snapshot(tmp)
        rc, out, err = release(
            tmp, [nv, "--title", "预演标题", "--note", "预演描述一", "--note", "预演描述二", "--dry-run"]
        )
        c.eq(rc, 0, "--dry-run 退出码（stderr=%s）" % err.strip()[-200:])
        c.eq(snapshot(tmp), before, "--dry-run 不得改动任何文件")
        c.ok("预演标题" in out and "预演描述二" in out, "--dry-run 应打印将要写入的版本记录")
        c.ok("versionCode=%d" % want_code in out,
             "--dry-run 应打印 versionCode+1（期望 versionCode=%d，基线 versionCode=%s）" % (want_code, data["versionCode"]))
        c.ok(nv in out, "--dry-run 应打印新版本号 %s" % nv)
        rc, out, _ = git(tmp, "status", "--porcelain")
        c.eq(out.strip(), "", "--dry-run 后工作区应干净")
        with open(os.path.join(tmp, "README.md"), encoding="utf-8") as f:
            c.ok("当前版本：**v%s**" % data["version"] in f.read(), "--dry-run 不得改 README.md 的当前版本")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# --------------------------------------------------------------------------- #
# 3. 回滚属性（历史 bug 2f35194：先写后备份 → 无法回滚）
# --------------------------------------------------------------------------- #
def readme_bytes(tmp):
    with open(os.path.join(tmp, "README.md"), "rb") as f:
        return f.read()


def _assert_rolled_back(c, tmp, before_bytes, label, nv, before_readme=None):
    c.eq(read_changelog(tmp), before_bytes, "%s：CHANGELOG.json 必须回滚成字节级原样" % label)
    if before_readme is not None:
        c.eq(readme_bytes(tmp), before_readme, "%s：README.md 的「当前版本」也必须回滚" % label)
    rc, out, _ = git(tmp, "diff", "--quiet", "--", "CHANGELOG.json")
    c.eq(rc, 0, "%s：git diff 里 CHANGELOG.json 应无改动" % label)
    data = read_changelog_json(tmp)
    c.ok(
        all(str(r["version"]) != nv for r in data["releases"]) and str(data["version"]) != nv,
        "%s：不得留下半截版本 v%s" % (label, nv),
    )
    rc, out, _ = git(tmp, "rev-list", "--count", "HEAD")
    c.eq(out.strip(), "1", "%s：不得产生提交" % label)
    rc, out, _ = git(tmp, "tag", "-l")
    c.eq(out.strip(), "", "%s：不得打 tag" % label)


@case("release.sh 回滚：第 2 步自测失败 → CHANGELOG.json 字节级还原、无半截版本/提交/tag")
def _(c):
    nv = next_version(baseline(), 1)
    tmp = make_repo(test_script=STUB_TEST_FAIL)
    try:
        before = read_changelog(tmp)
        before_readme = readme_bytes(tmp)
        rc, out, err = release(tmp, [nv, "--title", "回滚用例", "--note", "n1", "--no-build", "--no-push"])
        c.ok(rc != 0, "自测失败时 release.sh 应非 0 退出（实际 %d）" % rc)
        c.ok("已回滚" in err, "应提示已回滚 CHANGELOG.json，实际 stderr：%s" % err.strip()[-200:])
        _assert_rolled_back(c, tmp, before, "step2 失败", nv, before_readme)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 回滚：GRADLE=/nonexistent（构建段失败，CHANGELOG 早已写入）→ 字节级还原、无半截版本/提交/tag")
def _(c):
    nv = next_version(baseline(), 1)
    tmp = make_repo()
    try:
        before = read_changelog(tmp)
        before_readme = readme_bytes(tmp)
        rc, out, err = release(
            tmp, [nv, "--title", "回滚用例2", "--note", "n1", "--no-push"], env={"GRADLE": "/nonexistent/gradle"}
        )
        c.ok(rc != 0, "gradle 缺失时应非 0 退出（实际 %d）" % rc)
        c.ok("找不到 gradle" in err, "应提示找不到 gradle，实际 stderr：%s" % err.strip()[-200:])
        _assert_rolled_back(c, tmp, before, "gradle 缺失", nv, before_readme)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


# --------------------------------------------------------------------------- #
# 4. 成功路径属性
# --------------------------------------------------------------------------- #
@case("release.sh 成功路径（--no-build --no-push）：versionCode+1 / releases 倒序 / date=YYYY-MM-DD / commit+tag / ChangelogData 同步")
def _(c):
    old = baseline()
    nv = next_version(old, 1)
    want_code = int(old["versionCode"]) + 1
    tmp = make_repo()
    try:
        old_bytes = read_changelog(tmp)
        rc, rel_out, err = release(
            tmp,
            [nv, "--title", "成功路径", "--note", "描述一", "--note", "描述二", "--no-build", "--no-push"],
        )
        c.eq(rc, 0, "成功路径退出码（stderr=%s）" % err.strip()[-300:])
        new = read_changelog_json(tmp)

        c.eq(new["version"], nv, "顶层 version")
        c.eq(new["versionCode"], want_code, "versionCode 必须 +1（基线 %s）" % old["versionCode"])
        c.eq(len(new["releases"]), len(old["releases"]) + 1, "releases 条数 +1")
        top = new["releases"][0]
        c.eq(top["version"], nv, "新版本应插到最顶")
        c.eq(top["title"], "成功路径", "标题")
        c.eq(top["notes"], ["描述一", "描述二"], "notes 顺序与内容")
        today = datetime.date.today().strftime("%Y-%m-%d")
        c.ok(re.fullmatch(r"\d{4}-\d{2}-\d{2}", top["date"]) is not None, "date 必须是 YYYY-MM-DD")
        c.eq(top["date"], today, "date 应为今天")
        # 倒序
        keys = [_vkey(r["version"]) for r in new["releases"]]
        c.ok(keys == sorted(keys, reverse=True), "releases 必须按版本号从新到旧：%r" % [r["version"] for r in new["releases"]])
        c.eq(len({r["version"] for r in new["releases"]}), len(new["releases"]), "版本号不得重复")
        # 老条目原样保留
        c.eq(new["releases"][1:], old["releases"], "历史 release 条目不得被改写")
        c.ok(read_changelog(tmp) != old_bytes, "CHANGELOG.json 应被真实改写")
        # commit + tag
        rc, out, _ = git(tmp, "tag", "-l", "v" + nv)
        c.eq(out.strip(), "v" + nv, "必须打 tag v%s" % nv)
        rc, out, _ = git(tmp, "log", "-1", "--pretty=%s")
        c.eq(out.strip(), "release: v%s 成功路径" % nv, "提交标题")
        rc, out, _ = git(tmp, "log", "-1", "--pretty=%b")
        c.ok("描述一" in out and "描述二" in out, "提交正文应包含全部 notes，实际：%r" % out)
        rc, out, _ = git(tmp, "status", "--porcelain")
        c.eq(out.strip(), "", "发版后工作区应干净（ChangelogData 一起提交）")
        # 注入端 ChangelogData 与 CHANGELOG 同步
        rc, out, err = run([sys.executable, "tools/gen_changelog_java.py", "--check"], cwd=tmp)
        c.eq(rc, 0, "临时仓库里 ChangelogData 应与 CHANGELOG.json 同步（%s）" % (out + err).strip()[-200:])
        # README.md 的「当前版本：**vX.Y.Z**」也要跟着走（否则每次发版都过期）
        with open(os.path.join(tmp, "README.md"), encoding="utf-8") as f:
            readme = f.read()
        c.ok("当前版本：**v%s**" % nv in readme, "README.md 应写上新版本 v%s，实际：%r"
             % (nv, [ln for ln in readme.splitlines() if "当前版本" in ln][:1]))
        c.ok("当前版本：**v%s**" % old["version"] not in readme, "README.md 不应还留着旧版本号")
        rc, out, _ = git(tmp, "status", "--porcelain")
        c.eq(out.strip(), "", "README.md 的改动应一起提交（工作区干净）")
        # 提示 --no-push 未推送
        c.ok("--no-push" in rel_out and "未推送" in rel_out, "应提示 --no-push 未推送，实际：%r" % rel_out.strip()[-160:])
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 连续两次发版：versionCode 逐次 +1、仍倒序、版本号不重复；重复同版本第二次被拒")
def _(c):
    base = baseline()
    nv1 = next_version(base, 1)
    base_after_first = dict(base)
    base_after_first["version"] = nv1
    base_after_first["releases"] = [{"version": nv1}] + list(base["releases"])
    nv2 = next_version(base_after_first, 1)
    want_code = int(base["versionCode"]) + 2
    tmp = make_repo()
    try:
        rc, out, err = release(tmp, [nv1, "--title", "第一次", "--note", "a", "--no-build", "--no-push"])
        c.eq(rc, 0, "第一次发版 v%s（%s）" % (nv1, err.strip()[-200:]))
        rc, out, err = release(tmp, [nv2, "--title", "第二次", "--note", "b", "--no-build", "--no-push"])
        c.eq(rc, 0, "第二次发版 v%s（%s）" % (nv2, err.strip()[-200:]))
        data = read_changelog_json(tmp)
        c.eq(data["version"], nv2, "最新版本应为 %s" % nv2)
        c.eq(data["versionCode"], want_code, "两次发版后 versionCode 应 +2（基线 %s）" % base["versionCode"])
        c.eq([r["version"] for r in data["releases"][:2]], [nv2, nv1], "最新两条顺序")
        keys = [_vkey(r["version"]) for r in data["releases"]]
        c.ok(keys == sorted(keys, reverse=True), "倒序不变量")
        c.eq(len({r["version"] for r in data["releases"]}), len(data["releases"]), "版本号不重复")
        before = read_changelog(tmp)
        rc, out, err = release(tmp, [nv2, "--title", "重复", "--note", "c", "--no-build", "--no-push"])
        c.ok(rc == 1, "重复版本应被拒（实际 %d）" % rc)
        c.ok("已存在于 CHANGELOG.json" in (out + err), "重复版本提示")
        c.eq(read_changelog(tmp), before, "被拒后文件字节不变")
        rc, out, _ = git(tmp, "tag", "-l")
        c.eq(sorted(out.split()), sorted(["v" + nv1, "v" + nv2]), "tag 集合")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 版本号按数值比较（0.10.0 > 0.9.0，不被字典序骗）—— 用自造基准，不依赖仓库当前版本")
def _(c):
    # 自造一份「卡在 0.9.0」的基准：必须接受 0.10.0 且排到 0.9.0 之前、0.9.1 排在两者之间
    fake = {
        "version": "0.9.0",
        "versionCode": 7,
        "releases": [
            {"version": "0.9.0", "date": "2026-01-01", "title": "九", "notes": ["n"]},
            {"version": "0.8.0", "date": "2025-12-01", "title": "八", "notes": ["n"]},
        ],
    }
    tmp = make_repo(changelog=fake)
    try:
        rc, out, err = release(tmp, ["0.10.0", "--title", "十", "--note", "n", "--no-build", "--no-push"])
        c.eq(rc, 0, "0.10.0 应被接受（%s）" % err.strip()[-200:])
        data = read_changelog_json(tmp)
        c.eq(data["version"], "0.10.0", "当前版本")
        c.eq(data["versionCode"], 8, "versionCode 7 → 8")
        c.eq([r["version"] for r in data["releases"]], ["0.10.0", "0.9.0", "0.8.0"], "数值序：0.10.0 在 0.9.0 之前")

        rc, out, err = release(tmp, ["0.10.1", "--title", "补丁", "--note", "n", "--no-build", "--no-push"])
        c.eq(rc, 0, "0.10.1 应被接受（%s）" % err.strip()[-200:])
        data = read_changelog_json(tmp)
        c.eq([r["version"] for r in data["releases"]], ["0.10.1", "0.10.0", "0.9.0", "0.8.0"],
             "数值序：0.10.1 > 0.10.0 > 0.9.0")
        c.eq(data["versionCode"], 9, "versionCode 8 → 9")
        # 0.9.1 比现在的当前版本 0.10.1 小，必须被拒
        rc, out, err = release(tmp, ["0.9.1", "--title", "倒退", "--note", "n", "--no-build", "--no-push"])
        c.ok(rc == 1, "低于当前版本 0.10.1 的 0.9.1 必须被拒（实际 %d）" % rc)
        c.ok("必须大于当前版本" in (out + err), "应提示必须大于当前版本")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 构建分支（假 gradle）：dist/ 出两个 APK + PC 工具 zip，SHA256SUMS 列三个且哈希对得上，且都不会被提交")
def _(c):
    nv = next_version(baseline(), 1)
    tmp = make_repo()
    try:
        fake_gradle = os.path.join(tmp, "fake-gradle.sh")
        _w(fake_gradle, STUB_GRADLE)
        os.chmod(fake_gradle, 0o755)
        rc, out, err = release(
            tmp,
            [nv, "--title", "构建分支", "--note", "n1", "--no-push"],
            env={"GRADLE": fake_gradle, "SDK": "/d/android_sdk", "JAVA_HOME": "/tmp/fake-java-home"},
        )
        c.eq(rc, 0, "构建分支退出码（stderr=%s）" % err.strip()[-400:])
        dist = os.path.join(tmp, "dist")
        names = sorted(os.listdir(dist))
        patcher = "CE2APK-Patcher-v%s.apk" % nv
        game = "CE2APK-Game-v%s-arm64-test.apk" % nv
        pczip = "ce2apk-pc-v%s.zip" % nv
        for want in (patcher, game, pczip, "SHA256SUMS.txt"):
            c.ok(want in names, "dist/ 应产出 %s（实际 %r）" % (want, names))
        c.ok("PC 工具包" in out, "release.sh 应打印 PC 工具 zip 的产出信息")
        # SHA256SUMS 列三个产物，哈希对得上
        sums = os.path.join(dist, "SHA256SUMS.txt")
        listed = {}
        if os.path.isfile(sums):
            with open(sums, encoding="utf-8") as f:
                for ln in (l.strip() for l in f if l.strip()):
                    parts = ln.split(None, 1)
                    if len(parts) == 2:
                        listed[parts[1].lstrip("*")] = parts[0]
            c.eq(sorted(listed.keys()), sorted([patcher, game, pczip]), "SHA256SUMS 应恰好列三个产物")
            for name, digest in listed.items():
                with open(os.path.join(dist, name), "rb") as f:
                    got = hashlib.sha256(f.read()).hexdigest()
                c.eq(digest, got, "%s 的 sha256 与 SHA256SUMS 一致" % name)
        # PC 工具 zip 是个真 zip，根前缀带版本号
        if pczip in names:
            import zipfile

            with zipfile.ZipFile(os.path.join(dist, pczip)) as z:
                names_in = z.namelist()
            c.ok(len(names_in) >= 20, "PC 工具 zip 应有 >=20 个条目（实际 %d）" % len(names_in))
            c.ok(all(n.startswith("ce2apk-pc-v%s/" % nv) for n in names_in),
                 "PC 工具 zip 根前缀应为 ce2apk-pc-v%s/" % nv)
        # 本地产物绝不入库（.gitignore + release.sh 里的 git rm --cached 兜底）
        rc, out_g, _ = git(tmp, "ls-files", "dist")
        tracked = [n for n in out_g.split() if n.endswith((".apk", ".zip")) or n.endswith("SHA256SUMS.txt")]
        c.eq(tracked, [], "dist/ 里的本地产物不得被提交（git ls-files dist）")
        # 工作区只剩 dist/ 里的本地产物（本地验证用，不入库；真仓库里它们被 .gitignore 盖住）
        rc, out_g, _ = git(tmp, "status", "--porcelain")
        dirty = [ln for ln in out_g.splitlines() if ln.strip() and not ln.strip().startswith("?? dist/")]
        c.eq(dirty, [], "除 dist/ 里的本地产物外，工作区应干净（%r）" % out_g.strip()[:200])
        # tag 打上了
        rc, out_g, _ = git(tmp, "tag", "-l", "v" + nv)
        c.eq(out_g.strip(), "v" + nv, "应打 tag v%s" % nv)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 参数里的引号/反斜杠/换行/中文原样写进 CHANGELOG.json（JSON 往返不丢不改）")
def _(c):
    nv = next_version(baseline(), 1)
    tmp = make_repo()
    try:
        title = '标题 "引号" \\ 反斜杠 与\t制表'
        n1 = '第一行\n第二行 "quoted" \\n 不是转义'
        n2 = "中文 · 全角，标点；以及 emoji 🚀"
        rc, out, err = release(tmp, [nv, "--title", title, "--note", n1, "--note", n2, "--no-build", "--no-push"])
        c.eq(rc, 0, "特殊字符发版退出码（%s）" % err.strip()[-300:])
        data = read_changelog_json(tmp)
        c.eq(data["releases"][0]["title"], title, "标题往返一致")
        c.eq(data["releases"][0]["notes"], [n1, n2], "notes 往返一致")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 产物命名：PATCHER/GAME 名带版本号，且与 CI 的命名模板一致")
def _(c):
    with open(os.path.join(ROOT, "tools", "release.sh"), encoding="utf-8") as f:
        sh = f.read()
    c.ok('PATCHER_OUT="dist/CE2APK-Patcher-v${VERSION}.apk"' in sh, "release.sh 的 Patcher 产物名应带版本号")
    c.ok('GAME_OUT="dist/CE2APK-Game-v${VERSION}-arm64-test.apk"' in sh, "release.sh 的 Game 产物名应带版本号")
    c.ok('PCZIP_OUT="dist/ce2apk-pc-v${VERSION}.zip"' in sh, "release.sh 的 PC 工具 zip 名应带版本号")
    c.ok('sha256sum "$(basename "$PATCHER_OUT")" "$(basename "$GAME_OUT")" "$(basename "$PCZIP_OUT")" > SHA256SUMS.txt' in sh,
         "SHA256SUMS 应覆盖三个产物（2 APK + PC 工具 zip）")
    c.ok('"$ROOT/tools/pack_pc_tool.py" --out "$ROOT/dist"' in sh, "release.sh 应调 tools/pack_pc_tool.py 打 PC 工具 zip")
    c.ok('for f in "$ROOT"/dist/ce2apk-pc-v*.zip' in sh, "应清理 dist/ 里旧版本号的 PC 工具 zip")
    c.ok('git rm --cached --quiet --ignore-unmatch' in sh, "本地产物（含 zip）绝不入库：git add -A 后兜底踢出索引")
    c.ok(sh.count('for f in "$ROOT"/dist/CE2APK-Game-*.apk') == 1 and sh.count('for f in "$ROOT"/dist/CE2APK-Patcher-*.apk') == 1,
         "应清理 dist/ 里旧版本号的产物（各一处 nullglob 循环）")
    with open(os.path.join(ROOT, ".github", "workflows", "ci.yml"), encoding="utf-8") as f:
        ci = f.read()
    c.ok('PATCHER="CE2APK-Patcher-v${VER}.apk"' in ci, "CI 的 Patcher 产物命名与 release.sh 一致")
    c.ok('GAME="CE2APK-Game-v${VER}-arm64-test.apk"' in ci, "CI 的 Game 产物命名与 release.sh 一致")
    c.ok('PCZIP="ce2apk-pc-v${VER}.zip"' in ci, "CI 的 PC 工具 zip 命名与 release.sh 一致")


# --------------------------------------------------------------------------- #
# 5. PC 桌面版 GUI 联动（tools/pc-gui/build.sh → dist/ce2apk-pc-gui-v<VER>-win64.zip）
# --------------------------------------------------------------------------- #
@case("release.sh × PC GUI（Windows 模拟）：自动跑 build.sh --no-selftest（透传 JDK/SDK、PC_GUI_SKIP_M0_BUILD=1）、"
      "zip 进 dist/ 并清旧版、SHA256SUMS 含它、产物不入库")
def _(c):
    nv = next_version(baseline(), 1)
    tmp = make_repo()
    try:
        fake_jdk = _install_pc_gui_stub(tmp)
        # 先放两个旧版本产物，验证会被清掉
        _w(os.path.join(tmp, "dist", "ce2apk-pc-gui-v0.0.1-win64.zip"), "OLDGUI")
        _w(os.path.join(tmp, "dist", "ce2apk-pc-gui-v0.0.2-win64.zip"), "OLDGUI2")
        rc, out, err = release(
            tmp, [nv, "--title", "GUI 联动", "--note", "n1", "--no-push"], env=_build_env(tmp, fake_jdk)
        )
        c.eq(rc, 0, "带 PC GUI 的构建分支退出码（stderr=%s）" % err.strip()[-400:])
        dist = os.path.join(tmp, "dist")
        names = sorted(os.listdir(dist))
        guizip = "ce2apk-pc-gui-v%s-win64.zip" % nv
        c.ok(guizip in names, "dist/ 应产出 %s（实际 %r）" % (guizip, names))
        c.eq([n for n in names if n.startswith("ce2apk-pc-gui-v") and n != guizip], [],
             "旧版本的 ce2apk-pc-gui-v*.zip 应被清掉")
        c.ok("PC 桌面版 GUI" in out or "pc-gui" in out, "release.sh 应打印 PC GUI 的产出信息")
        # 传参 / 环境：--no-selftest、PC_GUI_SKIP_M0_BUILD=1（[3/5] 已编过 payload.dex）、JDK / SDK 透传
        call = os.path.join(tmp, "tools", "pc-gui", "dist", "call.txt")
        c.ok(os.path.isfile(call), "应真的调用了 tools/pc-gui/build.sh（stub 会写 call.txt）")
        if os.path.isfile(call):
            with open(call, encoding="utf-8") as f:
                txt = f.read()
            c.ok("args=--no-selftest" in txt, "应带 --no-selftest（发版只出包，不跑 GUI 自测）：%r" % txt)
            c.ok("skip_m0=1" in txt, "应传 PC_GUI_SKIP_M0_BUILD=1（避免重复编刚编过的 payload.dex）：%r" % txt)
            c.ok("fakejdk" in txt, "JDK 应透传给 build.sh：%r" % txt)
            c.ok("android_sdk" in txt, "SDK 应透传给 build.sh：%r" % txt)
        # SHA256SUMS：四个产物（2 APK + PC 工具 zip + PC GUI zip），哈希对得上
        sums = os.path.join(dist, "SHA256SUMS.txt")
        listed = {}
        if os.path.isfile(sums):
            with open(sums, encoding="utf-8") as f:
                for ln in (l.strip() for l in f if l.strip()):
                    parts = ln.split(None, 1)
                    if len(parts) == 2:
                        listed[parts[1].lstrip("*")] = parts[0]
            want = sorted([
                "CE2APK-Patcher-v%s.apk" % nv,
                "CE2APK-Game-v%s-arm64-test.apk" % nv,
                "ce2apk-pc-v%s.zip" % nv,
                guizip,
            ])
            c.eq(sorted(listed.keys()), want, "SHA256SUMS 应列出 2 APK + PC 工具 zip + PC GUI zip")
            for name, digest in listed.items():
                with open(os.path.join(dist, name), "rb") as f:
                    c.eq(digest, hashlib.sha256(f.read()).hexdigest(), "%s 的 sha256 与 SHA256SUMS 一致" % name)
        else:
            c.fail("缺 dist/SHA256SUMS.txt")
        # 本地产物绝不入库
        rc2, out_g, _ = git(tmp, "ls-files", "dist")
        tracked = [n for n in out_g.split() if n.endswith((".apk", ".zip")) or n.endswith("SHA256SUMS.txt")]
        c.eq(tracked, [], "dist/ 里的本地产物（含 PC GUI zip）不得被提交")
        rc2, out_g, _ = git(tmp, "status", "--porcelain")
        dirty = [ln for ln in out_g.splitlines() if ln.strip() and not ln.strip().startswith("?? dist/")]
        c.eq(dirty, [], "除 dist/ 本地产物外工作区应干净（%r）" % out_g.strip()[:200])
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh × PC GUI：非 Windows / --no-pc-gui / SKIP_PC_GUI=1 / 缺 jpackage 四种情况友好跳过（不报错、不出 zip）")
def _(c):
    data = baseline()
    cases = [
        ("非 Windows（OSTYPE=linux-gnu）", {"OSTYPE": "linux-gnu"}, [], "非 Windows"),
        ("--no-pc-gui", {}, ["--no-pc-gui"], "--no-pc-gui"),
        ("SKIP_PC_GUI=1", {"SKIP_PC_GUI": "1"}, [], "SKIP_PC_GUI"),
        ("缺 JDK 21 jpackage", {"JDK": "/nonexistent-jdk"}, [], "jpackage"),
    ]
    for label, env_extra, args, want_msg in cases:
        tmp = make_repo()
        try:
            nv = next_version(data, 1)
            fake_jdk = _install_pc_gui_stub(tmp)
            env = _build_env(tmp, fake_jdk, **env_extra)
            rc, out, err = release(
                tmp, [nv, "--title", "跳过用例", "--note", "n1", "--no-push"] + args, env=env
            )
            c.eq(rc, 0, "%s：应正常退出（stderr=%s）" % (label, err.strip()[-300:]))
            c.ok(want_msg in out, "%s：应打印跳过原因（含 %r），实际：%r" % (label, want_msg, out.strip()[-300:]))
            dist = os.path.join(tmp, "dist")
            gui_zips = [n for n in os.listdir(dist) if n.startswith("ce2apk-pc-gui-v")]
            c.eq(gui_zips, [], "%s：不应产出 PC GUI zip" % label)
            call = os.path.join(tmp, "tools", "pc-gui", "dist", "call.txt")
            c.ok(not os.path.isfile(call), "%s：不应调用 tools/pc-gui/build.sh" % label)
            sums = os.path.join(dist, "SHA256SUMS.txt")
            with open(sums, encoding="utf-8") as f:
                listed = sorted(ln.split(None, 1)[1].lstrip("*")
                                for ln in (l.strip() for l in f if l.strip()) if len(ln.split(None, 1)) == 2)
            c.eq(listed, sorted([
                "CE2APK-Patcher-v%s.apk" % nv,
                "CE2APK-Game-v%s-arm64-test.apk" % nv,
                "ce2apk-pc-v%s.zip" % nv,
            ]), "%s：SHA256SUMS 仍只列三个产物（没有 GUI zip）" % label)
            rc2, out_g, _ = git(tmp, "tag", "-l", "v" + nv)
            c.eq(out_g.strip(), "v" + nv, "%s：发版本身应成功（tag v%s）" % (label, nv))
        finally:
            shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh 静态：--no-pc-gui 选项入存在 + PC GUI 产物名/清理/SHA256SUMS 追加/git rm 兜底 都在脚本里")
def _(c):
    with open(os.path.join(ROOT, "tools", "release.sh"), encoding="utf-8") as f:
        sh = f.read()
    c.ok("--no-pc-gui) NO_PC_GUI=1" in sh, "应支持 --no-pc-gui 选项")
    c.ok('NO_PC_GUI=0' in sh, "应有 NO_PC_GUI 默认值")
    c.ok('PCGZIP_OUT="dist/ce2apk-pc-gui-v${VERSION}-win64.zip"' in sh, "PC GUI 产物名应带版本号")
    c.ok('"$ROOT/tools/pc-gui/build.sh"' in sh and "--no-selftest" in sh,
         "应调用 tools/pc-gui/build.sh 并带 --no-selftest")
    c.ok("PC_GUI_SKIP_M0_BUILD=1" in sh, "应传 PC_GUI_SKIP_M0_BUILD=1（不重复编 payload.dex）")
    c.ok('for f in "$ROOT"/dist/ce2apk-pc-gui-v*.zip' in sh, "应清理 dist/ 里旧版本的 PC GUI zip")
    c.ok('"$PCGZIP_OUT" "dist/SHA256SUMS.txt"' in sh, "git rm --cached 兜底列表要覆盖 PC GUI zip")
    c.ok('sha256sum "$(basename "$PCGZIP_OUT")" >> SHA256SUMS.txt' in sh, "SHA256SUMS 要追加 PC GUI zip（有才加）")
    c.ok('msys*' in sh and 'cygwin*' in sh, "Windows 判定用 OSTYPE msys*/cygwin*")
    c.ok("非 Windows" in sh, "非 Windows 要有友好的跳过提示")
    c.ok("SKIP_PC_GUI" in sh, "支持 SKIP_PC_GUI=1 环境变量跳过")


# --------------------------------------------------------------------------- #
# 6. 回滚也要还原生成文件 / PC GUI 标记 / env 透传
# --------------------------------------------------------------------------- #
def _read(path):
    with open(path, "rb") as f:
        return f.read()


@case("release.sh 回滚：第 2 步自测失败后 ChangelogData.java（两份）也还原，不留脏生成文件、工作区干净")
def _(c):
    nv = next_version(baseline(), 1)
    tmp = make_repo(test_script=STUB_TEST_FAIL)
    try:
        gens = [
            os.path.join(tmp, "payload", "java", "src", "com", "ce2apk", "core", "ChangelogData.java"),
            os.path.join(tmp, "payload", "android", "lib", "src", "main", "java", "com", "ce2apk", "core",
                         "ChangelogData.java"),
        ]
        for g in gens:
            c.ok(os.path.isfile(g), "临时仓库里应有生成文件 %s（make_repo 要按真仓库复制）" % os.path.basename(g))
        before = [_read(g) for g in gens]
        rc, out, err = release(tmp, [nv, "--title", "回滚生成文件", "--note", "n1", "--no-build", "--no-push"])
        c.ok(rc != 0, "自测失败应非 0 退出（实际 %d）" % rc)
        for g, b in zip(gens, before):
            # 用摘要比而不是整份字节比：失败时的报错不会被 20KB 的 Java 源码淹没
            c.eq(hashlib.sha256(_read(g)).hexdigest(), hashlib.sha256(b).hexdigest(),
                 "%s 必须字节级还原（不能残留新版本号）" % os.path.relpath(g, tmp))
            c.ok(nv.encode() not in _read(g), "%s 里不得残留新版本号 v%s" % (os.path.basename(g), nv))
        # gen_changelog_java.py --check 必须重新通过（JSON 与生成文件同步）
        rc2, out2, err2 = run([sys.executable, "tools/gen_changelog_java.py", "--check"], cwd=tmp)
        c.eq(rc2, 0, "回滚后 ChangelogData 应与 CHANGELOG.json 同步（%s）" % (out2 + err2).strip()[-200:])
        rc2, out_g, _ = git(tmp, "status", "--porcelain")
        c.eq(out_g.strip(), "", "回滚后工作区应完全干净（%r）" % out_g.strip()[:300])
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh × PC GUI：BUILT_PC_GUI 标记 —— 跳过时 dist 里同版本号残留的旧 GUI zip 不得进 SHA256SUMS")
def _(c):
    data = baseline()
    nv = next_version(data, 1)
    tmp = make_repo()
    try:
        fake_jdk = _install_pc_gui_stub(tmp)
        stale = "ce2apk-pc-gui-v%s-win64.zip" % nv
        _w(os.path.join(tmp, "dist", stale), "STALE-GUI-ZIP")  # 上一轮同名残留
        rc, out, err = release(tmp, [nv, "--title", "跳过不误收", "--note", "n1", "--no-pc-gui", "--no-push"],
                               env=_build_env(tmp, fake_jdk))
        c.eq(rc, 0, "退出码（stderr=%s）" % err.strip()[-300:])
        with open(os.path.join(tmp, "dist", "SHA256SUMS.txt"), encoding="utf-8") as f:
            listed = sorted(ln.split(None, 1)[1].lstrip("*")
                            for ln in (l.strip() for l in f if l.strip()) if len(ln.split(None, 1)) == 2)
        c.ok(stale not in listed, "跳过后 SHA256SUMS 不得列入同版本残留旧 GUI zip（实际 %r）" % listed)
        c.eq(listed, sorted([
            "CE2APK-Patcher-v%s.apk" % nv,
            "CE2APK-Game-v%s-arm64-test.apk" % nv,
            "ce2apk-pc-v%s.zip" % nv,
        ]), "跳过后 SHA256SUMS 只列三个产物")
        # 对照：真构建时那个 zip 才会进去（且是本次新建的，不是残留）
        call = os.path.join(tmp, "tools", "pc-gui", "dist", "call.txt")
        c.ok(not os.path.isfile(call), "跳过后不应调用 tools/pc-gui/build.sh")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release.sh × PC GUI 环境透传：只设 JAVA_HOME（Windows 路径）时自动 cygpath -u 成 PCG_JDK；PY / SDK / JDK 都透传，"
      "[3/5] 的 m0/build.sh 也拿到 SDK")
def _(c):
    import tempfile as _tempfile

    nv = next_version(baseline(), 1)
    tmp = make_repo()
    logf = os.path.join(_tempfile.mkdtemp(prefix="ce2apk-stublog-"), "stub.log")
    try:
        fake_jdk = _install_pc_gui_stub(tmp)
        # 只给 JAVA_HOME（这里是 Windows 风格的反斜杠绝对路径），JDK 显式留空
        # SDK 也留空：验证 release.sh 自己初始化 SDK_DIR 并显式透传（不靠子进程继承）
        env = _build_env(tmp, fake_jdk, JDK="", JAVA_HOME=fake_jdk, SDK="", CE2APK_STUB_LOG=logf, PY="python")
        rc, out, err = release(tmp, [nv, "--title", "env 透传", "--note", "n1", "--no-push"], env=env)
        c.eq(rc, 0, "退出码（stderr=%s）" % err.strip()[-400:])
        call = os.path.join(tmp, "tools", "pc-gui", "dist", "call.txt")
        c.ok(os.path.isfile(call), "应调用了 tools/pc-gui/build.sh")
        txt = ""
        if os.path.isfile(call):
            with open(call, encoding="utf-8") as f:
                txt = f.read()
        c.ok("fakejdk" in txt, "JDK 未设时应从 JAVA_HOME（cygpath -u）转出 PCG_JDK 并透传：%r" % txt)
        # cygpath -u 的结果是 POSIX 路径；Windows 风格 JAVA_HOME 不应原样丢给 build.sh
        jdk_line = [ln for ln in txt.splitlines() if ln.startswith("jdk=")]
        if jdk_line:
            jdk_val = jdk_line[0][len("jdk="):]
            c.ok("\\" not in jdk_val, "PCG_JDK 应是 cygpath -u 后的 POSIX 路径（不含反斜杠）：%r" % jdk_val)
        c.ok("py=python" in txt, "PY 应透传给 build.sh：%r" % txt)
        sdk_line = [ln for ln in txt.splitlines() if ln.startswith("sdk=")]
        c.ok(sdk_line and "android_sdk" in sdk_line[0], "SDK 应透传给 build.sh：%r" % txt)
        # [3/5] 的 tools/m0/build.sh 也要拿到 SDK（SDK_DIR 在 [3/5] 之前就初始化）
        c.ok(os.path.isfile(logf), "stub m0/build.sh 应被调用并写日志")
        if os.path.isfile(logf):
            with open(logf, encoding="utf-8") as f:
                log = f.read()
            c.ok("sdk=/d/android_sdk" in log, "[3/5] 的 m0/build.sh 应收到 SDK=/d/android_sdk：%r" % log)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
        shutil.rmtree(os.path.dirname(logf), ignore_errors=True)
