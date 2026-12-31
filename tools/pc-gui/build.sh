#!/usr/bin/env bash
# CE2APK PC 桌面打包器（Windows exe）构建脚本
#
#   bash tools/pc-gui/build.sh                 # 全流程：资源 → 编译 → jar → jlink → jpackage → zip → 自测
#   bash tools/pc-gui/build.sh --no-selftest   # 只出包，不跑自测
#   bash tools/pc-gui/build.sh --no-zip        # 不打 win64 zip
#
# 产物：
#   tools/pc-gui/dist/CE2APK-PC/CE2APK-PC.exe          ← 双击运行（自带 runtime + app jar，不依赖本机 JDK/SDK）
#   tools/pc-gui/dist/ce2apk-pc-gui-v<ver>-win64.zip   ← 整个 CE2APK-PC/ 目录（带顶层目录，发给别人解压即用）
#
# 环境变量覆盖（都有 Windows 本机默认值；CI / 别的机器上按需给）：
#   JDK=...        JDK 21 根目录（默认 /d/Program Files/Eclipse Adoptium/jdk-21.0.6.7-hotspot）
#   SDK=...        Android SDK 根（默认 /d/android_sdk）
#   BT=...         build-tools 目录（默认 $SDK/build-tools/35.0.1）
#   AJ=...         android.jar（默认 $SDK/platforms/android-35/android.jar）
#   PY=...         python（默认 python/python3；打包 payload-src.zip 与 win64 zip 用）
#   PC_GUI_SRC=... 源码目录（默认 tools/pc-gui/src；调试/占位时可指向 out/ 下的 stub）
#   PC_GUI_OUT=... app-image 输出目录（默认 tools/pc-gui/dist）
#   PC_GUI_MODULES=... jlink 模块（默认 java.se,jdk.compiler,jdk.unsupported,jdk.crypto.ec,jdk.zipfs）
#   PC_GUI_NO_ICON=1  不生成/不使用 exe 图标
#   PC_GUI_SKIP_M0_BUILD=1  跳过 tools/m0/build.sh，直接复用现有 tools/m0/build/payload.dex
#                           （默认每次都重跑 tools/m0/build.sh 刷新 payload.dex，不吃旧缓存；
#                           发版脚本 release.sh 已在 [3/5] 编过 payload.dex，会用这个开关避免重编）
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../.." && pwd)"
cd "$ROOT"

JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-21.0.6.7-hotspot}"
SDK="${SDK:-/d/android_sdk}"
BT="${BT:-$SDK/build-tools/35.0.1}"
AJ="${AJ:-$SDK/platforms/android-35/android.jar}"
JAVA="$JDK/bin/java"
JAVAC="$JDK/bin/javac"
JAR="$JDK/bin/jar"
JLINK="$JDK/bin/jlink"
JPACKAGE="$JDK/bin/jpackage"
SRC="${PC_GUI_SRC:-$HERE/src}"
OUT_DIR="${PC_GUI_OUT:-$HERE/dist}"
MODULES="${PC_GUI_MODULES:-java.se,jdk.compiler,jdk.unsupported,jdk.crypto.ec,jdk.zipfs}"
APP_NAME="CE2APK-PC"
MAIN_CLASS="com.ce2apk.pc.Main"
BUILD="$HERE/build"

NO_SELFTEST=0
NO_ZIP=0
while [[ $# -gt 0 ]]; do
    case "$1" in
        --no-selftest) NO_SELFTEST=1; shift ;;
        --no-zip) NO_ZIP=1; shift ;;
        -h|--help) sed -n '2,26p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
        *) echo "未知参数：$1（用 --help 看用法）" >&2; exit 2 ;;
    esac
done

die() { echo "FAIL: $*" >&2; exit 1; }
step() { echo; echo "== $*"; }

# ---------------------------------------------------------------- [1/7] 工具链与源码
step "[1/7] 检查工具链与源码"
for f in "$JAVA" "$JAVAC" "$JAR" "$JLINK" "$JPACKAGE"; do
    [[ -f "$f" ]] || die "找不到 $f —— JDK 21 才能用 jlink/jpackage，用 JDK=... 指定"
done
for f in "$AJ" "$BT/lib/d8.jar" "$BT/lib/apksigner.jar" "$BT/zipalign.exe"; do
    [[ -f "$f" ]] || die "找不到 $f —— 用 SDK=... / BT=... / AJ=... 指定（需要 build-tools 35.0.1 + platform android-35）"
