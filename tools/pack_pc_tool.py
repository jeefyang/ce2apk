#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 PC 端全量打包工具打成 Release 附件 zip（`ce2apk-pc-v<版本>.zip`）。

包里是「拿来就能在 PC 上给安卓 APK 打补丁」的最小集合：
  tools/m0/{build,run,dynboot,verify}.sh + ce2apk.jks + README.md + src/**
  payload/java/src/**（Boot/core）、payload/android/.../ui/**（悬浮面板）
  payload/native/out/libscan-{arm64-v8a,armeabi-v7a,x86_64,x86}.so（4 个 ABI）
  core/c/ce2apk_core.c|.h、CHANGELOG.json、一个小夹具（hello.apk / game.apk）
  + 顶层 PC-TOOL-README.txt（依赖与三条命令）
解压后保持仓库相对路径（脚本用 dirname ../.. 找 ROOT）。

用法：
  python tools/pack_pc_tool.py                 # → dist/ce2apk-pc-v<版本>.zip
  python tools/pack_pc_tool.py --out stage     # CI 用：→ stage/ce2apk-pc-v<版本>.zip
  python tools/pack_pc_tool.py --list          # 只列会打包哪些文件，不写 zip
  python tools/pack_pc_tool.py --version 0.9.0 --root /path/to/repo --out /tmp/x

特点：
  · 版本号从 CHANGELOG.json 现读（单一数据源），zip 内也带一份 CHANGELOG.json
  · 同样输入 → 字节完全一致（固定时间戳 = 该版本发布日期、固定权限位、固定顺序），sha256 可复现
  · 不带 tools/m0/build/、out/、compat/、dist/、*.idsig、__pycache__
  · 缺文件就直接报错，不会糊一个半残的包
"""
import argparse
import json
import os
import sys
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# 打包后根目录前缀：ce2apk-pc-v<版本>/
PREFIX_TMPL = "ce2apk-pc-v%s"

# 必带的单文件（缺一个就失败）
REQUIRED = [
    "CHANGELOG.json",
    "tools/m0/build.sh",
    "tools/m0/run.sh",
    "tools/m0/dynboot.sh",
    "tools/m0/verify.sh",
    "tools/m0/ce2apk.jks",
    "tools/m0/README.md",
    "tools/m0/src/com/ce2apk/m0/PatchTool.java",
    "tools/m0/src/com/ce2apk/m0/Axml.java",
    "tools/m0/src/com/ce2apk/m0/DexInfo.java",
    "tools/m0/src/com/ce2apk/m0/DexDefinal.java",
    "payload/java/src/com/ce2apk/Boot.java",
    "payload/android/lib/src/main/java/com/ce2apk/ui/Overlay.java",
    "core/c/ce2apk_core.c",
    # 4 个 ABI 的载荷 so：run.sh 按原包 lib/<abi>/ 自动配齐，缺哪个都会 exit 4
    "payload/native/out/libscan-arm64-v8a.so",
    "payload/native/out/libscan-armeabi-v7a.so",
    "payload/native/out/libscan-x86_64.so",
    "payload/native/out/libscan-x86.so",
]

# 递归 glob（相对仓库根）
GLOBS = [
    "tools/pack_pc_tool.py",  # 自带打包脚本：解压出来的目录里也能重新打包（自洽）
    "tools/m0/src/**/*.java",
    "tools/m0/fixtures/hello.apk",
    "tools/m0/fixtures/game.apk",
    "tools/m0/fixtures/hello/**",
    "tools/m0/fixtures/game/**",
    "tools/m0/test_pc_patcher.sh",
    "payload/java/src/**/*.java",
    "payload/android/lib/src/main/java/com/ce2apk/ui/*.java",
    "core/c/ce2apk_core.h",
]

# 即使被 glob 扫到也不许进包的（路径前缀在 _allowed() 里判）
FORBIDDEN_SUFFIX = (".idsig", ".pyc", ".pyo", ".class", ".dex", ".log")

README_NAME = "PC-TOOL-README.txt"


def version_info(root):
    """从 CHANGELOG.json 读当前版本与它的发布日期（单一数据源）。"""
    with open(os.path.join(root, "CHANGELOG.json"), encoding="utf-8") as f:
        data = json.load(f)
    ver = str(data["version"])
    date = ""
    for r in data.get("releases") or []:
        if str(r.get("version")) == ver:
            date = str(r.get("date") or "")
            break
    return ver, date


