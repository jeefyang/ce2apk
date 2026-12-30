#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
从根目录 CHANGELOG.json 生成注入端（悬浮面板）内置的 ChangelogData.java。

生成位置（两份保持一致，供 payload/java 与 payload/android 两个编译入口使用）：
  - payload/java/src/com/ce2apk/core/ChangelogData.java
  - payload/android/lib/src/main/java/com/ce2apk/core/ChangelogData.java

用法：
  python tools/gen_changelog_java.py           # 重新生成
  python tools/gen_changelog_java.py --check   # 只校验是否与 CHANGELOG.json 同步（CI / 发版脚本用）
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CHANGELOG = os.path.join(ROOT, "CHANGELOG.json")
TARGETS = [
    os.path.join(ROOT, "payload", "java", "src", "com", "ce2apk", "core", "ChangelogData.java"),
    os.path.join(ROOT, "payload", "android", "lib", "src", "main", "java", "com", "ce2apk", "core", "ChangelogData.java"),
]


def version_key(v):
    # 排序口径与 ChangelogDataTest.compare / Patcher VersionHistory 一致：
    # 同核心号时 正式版 > 预发布版（1.0.0 > 1.0.0-beta），预发布版之间按后缀字典序。
    s = v[1:] if v[:1] in ("v", "V") else v
    parts = re.split(r"[-+]", s, maxsplit=1)
    core = [int(x) if x.isdigit() else 0 for x in parts[0].split(".")]
    pre = parts[1] if len(parts) > 1 else ""
    return (core, 0 if pre else 1, pre)


def java_str(s):
    out = []
    for ch in str(s):
        if ch == "\\":
            out.append("\\\\")
        elif ch == '"':
            out.append('\\"')
        elif ch == "\n":
            out.append("\\n")
        elif ch == "\r":
            out.append("\\r")
        elif ch == "\t":
            out.append("\\t")
        else:
            out.append(ch)
    return '"' + "".join(out) + '"'


def render():
    with open(CHANGELOG, encoding="utf-8") as f:
        data = json.load(f)
    version = str(data["version"])
    releases = list(data["releases"])
    releases.sort(key=lambda r: version_key(str(r["version"])), reverse=True)

    versions = [str(r["version"]) for r in releases]
    dates = [str(r.get("date", "")) for r in releases]
    titles = [str(r.get("title", "")) for r in releases]
    notes = [[str(n) for n in (r.get("notes") or [])] for r in releases]

    lines = []
    lines.append("// 本文件由 tools/gen_changelog_java.py 根据仓库根目录 CHANGELOG.json 自动生成，请勿手改。")
    lines.append("package com.ce2apk.core;")
    lines.append("")
    lines.append("/**")
    lines.append(" * 注入端（悬浮面板）内置的版本记录：版本号、日期、标题与更新描述，按版本号从新到旧排列。")
    lines.append(" */")
    lines.append("public final class ChangelogData {")
    lines.append("    private ChangelogData() {}")
    lines.append("")
    lines.append("    /** 当前版本号（与 CHANGELOG.json 顶层 version 一致）。 */")
    lines.append("    public static final String VERSION = %s;" % java_str(version))
    lines.append("")
    lines.append("    /** 全部版本号，从新到旧。 */")
    lines.append("    public static final String[] VERSIONS = {")
    for v in versions:
        lines.append("            %s," % java_str(v))
    lines.append("    };")
    lines.append("")
    lines.append("    /** 每个版本的发布日期（YYYY-MM-DD）。 */")
    lines.append("    public static final String[] DATES = {")
    for d in dates:
        lines.append("            %s," % java_str(d))
    lines.append("    };")
    lines.append("")
    lines.append("    /** 每个版本的标题。 */")
    lines.append("    public static final String[] TITLES = {")
    for t in titles:
        lines.append("            %s," % java_str(t))
    lines.append("    };")
    lines.append("")
    lines.append("    /** NOTES[i] 为 VERSIONS[i] 的更新描述列表。 */")
    lines.append("    public static final String[][] NOTES = {")
    for notes_list in notes:
        if not notes_list:
            lines.append("            {},")
        else:
            lines.append("            {")
            for n in notes_list:
                lines.append("                    %s," % java_str(n))
            lines.append("            },")
    lines.append("    };")
    lines.append("")
    lines.append("    /** 版本记录条数。 */")
    lines.append("    public static final int COUNT = VERSIONS.length;")
    lines.append("}")
    lines.append("")
    return "\n".join(lines)


def main():
    check = "--check" in sys.argv[1:]
    content = render()
    stale = []
    for path in TARGETS:
        existing = None
        if os.path.isfile(path):
            with open(path, encoding="utf-8") as f:
                existing = f.read()
        if existing != content:
            stale.append(path)
            if not check:
                os.makedirs(os.path.dirname(path), exist_ok=True)
                with open(path, "w", encoding="utf-8", newline="\n") as f:
                    f.write(content)
    if check:
        if stale:
            for p in stale:
                print("过期: " + os.path.relpath(p, ROOT), file=sys.stderr)
            print("ChangelogData.java 与 CHANGELOG.json 不同步，请运行：python tools/gen_changelog_java.py", file=sys.stderr)
            sys.exit(1)
        print("ChangelogData.java 与 CHANGELOG.json 同步 OK（%d 个版本）" % len(json.load(open(CHANGELOG, encoding="utf-8"))["releases"]))
        return
    if stale:
        for p in stale:
            print("已生成: " + os.path.relpath(p, ROOT))
    else:
        print("ChangelogData.java 已是最新，无需改动")


if __name__ == "__main__":
    main()