done
[[ -d "$SRC" ]] || die "源码目录不存在：$SRC（用 PC_GUI_SRC=... 指定；正常是 tools/pc-gui/src）"
SRC_JAVA=$(find "$SRC" tools/m0/src -name '*.java' 2>/dev/null | wc -l | tr -d ' ')
[[ "$SRC_JAVA" -gt 0 ]] || die "源码目录里没有 .java：$SRC"
[[ -f "$SRC/com/ce2apk/pc/Main.java" ]] || die "缺少 GUI 入口源码：$SRC/com/ce2apk/pc/Main.java（antigravity 线的文件）"
[[ -f "$SRC/com/ce2apk/pc/PatcherEngine.java" ]] || die "缺少引擎源码：$SRC/com/ce2apk/pc/PatcherEngine.java（codex 线的文件）"

PY="${PY:-}"
if [[ -z "$PY" ]]; then
    for cand in python python3; do
        if command -v "$cand" >/dev/null 2>&1; then PY="$cand"; break; fi
    done
fi
[[ -n "$PY" ]] || die "找不到 python（打包 payload-src.zip / zip 用；用 PY=... 指定）"

VER="$(PYTHONIOENCODING=utf-8 "$PY" -c 'import json,sys;print(json.load(open(sys.argv[1],encoding="utf-8"))["version"])' "$ROOT/CHANGELOG.json")"
[[ -n "$VER" ]] || die "读不到 CHANGELOG.json 的 version"
echo "   ROOT=$ROOT"
echo "   JDK=$JDK"
echo "   SDK=$SDK  BT=$BT"
echo "   SRC=$SRC（$SRC_JAVA 个 .java）"
echo "   version=v$VER   out=$OUT_DIR"
echo "   jlink modules=$MODULES"

"$JAVA" -version 2>&1 | head -1 | sed 's/^/   /'

# ---------------------------------------------------------------- [2/7] pcres 资源
step "[2/7] 准备 pcres 资源（打进 jar，运行时按 /pcres/<name> 读）"
PCRES="$BUILD/resources/pcres"
mkdir -p "$PCRES"

# payload.dex：默认每次都重跑 tools/m0/build.sh 刷新（否则已存在时会被当成缓存跳过，
# 单独跑 pc-gui/build.sh 时就吃到旧 payload.dex）。只有显式 PC_GUI_SKIP_M0_BUILD=1 才跳过。
if [[ "${PC_GUI_SKIP_M0_BUILD:-0}" == "1" ]]; then
    echo "   PC_GUI_SKIP_M0_BUILD=1 → 跳过 tools/m0/build.sh（复用现有 payload.dex）"
else
    echo "   → 跑 tools/m0/build.sh 刷新 tools/m0/build/payload.dex"
    SDK="$SDK" BT="$BT" AJ="$AJ" JDK="$JDK" bash "$ROOT/tools/m0/build.sh" | tail -2
fi
[[ -f "$ROOT/tools/m0/build/payload.dex" ]] || die "tools/m0/build.sh 没产出 payload.dex"

PYTHONIOENCODING=utf-8 "$PY" - "$ROOT" "$PCRES" "$BT" "$AJ" "$VER" <<'PY'
import json, os, shutil, sys, zipfile

root, pcres, bt, aj, ver = sys.argv[1:6]


def need(p):
    if not os.path.isfile(p):
        sys.exit("FAIL: 缺资源 " + p)
    return p


def put(src, name):
    dst = os.path.join(pcres, name)
    shutil.copy2(need(src), dst)
    print("   %-28s %9d B  ← %s" % (name, os.path.getsize(dst), os.path.relpath(src, root)))


# 1) payload.dex（静态 payload：Boot + core + ui 面板）
put(os.path.join(root, "tools", "m0", "build", "payload.dex"), "payload.dex")

# 2) 4 个 ABI 的载荷 so
for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
    put(os.path.join(root, "payload", "native", "out", "libscan-%s.so" % abi), "libscan-%s.so" % abi)

# 3) SDK / build-tools 里引擎要的工具（做成资源后用户机器不用装 SDK）
put(aj, "android.jar")
put(os.path.join(bt, "lib", "d8.jar"), "d8.jar")
put(os.path.join(bt, "lib", "apksigner.jar"), "apksigner.jar")
put(os.path.join(bt, "zipalign.exe"), "zipalign.exe")

# 4) 统一签名 keystore（跟 Android 版、CI 同一个，产物能互相覆盖安装）
put(os.path.join(root, "tools", "m0", "ce2apk.jks"), "ce2apk.jks")

