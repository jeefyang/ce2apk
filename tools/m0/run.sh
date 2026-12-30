#!/usr/bin/env bash
# M0：给一个 APK 打补丁、签名、验收（Windows Git Bash 与 Linux/CI runner 通用）
#   用法：run.sh <in.apk> <out.apk> [soPath]
#
#   不传 soPath（推荐，PC 全量打包器路径）：
#     · 从原包 lib/<abi>/ 列出所有 ABI，逐个映射到 payload/native/out/libscan-<abi>.so，
#       全部用 `--so` 交给 PatchTool（原包某个 ABI 没有对应载荷 so → 明确报错退出）
#     · 自定义 Application 且 final=true → 先跑 DexDefinal 去掉 ACC_FINAL，
#       再让 dynboot.sh 生成「全量动态 Boot dex」（payload 全部类 + Boot extends 目标 Application）
#   传了 soPath：保持旧的「单 so」行为（同样按 final 自动去 final + 动态 Boot）
#
#   调试：CE2_LIST_SOS=1 → 只打印识别到的 ABI / so 列表并退出（不打补丁）
#
# 可用环境变量覆盖（CI 里由 workflow 传入）：
#   JDK=...  SDK=...  BT=...  KS=<keystore 路径>  PY=<python>  ZIPALIGN=...  APKSIGNER_JAR=...  SOS_DIR=<载荷 so 目录>
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SDK="${SDK:-/d/android_sdk}"
BT="${BT:-$SDK/build-tools/35.0.1}"
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVA="$JDK/bin/java"
KEYTOOL="${KEYTOOL:-$JDK/bin/keytool}"

M0="$ROOT/tools/m0"
BUILD="$M0/build"
KS="${KS:-$M0/ce2apk.jks}"
SOS_DIR="${SOS_DIR:-$ROOT/payload/native/out}"
IN="${1:?usage: run.sh <in.apk> <out.apk> [soPath]}"
OUT="${2:?usage: run.sh <in.apk> <out.apk> [soPath]}"
IN="$(cd "$(dirname "$IN")" && pwd)/$(basename "$IN")"
RAW_APK="$BUILD/unaligned.apk"
ALIGNED="$BUILD/patched-aligned.apk"
DEFINAL_APK="$BUILD/definal.apk"
DYN_DEX="$BUILD/payload-dyn.dex"

# Windows（Git Bash / Cygwin）下的 build-tools 二进制带 .exe，Linux 没有
case "${OSTYPE:-}" in
  msys*|cygwin*) EXE=".exe" ;;
  *) EXE="" ;;
esac
ZIPALIGN="${ZIPALIGN:-$BT/zipalign$EXE}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$BT/lib/apksigner.jar}"
# 子脚本（dynboot.sh 等）需要同一套路径 → 统一导出
export JDK SDK BT
AJ="${AJ:-$SDK/platforms/android-35/android.jar}"
export AJ

# 可用的 python（Windows 上默认叫 python，Linux 上通常是 python3）
PY="${PY:-}"
if [ -z "$PY" ]; then
  if [ -n "$EXE" ]; then CANDS="python python3"; else CANDS="python3 python"; fi
  for cand in $CANDS; do
    if command -v "$cand" >/dev/null 2>&1; then PY="$cand"; break; fi
  done
fi

for need in "$JAVA" "$ZIPALIGN" "$APKSIGNER_JAR"; do
  if [ ! -f "$need" ]; then
    echo "找不到 $need —— 可用 JDK=... / SDK=... / BT=... / ZIPALIGN=... / APKSIGNER_JAR=... 覆盖" >&2
    exit 2
  fi
done
if [ -z "$PY" ]; then echo "找不到 python（可用 PY=... 指定）" >&2; exit 2; fi

[ -f "$BUILD/payload.dex" ] || { echo "先跑 build.sh"; exit 1; }
mkdir -p "$BUILD" "$(dirname "$OUT")"

# ---- 小工具：用 $PY 读 zip（不依赖 unzip，Windows / Linux 都有）-------------------
apk_abis() {
  "$PY" - "$1" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as z:
    abis = sorted({n.split('/')[1] for n in z.namelist()
                   if n.startswith('lib/') and n.count('/') >= 2})
print(' '.join(abis))
PY
}

apk_extract_dex() {
  "$PY" - "$1" "$2" <<'PY'
import sys, zipfile, os
os.makedirs(sys.argv[2], exist_ok=True)
with zipfile.ZipFile(sys.argv[1]) as z:
    for n in z.namelist():
        if n.startswith('classes') and n.endswith('.dex') and '/' not in n:
            with open(os.path.join(sys.argv[2], n), 'wb') as f:
                f.write(z.read(n))
PY
}

# ---- [1/6] 载荷 so 列表 -----------------------------------------------------------
# 传了第三个参数 → 旧的单 so 行为；否则按原包的 ABI 目录自动配齐
SOS=()
if [ -n "${3:-}" ]; then
  SOS=("$3")
  echo "== [1/6] 单 so（旧行为）：${3}"
