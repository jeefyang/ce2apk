#!/usr/bin/env python3
"""从 CHANGELOG.json 生成 GitHub Release 说明（markdown）。

用法：python3 tools/ci/release_notes.py CHANGELOG.json <tag>
  tag 可以是 v0.7.0 / 0.7.0 / 0.7.0-beta.1；找不到对应条目时降级为通用说明 + 提交范围。
输出写到 stdout，由 workflow 重定向成 RELEASE_NOTES.md。
"""
import json
import sys


def norm(v: str) -> str:
    v = str(v or "").strip()
    return v[1:] if v[:1] in ("v", "V") else v


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__, file=sys.stderr)
        return 2
    changelog_path, tag = sys.argv[1], sys.argv[2]
    want = norm(tag)

    with open(changelog_path, encoding="utf-8") as f:
        data = json.load(f)

    releases = data.get("releases") or []
    rel = next((r for r in releases if norm(r.get("version")) == want), None)
    # 产物文件名自 v0.8.0 起带版本号（见 tools/release.sh 的 PATCHER_OUT / GAME_OUT 与 ci.yml 的 stage/ 命名）
    ver = norm(rel.get("version")) if rel is not None else want

    out = []
    if rel is not None:
        title = str(rel.get("title") or "").strip()
        out.append(f"## v{rel.get('version')} {title}".rstrip())
        if rel.get("date"):
            out.append("")
            out.append(f"发布日期：{rel['date']}")
        notes = rel.get("notes") or []
        if notes:
            out.append("")
            out.append("### 更新描述")
            out.extend(f"- {n}" for n in notes)
    else:
        out.append(f"## CE2APK {tag}")
        out.append("")
        out.append("CHANGELOG.json 中没有这个版本的记录，详见仓库提交历史。")

    out += [
        "",
        "### 下载",
        "",
        f"- `CE2APK-Patcher-v{ver}.apk` — 打包器 App（仓库内置签名，可直接 `adb install` 或在线更新覆盖安装）",
        f"- `CE2APK-Game-v{ver}-arm64-test.apk` — 注入测试用游戏包（arm64）",
        f"- `ce2apk-pc-v{ver}.zip` — PC 端全量打包器（在电脑上给手机 APK 打补丁；解压后看 `PC-TOOL-README.txt` / `tools/m0/README.md`）",
        "- `SHA256SUMS.txt` — 上面三个文件的 SHA-256",
        "",
        "版本号与更新描述来源：仓库根 `CHANGELOG.json`（App 内「版本记录」卡片同源）。",
        "",
    ]
    sys.stdout.write("\n".join(out))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