# 5) payload-src.zip：DynBootBuilder 编译「全量动态 Boot dex」要用（zip 内保持仓库路径前缀）
px = os.path.join(pcres, "payload-src.zip")
prefixes = (
    ("payload/java/src", None),
    (os.path.join("payload", "android", "lib", "src", "main", "java", "com", "ce2apk", "ui"), None),
)
n = 0
with zipfile.ZipFile(px, "w", zipfile.ZIP_DEFLATED) as z:
    for rel, _ in prefixes:
        base = os.path.join(root, rel)
        if not os.path.isdir(base):
            sys.exit("FAIL: 缺目录 " + base)
        for dirpath, _dirs, files in os.walk(base):
            for fn in sorted(files):
                if not fn.endswith(".java"):
                    continue
                full = os.path.join(dirpath, fn)
                arc = os.path.relpath(full, root).replace(os.sep, "/")
                z.write(full, arc)
                n += 1
print("   %-28s %9d B  (%d 个 .java)  ← payload/java/src + payload/android/.../ui" % ("payload-src.zip", os.path.getsize(px), n))

# 6) version.txt：GUI 标题栏与 jar 内的版本来源
vt = os.path.join(pcres, "version.txt")
with open(vt, "w", encoding="utf-8", newline="\n") as f:
    f.write(ver + "\n")
print("   %-28s %9d B  → %s" % ("version.txt", os.path.getsize(vt), ver))

missing = [x for x in ("payload.dex", "payload-src.zip", "libscan-arm64-v8a.so", "libscan-armeabi-v7a.so",
                       "libscan-x86_64.so", "libscan-x86.so", "android.jar", "d8.jar", "apksigner.jar",
                       "zipalign.exe", "ce2apk.jks", "version.txt")
           if not os.path.isfile(os.path.join(pcres, x))]
if missing:
    sys.exit("FAIL: pcres 缺文件: " + ", ".join(missing))
total = sum(os.path.getsize(os.path.join(pcres, x)) for x in os.listdir(pcres))
print("   pcres 共 %d 个文件，%.1f MB" % (len(os.listdir(pcres)), total / 1048576.0))
PY

# ---------------------------------------------------------------- [3/7] 编译
step "[3/7] javac 编译 tools/m0/src + $SRC → build/classes"
rm -rf "$BUILD/classes" "$BUILD/app" "$BUILD/runtime"
mkdir -p "$BUILD/classes" "$BUILD/app"
# 源码是 UTF-8（中文文案）；目标 JDK 21（编译进来一起打进 jar，运行用 jlink 出来的 21 runtime）
# shellcheck disable=SC2046
"$JAVAC" -encoding UTF-8 -Xlint:-deprecation -Xlint:-unchecked -d "$BUILD/classes" \
    $(find "$SRC" "$ROOT/tools/m0/src" -name '*.java')
[[ -f "$BUILD/classes/com/ce2apk/pc/Main.class" ]] || die "编译完了但没有 com/ce2apk/pc/Main.class"
[[ -f "$BUILD/classes/com/ce2apk/m0/PatchTool.class" ]] || die "编译完了但没有 com/ce2apk/m0/PatchTool.class"
echo "   $(find "$BUILD/classes" -name '*.class' | wc -l | tr -d ' ') 个 .class"

# ---------------------------------------------------------------- [4/7] jar
step "[4/7] 打包 $APP_NAME.jar（含 /pcres 资源）"
"$JAR" cfe "$BUILD/app/CE2APK-PC.jar" "$MAIN_CLASS" -C "$BUILD/classes" . -C "$BUILD/resources" .
ls -l "$BUILD/app/CE2APK-PC.jar" | awk '{printf "   %s  %d B\n", $NF, $5}'
"$JAR" tf "$BUILD/app/CE2APK-PC.jar" | grep -q '^pcres/payload.dex$' || die "jar 里没有 pcres/payload.dex"
"$JAR" tf "$BUILD/app/CE2APK-PC.jar" | grep -q '^pcres/payload-src.zip$' || die "jar 里没有 pcres/payload-src.zip"
echo "   jar 内 pcres 条目：$("$JAR" tf "$BUILD/app/CE2APK-PC.jar" | grep -c '^pcres/')"

# ---------------------------------------------------------------- [5/7] jlink 运行时
step "[5/7] jlink 裁出运行时（GUI + 子进程 java 共用；含 jdk.compiler 供 DynBootBuilder 用 javac）"
# JDK 21 的 --compress 语法是 zip-<0..9>（老的 --compress=2 还能用但会告警）；老 JDK 又不认 zip-6 → 探一下
JLINK_ZIP="--compress=zip-6"
if ! "$JLINK" --help 2>&1 | grep -q 'zip-\[0-9\]'; then JLINK_ZIP="--compress=2"; fi
"$JLINK" --add-modules "$MODULES" --strip-debug --no-header-files --no-man-pages \
    "$JLINK_ZIP" --output "$BUILD/runtime"
