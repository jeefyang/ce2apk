#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools/pack_pc_tool.py 的属性测试（PC 端工具包 zip）。

关注的不变量：
  · 包里保持仓库相对路径，根目录只有一层 `ce2apk-pc-v<版本>/`
  · 必需文件齐（tools/m0 脚本+src+keystore、payload 源、4 个 ABI 的 so、core/c、README）
  · 不该进包的绝不进（tools/m0/build/、out/、dist/、compat/、*.idsig、__pycache__、5MB hermit 夹具）
  · .sh 有可执行位（解压即可 `bash tools/m0/build.sh`）
  · 版本号跟着 CHANGELOG.json 走；同样输入 → 字节一致（sha256 可复现）
  · 缺文件直接失败（exit 2 + 列出缺谁），不会糊半残的包
  · 解压出来的目录里脚本能自己找到 ROOT（`dirname ../..`），缺 JDK/SDK 时给清晰提示
"""
import hashlib
import json
import os
import shutil
import sys
import tempfile
import zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import ROOT, _norm_path, case, find_java, run  # noqa: E402

SCRIPT = os.path.join("tools", "pack_pc_tool.py")

# 包里必须有的（相对 zip 根前缀）
MUST_HAVE = [
    "PC-TOOL-README.txt",
    "CHANGELOG.json",
    "tools/pack_pc_tool.py",  # 自带打包脚本，解压目录里也能重新打包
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
    "tools/m0/fixtures/hello.apk",
    "tools/m0/fixtures/game.apk",
    "payload/java/src/com/ce2apk/Boot.java",
    "payload/android/lib/src/main/java/com/ce2apk/ui/Overlay.java",
    "payload/native/out/libscan-arm64-v8a.so",
    "payload/native/out/libscan-armeabi-v7a.so",
    "payload/native/out/libscan-x86_64.so",
    "payload/native/out/libscan-x86.so",
    "core/c/ce2apk_core.c",
]

MUST_NOT_HAVE_PARTS = ("/tools/m0/build/", "/dist/", "/compat/", "__pycache__", "hermit")


def current_version():
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        return str(json.load(f)["version"])


def usable_jdk():
    """找一个**真实可用**的 JDK 根目录，供解压目录里的脚本跑调。

    为什么要它：`tools/m0/run.sh` 的 JDK 默认值是 Windows 本机路径（/d/Program Files/...），
    Linux runner 上没有它 → run.sh 在校验阶段就先报「找不到 …/bin/java」，
    走不到我们想断言的「找不到 SDK/zipalign」那一步（上一版测试就在这里假设了 Windows 本机环境挂掉）。
    候选顺序：$JAVA_HOME（CI 里 actions/setup-java 会给）→ PATH 里的 javac 推出 JDK 根 → 本机常见安装位置；
    要求 <jdk>/bin/java(.exe) 真的存在。都没有就返回 None（调用方走兼容断言）。
    """
    cands = []
    jh = os.environ.get("JAVA_HOME")
    if jh:
        cands.append(jh)
    j = find_java() or ""
    if j:
        cands.append(os.path.dirname(os.path.dirname(j)))
    cands += [
        "/d/Program Files/Eclipse Adoptium/jdk-21.0.6.7-hotspot",
        "/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot",
    ]
    for cand in cands:
        if not cand:
            continue
        root = _norm_path(cand).replace("\\", "/").rstrip("/")
        for exe in ("java", "java.exe"):
            if os.path.isfile(root + "/bin/" + exe):
                return root
    return None


def pack(out_dir, *extra, env=None):
    return run([sys.executable, SCRIPT, "--out", out_dir] + list(extra), env=env)


def zip_path(out_dir, ver=None):
    return os.path.join(out_dir, "ce2apk-pc-v%s.zip" % (ver or current_version()))


def assert_zip(c, path, ver):
    """通用结构断言：返回条目名集合（相对根前缀）。"""
    c.ok(os.path.isfile(path), "应生成 %s" % os.path.basename(path))
    if not os.path.isfile(path):
        return set()
    with zipfile.ZipFile(path) as z:
        names = z.namelist()
        prefix = "ce2apk-pc-v%s/" % ver
        c.eq([n for n in names if not n.startswith(prefix)], [], "所有条目必须在 %s 下" % prefix)
        rel = {n[len(prefix):] for n in names if n.startswith(prefix)}
        for m in MUST_HAVE:
            c.ok(m in rel, "包里应有 %s" % m)
        c.ok(len(rel) >= len(MUST_HAVE), "条目数应 >= %d" % len(MUST_HAVE))
        for n in rel:
            for bad in MUST_NOT_HAVE_PARTS:
                c.ok(bad not in "/" + n, "包里不应有 %r（%s）" % (bad, n))
            c.ok(not n.endswith((".idsig", ".class", ".pyc")), "不应带编译/签名副产物：%s" % n)
        # .sh 必须有可执行位（解压后能直接 bash 跑）
        for sh in ("tools/m0/build.sh", "tools/m0/run.sh", "tools/m0/dynboot.sh", "tools/m0/verify.sh"):
            if sh in rel:
                mode = (z.getinfo(prefix + sh).external_attr >> 16) & 0o777
                c.eq(mode, 0o755, "%s 的可执行位" % sh)
        # 顶层 README 要说清依赖与用法
        readme = z.read(prefix + "PC-TOOL-README.txt").decode("utf-8")
        for needle, why in (
            ("JDK 11+", "依赖：JDK 版本"),
            ("Android SDK", "依赖：Android SDK"),
            ("python3", "依赖：python3"),
            ("build-tools 35.0.1", "依赖：build-tools 版本"),
            ("platforms/android-35", "依赖：android.jar 平台"),
            ("bash tools/m0/build.sh", "示例：先 build"),
            ("bash tools/m0/run.sh", "示例：再 run"),
            ("JDK=", "环境变量覆盖提示"),
            ("SDK=", "环境变量覆盖提示"),
            ("libscan-arm64-v8a.so", "说明包里带 4 个 ABI 的 so"),
        ):
            c.ok(needle in readme, "PC-TOOL-README.txt 应提到 %s（%s）" % (needle, why))
        c.ok(("v%s" % ver) in readme, "PC-TOOL-README.txt 应写明版本号 v%s" % ver)
        # 体积合理（带 4 个 so 约 320 KB；不该把 5MB 夹具/大文件塞进来）
        size = os.path.getsize(path)
        c.ok(size < 2 * 1024 * 1024, "zip 应 < 2 MB（实际 %d bytes）" % size)
        c.ok(size > 100 * 1024, "zip 应 > 100 KB（4 个 so 都在，实际 %d bytes）" % size)
    return rel


@case("pack_pc_tool.py：zip 结构 / 必需文件齐 / 无不洁条目 / .sh 755 / README 说明依赖与用法")
def _(c):
    ver = current_version()
    tmp = tempfile.mkdtemp(prefix="ce2apk-pack-")
    try:
        rc, out, err = pack(tmp)
        c.eq(rc, 0, "打包退出码（%s）" % (out + err).strip()[-300:])
        c.ok("OK" in out and "version=v%s" % ver in out, "应打印 OK 与版本号，实际：%r" % out.strip()[-160:])
        assert_zip(c, zip_path(tmp, ver), ver)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("pack_pc_tool.py 确定性：同样输入连跑两次字节一致（sha256 可复现）")
def _(c):
    tmp = tempfile.mkdtemp(prefix="ce2apk-pack2-")
    try:
        digests = []
        for _ in range(2):
            rc, out, err = pack(tmp)
            c.eq(rc, 0, "打包退出码（%s）" % (out + err).strip()[-200:])
            with open(zip_path(tmp), "rb") as f:
                digests.append(hashlib.sha256(f.read()).hexdigest())
        c.eq(digests[0], digests[1], "两次打包 sha256 应一致（固定时间戳/权限/顺序）")
        c.ok(digests[0] in out or digests[1] in out, "输出里应带 sha256")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("pack_pc_tool.py --version 覆盖生效、--list 只列不写")
def _(c):
    tmp = tempfile.mkdtemp(prefix="ce2apk-pack3-")
    try:
        rc, out, err = run([sys.executable, SCRIPT, "--list"])
        c.eq(rc, 0, "--list 退出码")
        c.ok("ce2apk-pc-v%s/tools/m0/run.sh" % current_version() in out, "--list 应列出条目")
        c.ok("PC-TOOL-README.txt" in out, "--list 应列出 README")

        rc, out, err = pack(tmp, "--version", "9.9.9")
        c.eq(rc, 0, "--version 9.9.9 退出码（%s）" % (out + err).strip()[-200:])
        c.ok(os.path.isfile(zip_path(tmp, "9.9.9")), "应生成 ce2apk-pc-v9.9.9.zip")
        with zipfile.ZipFile(zip_path(tmp, "9.9.9")) as z:
            c.ok(all(n.startswith("ce2apk-pc-v9.9.9/") for n in z.namelist()), "前缀跟着版本号走")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def make_mini_root(dest):
    """把「打包需要的那点东西」复制成一个临时仓库根（用于测失败路径）。"""
    os.makedirs(dest, exist_ok=True)
    for rel in ("CHANGELOG.json", "core/c/ce2apk_core.c", "core/c/ce2apk_core.h"):
        src = os.path.join(ROOT, rel)
        if os.path.isfile(src):
            os.makedirs(os.path.dirname(os.path.join(dest, rel)), exist_ok=True)
            shutil.copy2(src, os.path.join(dest, rel))
    for d in ("tools/m0/src", "tools/m0/fixtures", "payload/java/src",
              "payload/android/lib/src/main/java/com/ce2apk/ui", "payload/native/out"):
        shutil.copytree(os.path.join(ROOT, d), os.path.join(dest, d), dirs_exist_ok=True)
    for f in ("build.sh", "run.sh", "dynboot.sh", "verify.sh", "ce2apk.jks", "README.md"):
        shutil.copy2(os.path.join(ROOT, "tools", "m0", f), os.path.join(dest, "tools", "m0", f))


@case("pack_pc_tool.py 缺文件就失败：删掉 x86 so → exit 2 并列出缺谁")
def _(c):
    tmp = tempfile.mkdtemp(prefix="ce2apk-pack4-")
    try:
        root = os.path.join(tmp, "repo")
        make_mini_root(root)
        outdir = os.path.join(tmp, "out")
        rc, out, err = run([sys.executable, SCRIPT, "--root", root, "--out", outdir])
        c.eq(rc, 0, "完整的最小树应该能打包（%s）" % (out + err).strip()[-300:])
        os.remove(os.path.join(root, "payload", "native", "out", "libscan-x86.so"))
        rc, out, err = run([sys.executable, SCRIPT, "--root", root, "--out", outdir])
        c.eq(rc, 2, "缺 so 时应 exit 2（实际 %d）" % rc)
        c.ok("libscan-x86.so" in err, "错误信息应点名缺的文件，实际 stderr：%r" % err.strip()[-200:])
        c.ok("FAIL" in err, "应明确说打不了包")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


@case("解压后可用：脚本能自己找到 ROOT，缺 JDK/SDK 时给清晰提示（不靠仓库绝对路径）")
def _(c):
    tmp = tempfile.mkdtemp(prefix="ce2apk-pack5-")
    try:
        rc, out, err = pack(tmp)
        c.eq(rc, 0, "打包（%s）" % (out + err).strip()[-200:])
        with zipfile.ZipFile(zip_path(tmp)) as z:
            z.extractall(tmp)
        base = os.path.join(tmp, "ce2apk-pc-v%s" % current_version())
        c.ok(os.path.isdir(base), "解压出 ce2apk-pc-v<ver>/ 目录")
        # 用 harness 的 run（内部会解析成真正的 Git-Bash）
        rc, out, err = run(["bash", "tools/m0/build.sh"], cwd=base, env={"JDK": "/nonexistent-jdk"})
        c.eq(rc, 2, "缺 JDK 时 build.sh 应 exit 2（实际 %d）" % rc)
        c.ok("/nonexistent-jdk/bin/javac" in (out + err), "应报出找不到的 javac 路径：%r" % (out + err).strip()[-200:])
        c.ok("JDK=" in (out + err), "应提示用 JDK=... 覆盖")
        # run.sh：显式给一个真实可用的 JDK，这样才会走到「找不到 SDK/zipalign」那一步
        # （不给的话 Linux 上会先报缺 JDK —— 那是默认 JDK 是 Windows 路径的必然结果）
        jdk = usable_jdk()
        env2 = {"SDK": "/nonexistent-sdk"}
        if jdk:
            env2["JDK"] = jdk
        rc, out, err = run(["bash", "tools/m0/run.sh", "tools/m0/fixtures/game.apk", "out/x.apk"],
                           cwd=base, env=env2)
        msg = out + err
        c.ok(rc != 0, "缺 Android SDK 时 run.sh 应非 0（实际 %d）" % rc)
        if jdk:
            c.ok("zipalign" in msg and "SDK=" in msg and "/nonexistent-sdk" in msg,
                 "run.sh 应报出找不到的 zipalign 并提示 SDK=... 覆盖（jdk=%s）：%r" % (jdk, msg.strip()[-220:]))
        else:
            # 本机连一个可用 JDK 都没有（例如没装 JDK 的 Linux runner）→ 先报缺 JDK，同样要求给覆盖提示
            c.ok(("zipalign" in msg and "SDK=" in msg) or ("java" in msg and "JDK=" in msg),
                 "run.sh 缺依赖时应给出覆盖提示（SDK/zipalign 或 JDK）：%r" % msg.strip()[-220:])
        # 解压出来的树里不该已经带了 build/out 产物
        c.ok(not os.path.exists(os.path.join(base, "tools", "m0", "build")), "包里不应带 tools/m0/build/")
        c.ok(not os.path.exists(os.path.join(base, "out")), "包里不应带 out/")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
