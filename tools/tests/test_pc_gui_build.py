#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""tools/pc-gui/build.sh 的静态属性测试（Windows exe 打包链路）。

只做**静态**检查（不在 CI 的 Linux runner 上真的跑 jpackage）：断言构建脚本把该做的事情都写了，
而且写对了 —— 资源清单、jlink 模块、jar 主类、jpackage 参数、产物命名、自测步骤、env 可覆盖。
真跑一遍的验证在 Windows 本机（`bash tools/pc-gui/build.sh`，见 tools/pc-gui/README.md）。
"""
import json
import os
import re
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from harness import ROOT, case, run  # noqa: E402

BUILD = os.path.join(ROOT, "tools", "pc-gui", "build.sh")
README = os.path.join(ROOT, "tools", "pc-gui", "README.md")

# GUI 引擎在运行时按 /pcres/<name> 找的资源（见 tools/dispatch/pc-gui-codex.txt 的契约）
PCRES_MUST = [
    "payload.dex",
    "payload-src.zip",
    "libscan-arm64-v8a.so",
    "libscan-armeabi-v7a.so",
    "libscan-x86_64.so",
    "libscan-x86.so",
    "android.jar",
    "d8.jar",
    "apksigner.jar",
    "zipalign.exe",
    "ce2apk.jks",
    "version.txt",
]


def build_text():
    with open(BUILD, encoding="utf-8") as f:
        return f.read()


@case("pc-gui/build.sh：存在、bash -n 语法通过、版本号现读 CHANGELOG.json（不写死）")
def _(c):
    c.ok(os.path.isfile(BUILD), "tools/pc-gui/build.sh 应存在")
    rc, out, err = run(["bash", "-n", BUILD])
    c.eq(rc, 0, "build.sh 语法检查（%s）" % err.strip()[-200:])
    sh = build_text()
    c.ok('"$ROOT/CHANGELOG.json"' in sh and '"version"' in sh, "版本号必须从根 CHANGELOG.json 现读")
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        ver = str(json.load(f)["version"])
    c.ok(ver not in sh, "build.sh 里不得写死当前版本号（%s）" % ver)


@case("pc-gui/build.sh 资源清单：pcres 12 个文件齐（4 个 ABI so + SDK 四件套 + jks + payload 源/ dex + version）")
def _(c):
    sh = build_text()
    for name in PCRES_MUST:
        c.ok('"%s"' % name in sh, "build.sh 应准备 pcres/%s" % name)
    # payload-src.zip 必须保持 DynBootBuilder 要的两个路径前缀
    c.ok('"payload/java/src"' in sh.replace("\\", "/") or "payload/java/src" in sh, "payload-src.zip 要打 payload/java/src")
    c.ok("ui" in sh and "payload" in sh and "android" in sh, "payload-src.zip 要打 payload/android/.../ui")
    c.ok("payload.dex" in sh and "tools/m0/build.sh" in sh, "payload.dex 缺失时应先跑 tools/m0/build.sh")
    c.ok("ce2apk.jks" in sh, "keystore 用仓库内置 ce2apk.jks（与 Android 版/CI 同一张证书）")
    c.ok("if missing:" in sh and "pcres 缺文件" in sh, "pcres 缺文件时应直接失败并点名")


@case("pc-gui/build.sh 编译/打包：javac 编译 pc-gui + tools/m0/src；jar 主类 com.ce2apk.pc.Main 且含 /pcres")
def _(c):
    sh = build_text()
    c.ok("-encoding UTF-8" in sh, "javac/jar 要带 UTF-8（中文文案）")
    c.ok('find "$SRC" "$ROOT/tools/m0/src" -name' in sh, "要一起编译 tools/m0/src（PatchTool/Axml/DexInfo/DexDefinal）")
    c.ok('"$JAR" cfe "$BUILD/app/CE2APK-PC.jar" "$MAIN_CLASS"' in sh, "jar cfe 用 $MAIN_CLASS（com.ce2apk.pc.Main）")
    c.ok('MAIN_CLASS="com.ce2apk.pc.Main"' in sh, "主类必须是 com.ce2apk.pc.Main")
    c.ok('-C "$BUILD/classes" . -C "$BUILD/resources" .' in sh, "jar 里既要 classes 也要 resources（/pcres）")
    c.ok("grep -q '^pcres/payload.dex$'" in sh and "grep -q '^pcres/payload-src.zip$'" in sh,
         "打完 jar 要确认 pcres 资源真的进去了")
    c.ok("com/ce2apk/m0/PatchTool.class" in sh, "要确认 tools/m0 的补丁工具编进来了")


@case("pc-gui/build.sh jlink：模块含 java.se + jdk.compiler（javac）+ jdk.unsupported + jdk.crypto.ec + jdk.zipfs")
def _(c):
    sh = build_text()
    m = re.search(r'MODULES="\$\{PC_GUI_MODULES:-([^}]+)\}"', sh)
    c.ok(m is not None, "应有 MODULES 默认值（PC_GUI_MODULES 可覆盖）")
    mods = set((m.group(1) if m else "").split(","))
    for need, why in (
        ("java.se", "GUI(Swing) + 基础库"),
        ("jdk.compiler", "DynBootBuilder 用 ToolProvider javac"),
        ("jdk.unsupported", "sun.misc / Unsafe 依赖"),
        ("jdk.crypto.ec", "apksigner 的 EC 验签"),
        ("jdk.zipfs", "zip 文件系统"),
    ):
        c.ok(need in mods, "jlink 模块要含 %s（%s）" % (need, why))
    c.ok("--strip-debug" in sh and "--no-header-files" in sh and "--no-man-pages" in sh, "jlink 要裁掉调试信息/头文件/man")
    c.ok('--output "$BUILD/runtime"' in sh, "jlink 输出 build/runtime")
    c.ok("bin/java.exe" in sh, "要确认 runtime/bin/java.exe 产出了")


@case("pc-gui/build.sh jpackage：app-image + 正确参数 + 产物名 CE2APK-PC/CE2APK-PC.exe + win64 zip 带顶层目录")
def _(c):
    sh = build_text()
    for needle, why in (
        ("--type app-image", "app-image（Windows 上不需要 WiX）"),
        ('--name "$APP_NAME"', "应用名"),
        ("--input \"$BUILD/app\"", "只把 jar 放进去"),
        ("--main-jar CE2APK-PC.jar", "主 jar"),
        ('--main-class "$MAIN_CLASS"', "主类"),
        ('--runtime-image "$BUILD/runtime"', "用 jlink 出来的运行时"),
        ('--app-version "$VER"', "app 版本来自 CHANGELOG"),
        ('--dest "$OUT_DIR"', "输出目录"),
        ('-Dfile.encoding=UTF-8', "中文不乱码"),
    ):
        c.ok(needle in sh, "jpackage 参数缺 %s（%s）" % (needle, why))
    c.ok('APP_NAME="CE2APK-PC"' in sh, "应用名 CE2APK-PC")
    c.ok('EXE="$OUT_DIR/$APP_NAME/$APP_NAME.exe"' in sh, "产物应是 <out>/CE2APK-PC/CE2APK-PC.exe")
    c.ok('ZIP="$OUT_DIR/ce2apk-pc-gui-v${VER}-win64.zip"' in sh, "zip 名应是 ce2apk-pc-gui-v<ver>-win64.zip")
    c.ok('os.path.join(app, os.path.relpath(full, base))' in sh, "zip 要带顶层目录 CE2APK-PC/")


@case("pc-gui/build.sh payload.dex ：默认每次重跑 tools/m0/build.sh 刷新（不再「缺失才编」吃旧缓存），PC_GUI_SKIP_M0_BUILD=1 才跳过")
def _(c):
    sh = build_text()
    # 旧漏洞：`if [[ ! -f .../payload.dex ]]; then` —— 文件已存在就跳过构建，单独跑 pc-gui/build.sh 会吃到旧缓存
    c.ok('if [[ ! -f "$ROOT/tools/m0/build/payload.dex" ]]' not in sh,
         "不得再以「payload.dex 不存在」作为构建条件（否则已存在时复用旧缓存）")
    c.ok('if [[ ! -f "$ROOT/tools/m0/build/payload.dex" ]]; then' not in sh, "旧条件（缺失才编）必须删干净")
    c.ok('if [[ "${PC_GUI_SKIP_M0_BUILD:-0}" == "1" ]]; then' in sh,
         '应有显式跳过开关：if [[ "${PC_GUI_SKIP_M0_BUILD:-0}" == "1" ]]; then')
    m = re.search(r'if \[\[ "\$\{PC_GUI_SKIP_M0_BUILD:-0\}" == "1" \]\]; then(.*?)\nfi\n', sh, re.S)
    c.ok(m is not None, "PC_GUI_SKIP_M0_BUILD 的 if 块应能被解析（if/else/fi）")
    if m:
        block = m.group(1)
        c.ok("\nelse" in block, "块内必须有 else 分支（默认路径）")
        skip_part, _, default_part = block.partition("else")
        c.ok('bash "$ROOT/tools/m0/build.sh"' in default_part,
             "默认分支（else）必须调用 tools/m0/build.sh 刷新 payload.dex")
        c.ok('bash "$ROOT/tools/m0/build.sh"' not in skip_part, "跳过分支不得再调 tools/m0/build.sh")
    # 全脚本只调用一次（发版链路里 PC_GUI_SKIP_M0_BUILD=1 时才不会重复编译）
    c.eq(sh.count('bash "$ROOT/tools/m0/build.sh"'), 1, "tools/m0/build.sh 只应有一处调用")
    # 刷新点必须在 pcres 打包（put payload.dex）之前，且跳过后仍校验产物存在
    c.ok(sh.index('bash "$ROOT/tools/m0/build.sh"')
         < sh.index('put(os.path.join(root, "tools", "m0", "build", "payload.dex"), "payload.dex")'),
         "刷新 payload.dex 必须在 pcres 打包之前")
    c.ok('[[ -f "$ROOT/tools/m0/build/payload.dex" ]] || die "tools/m0/build.sh 没产出 payload.dex"' in sh,
         "无论构建还是跳过，之后都要校验 payload.dex 存在")
    head = "\n".join(ln for ln in sh.splitlines()[:40] if ln.startswith("#"))
    c.ok("PC_GUI_SKIP_M0_BUILD=1" in head, "头部注释要说明 PC_GUI_SKIP_M0_BUILD=1（默认强制刷新）")


@case("pc-gui/build.sh 自测：用打出来的 runtime 跑 EngineCli inspect+patch，查 4 个 so、apksigner verify、再启动 exe 看存活")
def _(c):
    sh = build_text()
    c.ok('RT_JAVA="$OUT_DIR/$APP_NAME/runtime/bin/java.exe"' in sh, "自测必须用 app-image 里的 runtime（证明自带运行时不缺模块）")
    c.ok('APP_JAR="$OUT_DIR/$APP_NAME/app/CE2APK-PC.jar"' in sh, "自测用 app-image 里的 jar")
    c.ok("com.ce2apk.pc.EngineCli inspect" in sh and "com.ce2apk.pc.EngineCli patch" in sh,
         "自测要跑 EngineCli 的 inspect 与 patch")
    c.ok("compat/apks/gba/lemuroid-v1.17.0.apk" in sh, "样例包用 lemuroid（final + 4 ABI + 动态 Boot）")
    c.ok("libutil.so" in sh and "SO_CNT" in sh and '"$SO_CNT" -eq 4' in sh, "要断言 4 个 lib/<abi>/libutil.so 都注入了")
    c.ok("apksigner.jar" in sh and "verify" in sh, "自测要跑 apksigner verify")
    c.ok("EngineCli" in sh and "com/ce2apk/pc/EngineCli" in sh, "EngineCli 是可选的：按 jar 里有没有这个类来决定跑不跑")
    c.ok("tasklist" in sh and "taskkill" in sh, "要启动 exe 看进程存活，再杀掉")
    c.ok("docs/screenshots/pc-gui-launch.png" in sh, "启动截图存 docs/screenshots/pc-gui-launch.png（stub 源码时写 out/，不污染文档）")
    c.ok("--no-selftest" in sh and "--no-zip" in sh, "要支持 --no-selftest / --no-zip")


@case("pc-gui/build.sh 健壮性：累死人的路径都能 env 覆盖、源码不齐时给出明确卡点")
def _(c):
    sh = build_text()
    for var, default_hint in (("JDK", "jdk-21"), ("SDK", "android_sdk"), ("BT", "build-tools"), ("AJ", "android.jar")):
        c.ok('%s="${%s:-' % (var, var) in sh, "%s 要能用环境变量覆盖" % var)
    for var in ("JDK", "SDK", "BT"):
        hard = [ln.strip() for ln in sh.splitlines() if re.match(r"^%s=" % var, ln) and "${" not in ln]
        c.eq(hard, [], "%s 不得写死赋值" % var)
    c.ok('die() { echo "FAIL: $*" >&2; exit 1; }' in sh, "统一 die 报错")
    c.ok("com/ce2apk/pc/Main.java" in sh and "com/ce2apk/pc/PatcherEngine.java" in sh,
         "源码不齐（缺 GUI / 缺引擎）要分别点名报错")
    c.ok("PC_GUI_SRC" in sh and "PC_GUI_OUT" in sh, "支持 PC_GUI_SRC / PC_GUI_OUT（占位/调试用）")
    c.ok("PY=" in sh and "python3" in sh, "python 可覆盖，且回退 python3")


@case("pc-gui README：说清怎么下载/双击用、依赖已内置、怎么开发构建")
def _(c):
    c.ok(os.path.isfile(README), "tools/pc-gui/README.md 应存在")
    with open(README, encoding="utf-8") as f:
        rd = f.read()
    for needle, why in (
        ("CE2APK-PC.exe", "入口 exe 的名字"),
        ("ce2apk-pc-gui-v<版本>-win64.zip", "Release 附件名"),
        ("双击", "怎么用（双击）"),
        ("选择 APK", "界面操作"),
        ("开始打包", "界面操作"),
        ("不需要用户装 JDK", "依赖已内置"),
        ("bash tools/pc-gui/build.sh", "开发构建命令"),
        ("jlink", "构建链路说明"),
        ("jpackage", "构建链路说明"),
        ("tools/pc-gui/build/", "构建产物不入库"),
    ):
        c.ok(needle in rd, "README 应提到 %s（%s）" % (needle, why))


@case("pc-gui 产物结构（若本机已构建）：exe + app jar 带 /pcres + runtime 里有 java.exe")
def _(c):
    dist = os.path.join(ROOT, "tools", "pc-gui", "dist", "CE2APK-PC")
    exe = os.path.join(dist, "CE2APK-PC.exe")
    jar = os.path.join(dist, "app", "CE2APK-PC.jar")
    rt = os.path.join(dist, "runtime", "bin", "java.exe")
    if not os.path.isfile(exe):
        c.ok(True, "本机还没构建过 app-image（tools/pc-gui/dist 为空），跳过产物结构检查")
        return
    import zipfile

    c.ok(os.path.isfile(jar), "app-image 里应有 app/CE2APK-PC.jar")
    c.ok(os.path.isfile(rt), "app-image 里应有 runtime/bin/java.exe")
    with zipfile.ZipFile(jar) as z:
        names = set(z.namelist())
    for need in ("pcres/payload.dex", "pcres/payload-src.zip", "pcres/android.jar", "pcres/d8.jar",
                 "pcres/apksigner.jar", "pcres/zipalign.exe", "pcres/ce2apk.jks", "pcres/version.txt",
                 "com/ce2apk/pc/Main.class", "com/ce2apk/pc/PatcherEngine.class",
                 "com/ce2apk/m0/PatchTool.class", "com/ce2apk/m0/DexDefinal.class"):
        c.ok(need in names, "app jar 里应有 %s" % need)
    for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
        c.ok("pcres/libscan-%s.so" % abi in names, "app jar 里应有 pcres/libscan-%s.so" % abi)
    with open(os.path.join(ROOT, "CHANGELOG.json"), encoding="utf-8") as f:
        ver = str(json.load(f)["version"])
    if "pcres/version.txt" in names:
        with zipfile.ZipFile(jar) as z:
            vtxt = z.read("pcres/version.txt").decode("utf-8").strip()
        c.eq(vtxt, ver, "jar 里的 pcres/version.txt 应等于 CHANGELOG.json 的 version")
    # 同目录的 win64 zip 名带当前版本
    zpath = os.path.join(ROOT, "tools", "pc-gui", "dist", "ce2apk-pc-gui-v%s-win64.zip" % ver)
    if os.path.isfile(zpath):
        with zipfile.ZipFile(zpath) as z:
            tops = {n.split("/")[0] for n in z.namelist()}
        c.eq(tops, {"CE2APK-PC"}, "win64 zip 顶层应只有 CE2APK-PC/ 一个目录")


# --------------------------------------------------------------------------- #
# 动态属性（假仓库真跑 build.sh 的前半段）：payload.dex 刷新不看缓存
# --------------------------------------------------------------------------- #
def _w(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


STUB_M0_BUILD = """#!/usr/bin/env bash
set -euo pipefail
echo called >> "$(dirname "$0")/m0_called.marker"
mkdir -p "$(dirname "$0")/build"
printf 'FAKEDEX' > "$(dirname "$0")/build/payload.dex"
"""


def _fake_pc_gui_repo():
    """假仓库：真的 tools/pc-gui/build.sh + 假 tools/m0/build.sh + 假 JDK/SDK/源码。

    build.sh 用自身位置推 ROOT，所以把脚本原样拷进临时目录就能真跑它（不用改脚本）。
    """
    import shutil
    import tempfile

    tmp = tempfile.mkdtemp(prefix="ce2apk-pcgui-")
    _w(os.path.join(tmp, "tools", "pc-gui", "build.sh"), build_text())
    shutil.copy2(os.path.join(ROOT, "CHANGELOG.json"), os.path.join(tmp, "CHANGELOG.json"))
    _w(os.path.join(tmp, "tools", "m0", "build.sh"), STUB_M0_BUILD)
    _w(os.path.join(tmp, "tools", "m0", "src", "Dummy.java"), "class Dummy {}\n")
    jdk = os.path.join(tmp, "fakejdk")
    _w(os.path.join(jdk, "bin", "java"), "#!/usr/bin/env bash\necho 'openjdk version \"21.0.6\" 2025-01-21 LTS'\n")
    os.chmod(os.path.join(jdk, "bin", "java"), 0o755)
    for name in ("javac", "jar", "jlink", "jpackage"):
        _w(os.path.join(jdk, "bin", name), "#!/usr/bin/env bash\nexit 0\n")
    sdk = os.path.join(tmp, "fakesdk")
    _w(os.path.join(sdk, "platforms", "android-35", "android.jar"), "AJAR")
    for rel in ("build-tools/35.0.1/lib/d8.jar", "build-tools/35.0.1/lib/apksigner.jar",
                "build-tools/35.0.1/zipalign.exe"):
        _w(os.path.join(sdk, rel), "X")
    src = os.path.join(tmp, "fakesrc")
    _w(os.path.join(src, "com", "ce2apk", "pc", "Main.java"), "class Main {}\n")
    _w(os.path.join(src, "com", "ce2apk", "pc", "PatcherEngine.java"), "class PatcherEngine {}\n")
    env = {
        "JDK": jdk,
        "SDK": sdk,
        "PC_GUI_SRC": src,
        "PC_GUI_OUT": os.path.join(tmp, "pcgui-out"),
        "PY": sys.executable,
    }
    return tmp, env


@case("pc-gui/build.sh 动态：payload.dex 已存在时仍重跑 tools/m0/build.sh（不吃旧缓存）；PC_GUI_SKIP_M0_BUILD=1 才跳过")
def _(c):
    import shutil

    tmp, env = _fake_pc_gui_repo()
    try:
        marker = os.path.join(tmp, "tools", "m0", "m0_called.marker")
        dex = os.path.join(tmp, "tools", "m0", "build", "payload.dex")

        # 1) 已存在旧 payload.dex → 旧实现会跳过构建；新实现必须照编
        _w(dex, "STALEDEX")
        rc, out, err = run(["bash", "tools/pc-gui/build.sh"], cwd=tmp, env=env, timeout=180)
        c.ok(os.path.isfile(marker),
             "payload.dex 已存在时也必须跑 tools/m0/build.sh（旧缓存漏洞）。rc=%s out=%r err=%r"
             % (rc, out[-300:], err[-300:]))
        with open(dex, encoding="utf-8") as f:
            c.eq(f.read(), "FAKEDEX", "payload.dex 应被本次构建刷新（不是旧的 STALEDEX）")

        # 2) 显式跳过开关：不调 tools/m0/build.sh、沿用现有 payload.dex
        os.remove(marker)
        _w(dex, "STALEDEX")
        rc2, out2, err2 = run(
            ["bash", "tools/pc-gui/build.sh"], cwd=tmp,
            env=dict(env, PC_GUI_SKIP_M0_BUILD="1"), timeout=180,
        )
        c.ok(not os.path.isfile(marker),
             "PC_GUI_SKIP_M0_BUILD=1 时不应调 tools/m0/build.sh（out=%r）" % out2[-300:])
        c.ok("PC_GUI_SKIP_M0_BUILD" in out2, "跳过时应有明确提示（out=%r）" % out2[-300:])
        with open(dex, encoding="utf-8") as f:
            c.eq(f.read(), "STALEDEX", "跳过时应复用现有 payload.dex（未被覆盖）")
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