else
  ABIS="$(apk_abis "$IN")"
  MISSING=()
  if [ -z "$ABIS" ]; then
    echo "== [1/6] 原包没有 lib/<abi>/ → 不带载荷 so（仅 payload.dex）"
  else
    for abi in $ABIS; do
      SO="$SOS_DIR/libscan-$abi.so"
      if [ -f "$SO" ]; then
        SOS+=("$SO")
      else
        MISSING+=("$abi($SO)")
      fi
    done
    if [ ${#MISSING[@]} -gt 0 ]; then
      echo "[patch] FAIL: 原包有这些 ABI 但找不到对应载荷 so：${MISSING[*]}" >&2
      echo "        载荷目录：$SOS_DIR（用 SOS_DIR=... 指定）；先跑 payload/native/build.sh 编出来" >&2
      exit 4
    fi
    echo "== [1/6] 载荷 so（按原包 ABI 自动配齐）：${#SOS[@]} 个 / ABI=$ABIS"
  fi
fi
if [ ${#SOS[@]} -gt 0 ]; then
  for s in "${SOS[@]}"; do
    [ -f "$s" ] || { echo "找不到 so：$s" >&2; exit 4; }
    # ELF e_machine：3=x86 40=armeabi-v7a 62=x86_64 183=arm64-v8a
    ABI_OF_SO="$("$PY" - "$s" <<'PY'
import sys
b = open(sys.argv[1], 'rb').read(20)
print({3: 'x86', 40: 'armeabi-v7a', 62: 'x86_64', 183: 'arm64-v8a'}.get(int.from_bytes(b[18:20], 'little'), '?'))
PY
)"
    echo "   $(basename "$s") → lib/$ABI_OF_SO/libutil.so"
  done
fi
if [ "${CE2_LIST_SOS:-0}" = "1" ]; then
  echo "CE2_LIST_SOS=1：只列 ABI/so，不打补丁。in=$(basename "$IN")  so=${SOS[*]:-<none>}"
  exit 0
fi

echo "== [0/6] 体检：application@android:name"
APPNAME="$("$JAVA" -Dzipalign="$ZIPALIGN" -cp "$BUILD/classes" com.ce2apk.m0.PatchTool --appname "$IN" | tr -d '\r')"
DYN_FLAG=""
PAYLOAD="$BUILD/payload.dex"
if [ -n "$APPNAME" ]; then
  echo "   发现自定义 Application：$APPNAME"
  TMPD="$BUILD/ins-tmp"; rm -rf "$TMPD"; mkdir -p "$TMPD"
  apk_extract_dex "$IN" "$TMPD"
  DESC="L$(echo "$APPNAME" | tr '.' '/');"
  INFO=""
  for d in "$TMPD"/classes*.dex; do
    HIT="$("$JAVA" -cp "$BUILD/classes" com.ce2apk.m0.DexInfo "$d" find "$DESC")" || true
    [ -n "$HIT" ] && INFO="$HIT"
  done
  echo "   dex 里：${INFO:-<没找到>}"
  if echo "$INFO" | grep -q "final=true"; then
    echo "   final=true → 先跑 DexDefinal 去掉 ACC_FINAL（否则没法继承它）"
    rm -f "$DEFINAL_APK"
    "$JAVA" -cp "$BUILD/classes" com.ce2apk.m0.DexDefinal "$IN" "$DEFINAL_APK" "$APPNAME"
    [ -f "$DEFINAL_APK" ] || { echo "[patch] FAIL: DexDefinal 没产出 $DEFINAL_APK"; exit 6; }
    IN="$DEFINAL_APK"
    echo "   后续以去 final 的包为准：$DEFINAL_APK"
  fi
  bash "$M0/dynboot.sh" "$APPNAME" "$DYN_DEX" >/dev/null
  SUPER="$("$JAVA" -cp "$BUILD/classes" com.ce2apk.m0.DexInfo "$DYN_DEX" find 'Lcom/ce2apk/Boot;')"
  echo "   动态 Bootstrap：$SUPER"
  echo "$SUPER" | grep -q "super=$DESC" || { echo "[patch] FAIL: Boot 的 superclass 不对"; exit 5; }
  PAYLOAD="$DYN_DEX"
  DYN_FLAG="--dyn"
else
  echo "   无 android:name（默认 Application）→ 走静态 Bootstrap"
fi

echo "== [2/6] PatchTool 注入  ($(basename "$IN")，payload=$(basename "$PAYLOAD")，so=${#SOS[@]} 个${DYN_FLAG:+，dyn})"
PATCH_ARGS=(patch "$IN" "$RAW_APK" "$PAYLOAD" com.ce2apk.Boot)
[ -n "$DYN_FLAG" ] && PATCH_ARGS+=("$DYN_FLAG")
for s in ${SOS[@]+"${SOS[@]}"}; do PATCH_ARGS+=(--so "$s"); done
"$JAVA" -Dzipalign="$ZIPALIGN" -cp "$BUILD/classes" com.ce2apk.m0.PatchTool "${PATCH_ARGS[@]}"
[ -f "$RAW_APK" ] || { echo "[patch] FAIL: PatchTool 没产出 $RAW_APK"; exit 7; }

# 有载荷 so → 16 KiB 页对齐（-P 16 4）；没有 → 普通 4 字节对齐
# 注意 zipalign 的参数顺序：先 flag（-f / -c + -p / -P <kb> <align>），再 in out
if [ ${#SOS[@]} -gt 0 ]; then ALIGN=(-P 16 4); else ALIGN=(-p 4); fi
echo "== [2b/6] zipalign ${ALIGN[*]}"
"$ZIPALIGN" -f "${ALIGN[@]}" "$RAW_APK" "$ALIGNED"

if [ ! -f "$KS" ]; then
  echo "== [3/6] 生成 keystore（一次）"
  "$KEYTOOL" -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias ce2apk -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=CE2APK, O=CE2APK, C=CN" >/dev/null 2>&1
else
  echo "== [3/6] keystore 已存在，复用"
fi

echo "== [4/6] apksigner (v1+v2+v3)"
"$JAVA" -jar "$APKSIGNER_JAR" sign \
  --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT" "$ALIGNED"

echo "== [5/6] 产物自检"
set +e
"$ZIPALIGN" -c "${ALIGN[@]}" "$OUT" > "$BUILD/zipalign-check.txt" 2>&1; ZIP_RC=$?
"$JAVA" -jar "$APKSIGNER_JAR" verify --verbose --print-certs "$OUT" > "$BUILD/verify.txt" 2>&1; SIG_RC=$?

"$PY" - "$OUT" ${SOS[@]+"${SOS[@]}"} <<'PY'
import sys, zipfile, re
out = sys.argv[1]
sos = sys.argv[2:]
z = zipfile.ZipFile(out)
names = z.namelist()


def idx(n):
    m = re.match(r'classes(\d*)\.dex$', n)
    return 1 if m.group(1) == '' else int(m.group(1))


dexes = sorted([n for n in names if n.startswith('classes') and n.endswith('.dex')], key=idx)
print(f"   dex: {dexes}")
bad = []
EM = {3: 'x86', 40: 'armeabi-v7a', 62: 'x86_64', 183: 'arm64-v8a'}
for src in sos:
    with open(src, 'rb') as f:
        so = f.read()
    abi = EM.get(int.from_bytes(so[18:20], 'little'))
    if abi is None:
        bad.append(f'{src}: 未知 ELF e_machine')
        continue
    name = f'lib/{abi}/libutil.so'
    if (names.count(name) != 1 or z.getinfo(name).compress_type != zipfile.ZIP_STORED
            or z.read(name) != so):
        bad.append(name)
        print(f'   [FAIL] {name}（缺失 / 不是 STORED / 内容与源 so 不一致）')
    else:
        print(f'   {name} STORED {len(so)} bytes OK')
if not dexes:
    bad.append('no dex')
else:
    nums = [idx(n) for n in dexes]
    if nums != list(range(1, len(nums) + 1)):
        bad.append('dex numbering gap')
    boot_in = [n for n in dexes if b'Lcom/ce2apk/Boot;' in z.read(n)]
    overlay_in = [n for n in dexes if b'Lcom/ce2apk/ui/Overlay;' in z.read(n)]
    native_in = [n for n in dexes if b'Lcom/ce2apk/core/Native;' in z.read(n)]
    print(f"   Boot 类出现在: {boot_in}")
    print(f"   Overlay 类出现在: {overlay_in}")
    print(f"   Native 类出现在: {native_in}")
    if not boot_in:
        bad.append('Boot class missing')
    if not overlay_in:
        bad.append('Overlay class missing（面板 UI 没打进 payload dex）')
    if not native_in:
        bad.append('Native class missing（payload dex 缺 core）')
man = z.read('AndroidManifest.xml')
sname = 'com.ce2apk.Boot'
has = (sname.encode('utf-8') in man) or (sname.encode('utf-16-le') in man)
print(f"   manifest: {len(man)} bytes, 含 Boot 字符串: {has}")
if not has:
    bad.append('manifest missing Boot string')
if bad:
    print('   self-check problems:', bad)
sys.exit(1 if bad else 0)
PY
BOOT_RC=$?
set -e

echo "   zipalign -c ${ALIGN[*]} : $([ $ZIP_RC -eq 0 ] && echo OK || echo FAIL)"
echo "   apksigner verify : $([ $SIG_RC -eq 0 ] && echo OK || echo FAIL)"
echo "   dex/so/manifest 自检: $([ $BOOT_RC -eq 0 ] && echo OK || echo FAIL)"
grep -E "Verifies|Verified using v(1|2|3) scheme" "$BUILD/verify.txt" | sed 's/^/   /' || true
grep -E "certificate SHA-256 digest" "$BUILD/verify.txt" | head -1 | sed 's/^/   /' || true
echo "   out sha256       : $(sha256sum "$OUT" | cut -d' ' -f1)"

if [ $ZIP_RC -ne 0 ] || [ $SIG_RC -ne 0 ] || [ $BOOT_RC -ne 0 ]; then
  echo "== [6/6] FAIL"
  exit 10
fi
echo "== [6/6] OK -> $OUT"