def _allowed(rel):
    """排除目录 / 后缀 / 明显不该进包的东西。

    注意：`payload/native/out/` 是要的（里面是 4 个 ABI 的 libscan-*.so），
    所以这里按**路径前缀**排除，而不是按「路径里含 /out/」。
    """
    if rel.endswith(FORBIDDEN_SUFFIX):
        return False
    segs = rel.split("/")
    if "__pycache__" in segs or ".git" in segs:
        return False
    if rel.startswith(("out/", "compat/", "dist/", "tools/m0/out/", "tools/m0/build/")):
        return False
    if rel.startswith("tools/m0/fixtures/hermit-"):  # 5 MB 反向夹具，没必要
        return False
    return True


def _glob(root, pattern):
    """递归 glob（支持 `**`）。"""
    import glob as _g

    hits = _g.glob(os.path.join(root, pattern.replace("/", os.sep)), recursive=True)
    out = []
    for h in hits:
        if os.path.isfile(h):
            out.append(os.path.relpath(h, root).replace(os.sep, "/"))
    return out


def collect(root):
    """返回 (要打包的相对路径列表（已排序）, 缺失的必需文件列表)。"""
    missing = [r for r in REQUIRED if not os.path.isfile(os.path.join(root, r))]
    files = set(REQUIRED)
    for pat in GLOBS:
        for rel in _glob(root, pat):
            files.add(rel)
    files = {f for f in files if _allowed(f)}
    return sorted(files), missing


def readme_text(ver, date):
    return """CE2APK PC 端全量打包器 v{ver}（从仓库 tag v{ver} 打包{date}）

==================== 这个包能干什么 ====================
在 PC（Windows Git Bash / Linux / macOS）上给任意安卓 APK 打补丁：
  改 AndroidManifest 的 application@name → 注入 payload.dex（含悬浮面板 UI）
  → 注入 libscan-*.so（按原包 lib/<abi>/ 自动配齐，4 个 ABI 都在包里）
  → zipalign 对齐（16 KiB 页）→ apksigner 签名 → 产物逐项自检。
自定义 Application 即使是 final（多数 R8 混淆过的 App 都是）也会自动去 ACC_FINAL
（DexDefinal）后走动态 Bootstrap，面板照样有。

==================== 依赖（必需） ====================
  JDK 11+       ：JDK=<JDK 根目录>        （默认 /d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot）
  Android SDK   ：SDK=<SDK 根目录>        （默认 /d/android_sdk）
                  需要 build-tools 35.0.1（d8 / zipalign / apksigner）
                  与 platforms/android-35/android.jar
                  可用 BT=... / AJ=... 单独覆盖这两个路径
  python3       ：PY=<python>             （Windows 上默认找 python，其余默认找 python3）
  另外 zipalign/apksigner 之外不需要别的；adb 只有 verify.sh（设备侧验收）才用。

==================== 三条命令跑起来 ====================
  bash tools/m0/build.sh                                   # 编译 payload.dex + PatchTool/DexDefinal/DexInfo
  bash tools/m0/run.sh tools/m0/fixtures/game.apk out/game-patched.apk   # 试手：自带测试小游戏
  bash tools/m0/run.sh /path/to/some.apk out/some-patched.apk            # 真目标：自动配齐 so
  adb install -r out/some-patched.apk                      # 签名用包内 tools/m0/ce2apk.jks（alias ce2apk，密码 android）

  Windows Git Bash 例子（路径按本机改）：
    JDK="/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot" SDK=/d/android_sdk \\
      bash tools/m0/run.sh compat/x.apk out/x-patched.apk

  只想看看会配哪些 so（不打补丁）：
    CE2_LIST_SOS=1 bash tools/m0/run.sh in.apk /tmp/x.apk

==================== 包里有什么 ====================
  tools/m0/build.sh run.sh dynboot.sh verify.sh ce2apk.jks README.md
  tools/m0/src/com/ce2apk/m0/*.java（PatchTool / Axml / DexInfo / DexDefinal）
  tools/m0/fixtures/hello.apk、game.apk（试手用；hermit/ 5 MB 反向夹具没带）
  payload/java/src/**（Boot + core）、payload/android/.../ui/**（悬浮面板）
  payload/native/out/libscan-arm64-v8a.so / armeabi-v7a / x86_64 / x86（载荷 so，已编好）
  core/c/ce2apk_core.c、ce2apk_core.h、CHANGELOG.json
  没有 tools/m0/build/ 和 out/：第一次跑 build.sh 会自己生成。

==================== 环境变量一览 ====================
  JDK SDK BT AJ PY SOS_DIR（载荷 so 目录，默认 payload/native/out）
  ZIPALIGN / APKSIGNER_JAR / KS（keystore 路径）也可覆盖。
  缺工具时脚本会直接报错并告诉你用哪个变量覆盖。

细节看 tools/m0/README.md。
""".format(ver=ver, date=("，" + date) if date else "")