[[ -f "$BUILD/runtime/bin/java.exe" ]] || die "jlink 没产出 runtime/bin/java.exe"
"$BUILD/runtime/bin/java.exe" -version 2>&1 | head -1 | sed 's/^/   runtime: /'
echo "   runtime 体积：$(du -sm "$BUILD/runtime" | cut -f1) MB"

# ---------------------------------------------------------------- [6/7] jpackage + zip
step "[6/7] jpackage app-image + win64 zip"
mkdir -p "$OUT_DIR"
rm -rf "$OUT_DIR/$APP_NAME"

# 图标：有 PIL 就从 docs/icon 的 1024 PNG 生成 .ico（可关：PC_GUI_NO_ICON=1）
ICON_ARG=()
if [[ "${PC_GUI_NO_ICON:-0}" != "1" ]] && [[ -f "$ROOT/docs/icon/ce2apk-icon-1024.png" ]]; then
    if PYTHONIOENCODING=utf-8 "$PY" - "$ROOT/docs/icon/ce2apk-icon-1024.png" "$BUILD/CE2APK-PC.ico" <<'PY'
import sys
try:
    from PIL import Image
except Exception as e:  # 没装 PIL 就跳过图标，不影响构建
    sys.exit(3)
im = Image.open(sys.argv[1]).convert("RGBA")
im.save(sys.argv[2], format="ICO", sizes=[(256, 256), (128, 128), (64, 64), (48, 48), (32, 32), (16, 16)])
PY
    then
        ICON_ARG=(--icon "$BUILD/CE2APK-PC.ico")
        echo "   已生成 exe 图标：build/CE2APK-PC.ico"
    else
        echo "   （没装 PIL，跳过 exe 图标）"
    fi
fi

"$JPACKAGE" --type app-image --name "$APP_NAME" \
    --input "$BUILD/app" --main-jar CE2APK-PC.jar --main-class "$MAIN_CLASS" \
    --runtime-image "$BUILD/runtime" \
    --app-version "$VER" --dest "$OUT_DIR" \
    --java-options "-Dfile.encoding=UTF-8" \
    --java-options "-Dce2apk.version=$VER" \
    ${ICON_ARG[@]+"${ICON_ARG[@]}"} 2>&1 | sed 's/^/   jpackage: /' || die "jpackage 失败"

EXE="$OUT_DIR/$APP_NAME/$APP_NAME.exe"
[[ -f "$EXE" ]] || die "jpackage 没产出 $EXE"
echo "   exe: $EXE（$(stat -c%s "$EXE" 2>/dev/null || wc -c < "$EXE") B）"
echo "   app-image 总大小：$(du -sm "$OUT_DIR/$APP_NAME" | cut -f1) MB"

if [[ "$NO_ZIP" != "1" ]]; then
    ZIP="$OUT_DIR/ce2apk-pc-gui-v${VER}-win64.zip"
    rm -f "$ZIP"
    PYTHONIOENCODING=utf-8 "$PY" - "$OUT_DIR" "$APP_NAME" "$ZIP" <<'PY'
import os, sys, zipfile

out_dir, app, zip_path = sys.argv[1:4]
base = os.path.join(out_dir, app)
n = 0
with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for dirpath, dirs, files in os.walk(base):
        dirs.sort()
        for fn in sorted(files):
            full = os.path.join(dirpath, fn)
            arc = os.path.join(app, os.path.relpath(full, base)).replace(os.sep, "/")
            z.write(full, arc)
            n += 1
print("   zip：%s（%d 个条目，%.1f MB）" % (zip_path, n, os.path.getsize(zip_path) / 1048576.0))
PY
fi

# ---------------------------------------------------------------- [7/7] 自测
if [[ "$NO_SELFTEST" == "1" ]]; then
    echo
    echo "== [7/7] 跳过自测（--no-selftest）"
    echo
    echo "OK  $EXE"
    exit 0
fi

step "[7/7] 自测：用打出来的 runtime 跑 EngineCli，再启动 exe"
RT_JAVA="$OUT_DIR/$APP_NAME/runtime/bin/java.exe"
APP_JAR="$OUT_DIR/$APP_NAME/app/CE2APK-PC.jar"
[[ -f "$RT_JAVA" ]] || die "app-image 里没有 runtime java：$RT_JAVA"
[[ -f "$APP_JAR" ]] || die "app-image 里没有 app jar：$APP_JAR"
"$RT_JAVA" -version 2>&1 | head -1 | sed 's/^/   /'

