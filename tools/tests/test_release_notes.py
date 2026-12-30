#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools/ci/release_notes.py 的属性测试。

覆盖的历史修复点：
  - ed4059f：产物文件名自 v0.8.0 起带版本号 → Release 说明里的下载文件名必须跟着带版本号
  - v0.8.1 统一签名 → 说明文字不能再写「debug 签名」
  - 4bf74f0：Release 任务从 tag 里取 CHANGELOG.json 后喂给本脚本 → 给定 CHANGELOG + tag 输出必须稳定
  - 未知 tag 必须降级而不是崩（workflow_dispatch 可以填任意 tag）
"""
import json
import os
import shutil
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import ROOT, case, run  # noqa: E402

SCRIPT = os.path.join("tools", "ci", "release_notes.py")


def notes_for(changelog_path, tag):
    return run([sys.executable, SCRIPT, changelog_path, tag])


def with_changelog(data):
    tmp = tempfile.mkdtemp(prefix="ce2apk-notes-")
    p = os.path.join(tmp, "CHANGELOG.json")
    with open(p, "w", encoding="utf-8", newline="\n") as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    return tmp, p


@case("release_notes.py：CHANGELOG 里每个版本都能生成「标题 + 全部 notes + 日期」，且下载文件名带版本号")
def _(c):
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        data = json.load(f)
    for rel in data["releases"]:
        ver = rel["version"]
        rc, out, err = notes_for("CHANGELOG.json", "v" + ver)
        c.eq(rc, 0, "v%s 生成退出码（%s）" % (ver, err.strip()[-200:]))
        first = out.splitlines()[0] if out else ""
        c.eq(first, ("## v%s %s" % (ver, rel["title"])).rstrip(), "v%s 标题行" % ver)
        c.ok("发布日期：%s" % rel["date"] in out, "v%s 应含发布日期" % ver)
        for n in rel["notes"]:
            c.ok(("- %s" % n) in out, "v%s 应逐条列出 note：%s" % (ver, n[:30]))
        c.ok(out.endswith("\n"), "v%s 输出应以换行结尾" % ver)
        c.ok("  \n" not in out, "v%s 不应有行尾多余空格" % ver)
        # 下载文件名必须与 Release 资产一致（带版本号，见 release.sh / ci.yml）
        c.ok("`CE2APK-Patcher-v%s.apk`" % ver in out, "v%s 下载段应写带版本号的 Patcher 文件名" % ver)
        c.ok("`CE2APK-Game-v%s-arm64-test.apk`" % ver in out, "v%s 下载段应写带版本号的 Game 文件名" % ver)
        c.ok("`ce2apk-pc-v%s.zip`" % ver in out, "v%s 下载段应列出 PC 端工具 zip（带版本号）" % ver)
        c.ok("PC 端" in out and "tools/m0/README.md" in out, "v%s 应说明 PC 工具是什么、看哪个 README" % ver)
        c.ok("`SHA256SUMS.txt`" in out, "v%s 应列出 SHA256SUMS.txt" % ver)
        c.ok("上面三个文件" in out, "v%s 应说明 SHA256SUMS 覆盖三个文件（2 APK + zip）" % ver)
        c.ok("Patcher-debug.apk" not in out and "CE2APK-Game-arm64-test.apk" not in out,
             "v%s 不得再出现旧的无版本号文件名" % ver)
        c.ok("debug 签名" not in out, "v%s 自 v0.8.1 统一签名后不得再写「debug 签名」" % ver)


@case("release_notes.py：tag 大小写/v 前缀都能匹配；未知 tag 降级不崩（rc=0、无 traceback）")
def _(c):
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        data = json.load(f)
    rel = data["releases"][0]
    ver = rel["version"]
    base = notes_for("CHANGELOG.json", "v" + ver)[1]
    for tag in (ver, "V" + ver, "v" + ver, " " + ver + " "):
        rc, out, err = notes_for("CHANGELOG.json", tag)
        c.eq(rc, 0, "tag=%r 退出码" % tag)
        c.eq(out, base, "tag=%r 输出应与 v%s 完全一致" % (tag, ver))
    # 未知 tag 的候选里剔掉 CHANGELOG 里真实存在的版本，避免哪天它真的发布过
    released = {str(r.get("version")) for r in data["releases"]}
    unknown_tags = [t for t in ("v999.0.0", "v1.0.0-unknown", "vnot-a-version") if t.lstrip("vV") not in released]
    c.ok(len(unknown_tags) == 3, "应有 3 个确定不存在的未知 tag，实际 %r" % (unknown_tags,))
    for tag in unknown_tags:
        rc, out, err = notes_for("CHANGELOG.json", tag)
        c.eq(rc, 0, "未知 tag %r 不应崩（rc=%d，stderr=%s）" % (tag, rc, err.strip()[-200:]))
        c.ok("Traceback" not in err, "未知 tag %r 不得抛 traceback" % tag)
        c.ok(("## CE2APK %s" % tag) in out, "未知 tag %r 应输出降级标题" % tag)
        c.ok("没有这个版本" in out, "未知 tag %r 应说明找不到记录" % tag)
        c.ok("### 下载" in out, "未知 tag %r 也应给出下载段" % tag)


@case("release_notes.py：缺少参数 rc=2；空 CHANGELOG（无 releases）与空 notes 不崩")
def _(c):
    rc, out, err = run([sys.executable, SCRIPT])
    c.eq(rc, 2, "无参数应 rc=2")
    c.ok("Traceback" not in err, "无参数不得抛 traceback")
    rc, out, err = run([sys.executable, SCRIPT, "CHANGELOG.json"])
    c.eq(rc, 2, "只给一个参数应 rc=2")

    tmp, p = with_changelog({"version": "9.9.9", "versionCode": 1, "releases": []})
    try:
        rc, out, err = notes_for(p, "v9.9.9")
        c.eq(rc, 0, "空 releases 时不应崩（%s）" % err.strip()[-200:])
        c.ok("## CE2APK v9.9.9" in out, "空 releases 走降级分支")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    tmp, p = with_changelog(
        {
            "version": "2.0.0",
            "versionCode": 2,
            "releases": [
                {
                    "version": "2.0.0",
                    "date": "2027-01-01",
                    "title": "空 notes 用例",
                    "notes": [],
                }
            ],
        }
    )
    try:
        rc, out, err = notes_for(p, "v2.0.0")
        c.eq(rc, 0, "空 notes 退出码")
        c.ok("### 更新描述" not in out, "notes 为空时不应输出空的「更新描述」小节")
        c.ok("## v2.0.0 空 notes 用例" in out, "标题仍应输出")
        c.ok("`CE2APK-Patcher-v2.0.0.apk`" in out, "下载文件名用该版本号")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release_notes.py：notes 原样保留（顺序、含引号/反斜杠/中文/长文本），不截断不转义")
def _(c):
    notes = [
        '第一条 "带引号" 与 \\ 反斜杠',
        "第二条 中文 · 长文本" + "。" * 200,
        "第三条 `backtick` 与 *星号* 与 _下划线_",
        "第四条：A|B 与 $HOME 与 {brace}",
    ]
    tmp, p = with_changelog(
        {
            "version": "3.0.0",
            "versionCode": 3,
            "releases": [
                {"version": "3.0.0", "date": "2027-02-02", "title": '标题 "Q"', "notes": notes}
            ],
        }
    )
    try:
        rc, out, err = notes_for(p, "v3.0.0")
        c.eq(rc, 0, "退出码（%s）" % err.strip()[-200:])
        c.eq(out.splitlines()[0], '## v3.0.0 标题 "Q"', "标题原样输出")
        got = [ln[2:] for ln in out.splitlines() if ln.startswith("- ") and "SHA256" not in ln][: len(notes)]
        c.eq(got, notes, "notes 必须原样、按顺序、不截断输出")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("release_notes.py：同一份 CHANGELOG 输出确定性（同输入两次输出字节一致）")
def _(c):
    # 取当前版本（动态读，不写死）来跑确定性
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        tag = "v" + str(json.load(f)["releases"][0]["version"])
    rc1, out1, _ = notes_for("CHANGELOG.json", tag)
    rc2, out2, _ = notes_for("CHANGELOG.json", tag)
    c.eq((rc1, rc2), (0, 0), "两次退出码")
    c.eq(out1, out2, "同输入两次输出必须一致")