def _mode_for(rel):
    """统一权限位（Windows 检出没有可执行位，靠这里给 .sh 补上 755）。"""
    if rel.endswith(".sh"):
        return 0o755
    return 0o644


def _date_time(date_str):
    """zip 条目时间戳：用该版本发布日期（保证同输入 → 同字节），没日期就退回 1980-01-01。"""
    try:
        y, m, d = (int(x) for x in date_str.split("-"))
        if y >= 1980:
            return (y, m, d, 0, 0, 0)
    except Exception:  # noqa: BLE001
        pass
    return (1980, 1, 1, 0, 0, 0)


def build_zip(out_path, root, ver, date, files):
    """写 zip（确定性），返回 (条目数, sha256)。"""
    import hashlib

    prefix = PREFIX_TMPL % ver
    dt = _date_time(date)
    os.makedirs(os.path.dirname(os.path.abspath(out_path)) or ".", exist_ok=True)
    entries = []
    for rel in files:
        with open(os.path.join(root, rel), "rb") as f:
            entries.append((prefix + "/" + rel, f.read(), _mode_for(rel)))
    readme = readme_text(ver, date).encode("utf-8")
    entries.append((prefix + "/" + README_NAME, readme, 0o644))
    entries.sort(key=lambda e: e[0])

    tmp = out_path + ".tmp"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as zf:
        for arcname, data, mode in entries:
            zi = zipfile.ZipInfo(arcname, date_time=dt)
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = (mode & 0xFFFF) << 16
            zi.create_system = 3  # Unix：解压时按 external_attr 还原权限位（.sh 才有可执行位）
            zf.writestr(zi, data)
    os.replace(tmp, out_path)
    with open(out_path, "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()
    return len(entries), digest


def main(argv=None):
    ap = argparse.ArgumentParser(description="把 PC 端打包工具打成 Release 附件 zip")
    ap.add_argument("--root", default=ROOT, help="仓库根目录（默认按本脚本位置推）")
    ap.add_argument("--out", default=None, help="输出目录（默认 <root>/dist）；文件名固定 ce2apk-pc-v<版本>.zip")
    ap.add_argument("--version", default=None, help="覆盖版本号（默认读 CHANGELOG.json）")
    ap.add_argument("--list", action="store_true", help="只列出会打包的文件，不写 zip")
    args = ap.parse_args(argv)

    root = os.path.abspath(args.root)
    ver, date = version_info(root)
    if args.version:
        ver = args.version.lstrip("vV")
    files, missing = collect(root)

    if missing:
        print("FAIL: 缺这些必需文件，打不了包：", file=sys.stderr)
        for m in missing:
            print("  - " + m, file=sys.stderr)
        return 2

    prefix = PREFIX_TMPL % ver
    if args.list:
        for rel in files:
            print(prefix + "/" + rel)
        print(prefix + "/" + README_NAME)
        print("共 %d 个文件" % (len(files) + 1))
        return 0

    out_dir = args.out or os.path.join(root, "dist")
    out_path = os.path.join(out_dir, "ce2apk-pc-v%s.zip" % ver)
    count, digest = build_zip(out_path, root, ver, date, files)
    size = os.path.getsize(out_path)
    print("PC 工具包：%s" % out_path)
    print("  %d 个条目，%d bytes（%.1f KB），sha256 %s" % (count, size, size / 1024.0, digest))
    print("  OK  root=%s  version=v%s  date=%s" % (prefix + "/", ver, date or "-"))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