# EngineCli 是 codex 的可选自测入口：看 jar 里有没有这个类（别用退出码探——它无参数时会打 usage 并 exit 1）
HAS_CLI=0
if "$JAR" tf "$APP_JAR" | grep -q '^com/ce2apk/pc/EngineCli\.class$'; then HAS_CLI=1; fi
if [[ "$HAS_CLI" != "1" ]]; then
    echo "   （jar 里没有 com.ce2apk.pc.EngineCli：跳过 CLI 打补丁自测；GUI 仍可启动验证）"
else
    SAMPLE="$ROOT/compat/apks/gba/lemuroid-v1.17.0.apk"
    if [[ -f "$SAMPLE" ]]; then
        mkdir -p "$ROOT/out"
        echo "   --- EngineCli inspect $(basename "$SAMPLE")"
        "$RT_JAVA" -cp "$APP_JAR" com.ce2apk.pc.EngineCli inspect "$SAMPLE" 2>&1 | tail -12 | sed 's/^/   /'
        OUT_APK="$ROOT/out/pc-gui-lemuroid.apk"
        rm -f "$OUT_APK"
        echo "   --- EngineCli patch → out/pc-gui-lemuroid.apk"
        "$RT_JAVA" -cp "$APP_JAR" com.ce2apk.pc.EngineCli patch "$SAMPLE" "$OUT_APK" 2>&1 | tail -12 | sed 's/^/   /'
        [[ -f "$OUT_APK" ]] || die "EngineCli patch 没产出 $OUT_APK"
        echo "   产物 $(basename "$OUT_APK")：$(stat -c%s "$OUT_APK") B"
        UNZIP_BIN="$(command -v unzip || true)"
        if [[ -n "$UNZIP_BIN" ]]; then
            SO_CNT=$("$UNZIP_BIN" -l "$OUT_APK" | grep -c 'libutil.so' || true)
            echo "   lib/*/libutil.so 条目数：$SO_CNT（lemuroid 应为 4）"
            [[ "$SO_CNT" -eq 4 ]] || die "so 注入数量不对（期望 4，实际 $SO_CNT）"
        fi
        echo "   --- apksigner verify（同一 runtime）"
        "$RT_JAVA" -jar "$PCRES/apksigner.jar" verify --verbose --print-certs "$OUT_APK" 2>&1 \
            | grep -E "Verifies|Verified using v(1|2|3) scheme|certificate SHA-256 digest" | head -4 | sed 's/^/   /'
    else
        echo "   （没找到样例包 $SAMPLE，跳过 CLI 打补丁自测）"
    fi
fi

# 启动 GUI 看能不能活下来（不阻塞：后台起，等 4 秒，看进程还在不在，然后杀掉）
echo "   --- 启动 $APP_NAME.exe（等 4 秒看进程是否存活）"
"$EXE" &
EXE_PID=$!
sleep 4
ALIVE="$(tasklist 2>/dev/null | grep -c "$APP_NAME.exe" || true)"
if [[ "$ALIVE" -gt 0 ]]; then
    echo "   进程存活：tasklist 里 $APP_NAME.exe × $ALIVE"
    # 截图（整屏，证明 exe 真的起来了）：真源码 → docs/screenshots/pc-gui-launch.png；占位/调试源码 → out/ 下，别污染文档
    if [[ "$SRC" == "$HERE/src" ]]; then SHOT="$ROOT/docs/screenshots/pc-gui-launch.png"; else SHOT="$ROOT/out/pc-gui-stub.png"; fi
    if PYTHONIOENCODING=utf-8 "$PY" - "$SHOT" <<'PY'
import sys
try:
    from PIL import ImageGrab
except Exception:
    sys.exit(3)
ImageGrab.grab().save(sys.argv[1])
print("   截图：" + sys.argv[1])
PY
    then :; else echo "   （截图跳过：PIL 或桌面会话不可用）"; fi
    taskkill //IM "$APP_NAME.exe" //F >/dev/null 2>&1 || true
    kill "$EXE_PID" 2>/dev/null || true
else
    kill "$EXE_PID" 2>/dev/null || true
    die "$APP_NAME.exe 起来 4 秒就退了（看上面的 stderr；GUI 代码或运行时模块可能有问题）"
fi

echo
echo "OK  $EXE"
[[ "$NO_ZIP" == "1" ]] || echo "OK  $OUT_DIR/ce2apk-pc-gui-v${VER}-win64.zip"
