#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools/gen_changelog_java.py 的属性测试。

覆盖的历史修复点：
  - b323f28 / ed4059f：ChangelogData 由 CHANGELOG.json 生成，两棵生成树（payload/java 与 payload/android）必须一致
  - CI「校验注入端 ChangelogData 与 CHANGELOG.json 同步」：漂移时 --check 必须非 0
  - 生成器必须幂等、转义安全（含 " \\ 换行 制表 中文 的 title/notes 生成的 Java 必须能编译且往返一致）
  - 排序口径与 Java 端 ChangelogDataTest 一致（正式版 > 同核心号预发布版），从新到旧
"""
import json
import os
import re
import shutil
import sys
import tempfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import ROOT, case, find_java, find_javac, run, run_bytes  # noqa: E402

TARGETS = [
    ("payload", "java", "src", "com", "ce2apk", "core", "ChangelogData.java"),
    ("payload", "android", "lib", "src", "main", "java", "com", "ce2apk", "core", "ChangelogData.java"),
]

DRIVER = """import java.io.*;
import com.ce2apk.core.ChangelogData;

public class Driver {
  static PrintStream out;

  static void w(String s) throws Exception {
    byte[] b = s.getBytes("UTF-8");
    out.print(b.length);
    out.print(':');
    out.write(b, 0, b.length);
  }

  public static void main(String[] args) throws Exception {
    out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8");
    w(ChangelogData.VERSION);
    w(String.valueOf(ChangelogData.COUNT));
    for (int i = 0; i < ChangelogData.COUNT; i++) {
      w(ChangelogData.VERSIONS[i]);
      w(ChangelogData.DATES[i]);
      w(ChangelogData.TITLES[i]);
      w(String.valueOf(ChangelogData.NOTES[i].length));
      for (String n : ChangelogData.NOTES[i]) {
        w(n);
      }
    }
  }
}
"""

NASTY = {
    "version": "1.2.3",
    "versionCode": 9,
    "releases": [
        {  # 故意乱序 + 预发布版，验证生成器自己排序且口径与 Java 端一致
            "version": "1.0.0-beta",
            "date": "2026-01-02",
            "title": '预发布 "beta" \\ 测试\ttab',
            "notes": [
                "带引号 \"q\" 与反斜杠 \\ 以及字面量 \\n 不转义",
                "带换行\n第二行\r\n第三行",
                "中文 · 全角标点、以及 emoji 🚀 与 */ // %s { } $PATH `tick`",
            ],
        },
        {
            "version": "1.2.3",
            "date": "2026-03-04",
            "title": "最新版 \"quoted\" \\ backslash",
            "notes": ["n1\nn1-line2", "n2 \\\\ 双反斜杠", "n3 中文 \"引号\" 结尾"],
        },
        {
            "version": "0.9.1",
            "date": "2026-01-01",
            "title": "旧版",
            "notes": ["单条"],
        },
        {
            "version": "1.0.0",
            "date": "2026-02-01",
            "title": "1.0.0 正式版",
            "notes": [],
        },
    ],
}


def semver_key(v):
    """Java 端 ChangelogDataTest.compare 的口径：同核心号时 正式版 > 预发布版。"""
    s = v[1:] if v[:1] in ("v", "V") else v
    cut = len(s)
    for i, ch in enumerate(s):
        if ch in "-+":
            cut = i
            break
    core = [int(x) if x.isdigit() else 0 for x in s[:cut].split(".")] if s[:cut] else []
    pre = s[cut + 1:] if cut < len(s) else ""
    return (core, 1 if not pre else 0, pre)


def make_root(changelog_dict):
    """临时根目录：真实 gen_changelog_java.py + 自定义 CHANGELOG.json。"""
    tmp = tempfile.mkdtemp(prefix="ce2apk-gen-")
    os.makedirs(os.path.join(tmp, "tools"), exist_ok=True)
    shutil.copy2(
        os.path.join(ROOT, "tools", "gen_changelog_java.py"),
        os.path.join(tmp, "tools", "gen_changelog_java.py"),
    )
    with open(os.path.join(tmp, "CHANGELOG.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(changelog_dict, f, ensure_ascii=False, indent=2)
        f.write("\n")
    return tmp


def gen(tmp, *args):
    return run([sys.executable, os.path.join(tmp, "tools", "gen_changelog_java.py")] + list(args), cwd=tmp)


def target_paths(tmp):
    return [os.path.join(tmp, *parts) for parts in TARGETS]


def read_bytes(p):
    with open(p, "rb") as f:
        return f.read()


def template_warnings(src):
    """把生成文件里的 {{ }} 之类当模板的 ghost 检查：Java 源码里不应出现控制字符原文。"""
    return [ch for ch in ("\r", "\t") if ch in src]


# --------------------------------------------------------------------------- #
@case("真实仓库：gen_changelog_java.py --check 通过，且两棵生成树字节完全一致、LF 换行")
def _(c):
    rc, out, err = run([sys.executable, "tools/gen_changelog_java.py", "--check"])
    c.eq(rc, 0, "真实仓库 --check 必须通过（%s）" % (out + err).strip()[-200:])
    a, b = [os.path.join(ROOT, *t) for t in TARGETS]
    ba, bb = read_bytes(a), read_bytes(b)
    c.ok(ba == bb, "payload/java 与 payload/android 两份 ChangelogData.java 必须字节一致")
    c.ok(b"\r\n" not in ba, "生成文件必须用 LF 换行")
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        data = json.load(f)
    src = ba.decode("utf-8")
    c.ok('VERSION = "%s";' % data["version"] in src, "VERSION 常量应与顶层 version 一致")
    c.ok("COUNT = VERSIONS.length;" in src, "COUNT 由 VERSIONS 长度派生")


@case("gen_changelog_java.py 幂等：连跑两次字节一致、第二次报「已是最新」；两棵生成树内容一致")
def _(c):
    tmp = make_root(NASTY)
    try:
        rc, out, err = gen(tmp)
        c.eq(rc, 0, "首次生成（%s）" % (out + err).strip()[-200:])
        first = [read_bytes(p) for p in target_paths(tmp)]
        rc, out, err = gen(tmp)
        c.eq(rc, 0, "第二次生成（%s）" % (out + err).strip()[-200:])
        second = [read_bytes(p) for p in target_paths(tmp)]
        c.eq(second, first, "两次生成必须字节一致（幂等）")
        c.ok("已是最新" in out, "第二次应提示「已是最新，无需改动」，实际：%r" % out.strip()[-120:])
        c.ok(first[0] == first[1], "两棵生成树内容一致")
        c.ok(b"\r\n" not in first[0], "生成文件用 LF 换行")
        c.ok(all(t for t in first), "生成文件非空")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("gen_changelog_java.py --check：同步时 0，任一生成树漂移/缺失时非 0 且指出过期文件")
def _(c):
    tmp = make_root(NASTY)
    try:
        rc, out, err = gen(tmp)
        c.eq(rc, 0, "生成")
        rc, out, err = gen(tmp, "--check")
        c.eq(rc, 0, "刚生成完 --check 应通过（%s）" % (out + err).strip()[-200:])

        # 1) 第 1 棵树漂移
        p0, p1 = target_paths(tmp)
        with open(p0, "a", encoding="utf-8", newline="\n") as f:
            f.write("// 手工改了一行\n")
        rc, out, err = gen(tmp, "--check")
        c.ok(rc != 0, "生成树漂移时 --check 必须非 0（实际 %d）" % rc)
        c.ok("过期" in err and "ChangelogData.java" in err, "--check 应报出过期文件，实际 stderr：%r" % err.strip()[-200:])
        c.ok("// 手工改了一行" in read_bytes(p0).decode("utf-8"), "--check 不得修改文件（只读）")
        rc, *_ = gen(tmp)
        c.eq(rc, 0, "重新生成")
        c.ok(read_bytes(p0) == read_bytes(p1), "重新生成后两棵树又一致")

        # 2) 第 2 棵树缺失
        os.remove(p1)
        rc, out, err = gen(tmp, "--check")
        c.ok(rc != 0, "生成树缺失时 --check 必须非 0（实际 %d）" % rc)
        c.ok("ChangelogData.java" in err, "应报出缺失/过期文件")
        c.ok(not os.path.exists(p1), "--check 不应顺手把文件写出来")
        rc, *_ = gen(tmp)
        c.eq(rc, 0, "再次生成补回")

        # 3) CHANGELOG.json 改了但没重新生成
        with open(os.path.join(tmp, "CHANGELOG.json"), encoding="utf-8") as f:
            data = json.load(f)
        data["version"] = "9.9.9"
        with open(os.path.join(tmp, "CHANGELOG.json"), "w", encoding="utf-8", newline="\n") as f:
            json.dump(data, f, ensure_ascii=False, indent=2)
        rc, out, err = gen(tmp, "--check")
        c.ok(rc != 0, "CHANGELOG 变更后未重新生成时 --check 必须非 0（实际 %d）" % rc)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("gen_changelog_java.py 排序：乱序输入 → VERSIONS 从新到旧，口径与 Java 端一致（正式版 > 预发布版），数组长度一致")
def _(c):
    tmp = make_root(NASTY)
    try:
        rc, out, err = gen(tmp)
        c.eq(rc, 0, "生成（%s）" % (out + err).strip()[-200:])
        js = read_bytes(target_paths(tmp)[0]).decode("utf-8")
        # 解析 VERSIONS 数组
        m = re.search(r"VERSIONS = \{(.*?)\};", js, re.S)
        versions = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(1))
        want = ["1.2.3", "1.0.0", "1.0.0-beta", "0.9.1"]
        c.eq(versions, want, "VERSIONS 顺序（正式版 1.0.0 必须排在 1.0.0-beta 之前）")
        keys = [semver_key(v) for v in versions]
        c.ok(keys == sorted(keys, reverse=True), "VERSIONS 必须从新到旧")
        c.eq(len(versions), 4, "COUNT 条数")
        for arr in ("DATES", "TITLES"):
            mm = re.search(arr + r" = \{(.*?)\};", js, re.S)
            c.ok(mm is not None, "生成内容应含 %s 数组" % arr)
            # 每个吸入的条目占一行且以双引号开头（java_str 把换行转义掉了，所以总是一行）
            cnt = len([ln for ln in mm.group(1).splitlines() if ln.strip().startswith('"')])
            c.eq(cnt, len(versions), "%s 数组条目数应与 VERSIONS 一致" % arr)
        # 空 notes 的版本生成 `{},` 而不是非法语法
        c.ok("{}," in js, "notes 为空时应生成 `{},`")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("gen_changelog_java.py 转义安全：含 \" \\ 换行 制表 中文 emoji 的生成文件能用 javac 编译且运行取值与 JSON 完全一致")
def _(c):
    javac, java = find_javac(), find_java()
    if not javac or not java:
        c.fail("找不到 javac/java，无法验证生成文件可编译（本机应装 JDK）")
        return
    tmp = make_root(NASTY)
    try:
        rc, out, err = gen(tmp)
        c.eq(rc, 0, "生成（%s）" % (out + err).strip()[-300:])
        outdir = os.path.join(tmp, "classes")
        os.makedirs(outdir, exist_ok=True)
        driver = os.path.join(tmp, "Driver.java")
        with open(driver, "w", encoding="utf-8", newline="\n") as f:
            f.write(DRIVER)
        rc, out, err = run(
            [javac, "-encoding", "UTF-8", "-d", outdir, target_paths(tmp)[0], driver], cwd=tmp
        )
        c.eq(rc, 0, "javac 编译生成的 ChangelogData 必须通过（%s）" % (out + err).strip()[-400:])
        if rc != 0:
            return
        rc, raw, err = run_bytes([java, "-Dfile.encoding=UTF-8", "-cp", outdir, "Driver"], cwd=tmp)
        c.eq(rc, 0, "Driver 运行（%s）" % err.strip()[-200:])
        vals = parse_len_prefixed(raw)
        if not c.ok(vals is not None, "Driver 输出解析失败：%r" % raw[:120]):
            return
        it = iter(vals)
        got_version = next(it)
        got_count = int(next(it))
        c.eq(got_version, NASTY["version"], "VERSION 常量往返")
        want = sorted(NASTY["releases"], key=lambda r: semver_key(r["version"]), reverse=True)
        c.eq(got_count, len(want), "COUNT")
        for exp in want:
            v = next(it)
            d = next(it)
            t = next(it)
            n = int(next(it))
            notes = [next(it) for _ in range(n)]
            c.eq(v, exp["version"], "版本号往返")
            c.eq(d, exp["date"], "日期往返")
            c.eq(t, exp["title"], "标题往返（转义安全）")
            c.eq(notes, exp["notes"], "v%s 的 notes 往返（转义安全）" % exp["version"])

        # 生成源码里不应出现裸的控制字符（\t、\r）
        src = read_bytes(target_paths(tmp)[0]).decode("utf-8")
        c.eq(template_warnings(src), [], "生成源码里不应出现裸 CR/TAB 控制字符")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def parse_len_prefixed(raw):
    """解析 `长度:字节` 序列。"""
    out = []
    i = 0
    n = len(raw)
    while i < n:
        j = raw.find(b":", i)
        if j < 0:
            return None
        try:
            ln = int(raw[i:j])
        except ValueError:
            return None
        start = j + 1
        end = start + ln
        if end > n:
            return None
        out.append(raw[start:end].decode("utf-8"))
        i = end
    return out
