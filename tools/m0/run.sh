#!/usr/bin/env bash
# M0：给一个 APK 打补丁、签名、验收（Windows Git Bash 与 Linux/CI runner 通用）
#   用法：run.sh <in.apk> <out.apk> [soPath]
#
# 可用环境变量覆盖（CI 里由 workflow 传入）：
#   JDK=...  SDK=...  BT=...  KS=<keystore 路径>  PY=<python>  ZIPALIGN=...  APKSIGNER_JAR=...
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
IN="${1:?usage: run.sh <in.apk> <out.apk> [soPath]}"
OUT="${2:?usage: run.sh <in.apk> <out.apk> [soPath]}"
IN="$(cd "$(dirname "$IN")" && pwd)/$(basename "$IN")"
RAW_APK="$BUILD/unaligned.apk"
ALIGNED="$BUILD/patched-aligned.apk"

# Windows（Git Bash / Cygwin）下的 build-tools 二进制带 .exe，Linux 没有
case "${OSTYPE:-}" in
  msys*|cygwin*) EXE=".exe" ;;
  *) EXE="" ;;
esac
ZIPALIGN="${ZIPALIGN:-$BT/zipalign$EXE}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$BT/lib/apksigner.jar}"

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

echo "== [0/6] 体检：application@android:name"
APPNAME="$("$JAVA" -Dzipalign="$ZIPALIGN" -cp "$BUILD/classes" com.ce2apk.m0.PatchTool --appname "$IN" | tr -d '\r')"
DYN_FLAG=""
PAYLOAD="$BUILD/payload.dex"
if [ -n "$APPNAME" ]; then
  echo "   发现自定义 Application：$APPNAME"
  TMPD="$BUILD/ins-tmp"; rm -rf "$TMPD"; mkdir -p "$TMPD"
  ( cd "$TMPD" && unzip -o -q "$IN" 'classes*.dex' )
  DESC="L$(echo "$APPNAME" | tr '.' '/');"
  INFO=""
  for d in "$TMPD"/classes*.dex; do
    HIT="$("$JAVA" -cp "$BUILD/classes" com.ce2apk.m0.DexInfo "$d" find "$DESC")" || true
    [ -n "$HIT" ] && INFO="$HIT"
  done
  echo "   dex 里：${INFO:-<没找到>}"
  if echo "$INFO" | grep -q "final=true"; then
    echo "[patch] REFUSE: $APPNAME 是 final 类，无法继承 —— 这个包用动态 Bootstrap 做不了"
    exit 3
  fi
  bash "$M0/dynboot.sh" "$APPNAME" "$BUILD/payload-dyn.dex" >/dev/null
  SUPER="$("$JAVA" -cp "$BUILD/classes" com.ce2apk.m0.DexInfo "$BUILD/payload-dyn.dex" find 'Lcom/ce2apk/Boot;')"
  echo "   动态 Bootstrap：$SUPER"
  echo "$SUPER" | grep -q "super=$DESC" || { echo "[patch] FAIL: Boot 的 superclass 不对"; exit 5; }
  PAYLOAD="$BUILD/payload-dyn.dex"
  DYN_FLAG="dyn"
else
  echo "   无 android:name（默认 Application）→ 走静态 Bootstrap"
fi

echo "== [1/6] manifest + dex 注入  ($(basename "$IN"))"
ALIGN=(-p 4)
if [ -n "${3:-}" ]; then
  ALIGN=(-P 16 4)
  echo "== [2/6] PatchTool + zipalign -P 16 4"
  "$JAVA" -Dzipalign="$ZIPALIGN" -cp "$BUILD/classes" com.ce2apk.m0.PatchTool patch "$IN" "$ALIGNED" "$PAYLOAD" com.ce2apk.Boot "$3" $DYN_FLAG
else
  "$JAVA" -Dzipalign="$ZIPALIGN" -cp "$BUILD/classes" com.ce2apk.m0.PatchTool "$IN" "$RAW_APK" "$PAYLOAD" com.ce2apk.Boot $DYN_FLAG
  echo "== [2/6] zipalign -p 4"
  "$ZIPALIGN" -p -f 4 "$RAW_APK" "$ALIGNED"
fi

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

"$PY" - "$OUT" "${3:-}" <<'PY'
import sys, zipfile, re
out = sys.argv[1]
z = zipfile.ZipFile(out)
names = z.namelist()
def idx(n):
    m = re.match(r'classes(\d*)\.dex$', n)
    return 1 if m.group(1) == '' else int(m.group(1))
dexes = sorted([n for n in names if n.startswith('classes') and n.endswith('.dex')], key=idx)
print(f"   dex: {dexes}")
bad = []
if sys.argv[2]:
    with open(sys.argv[2], 'rb') as f:
        so = f.read()
    abi = {62:'x86_64', 183:'arm64-v8a', 40:'armeabi-v7a'}[int.from_bytes(so[18:20], 'little')]
    name = f'lib/{abi}/libutil.so'
    if names.count(name) != 1 or z.getinfo(name).compress_type != zipfile.ZIP_STORED or z.read(name) != so:
        bad.append(name)
    else:
        print(f'   {name} STORED {len(so)} bytes OK')
if not dexes:
    bad.append('no dex')
else:
    nums = [idx(n) for n in dexes]
    if nums != list(range(1, len(nums) + 1)):
        bad.append('dex numbering gap')
    boot_in = [n for n in dexes if b'Lcom/ce2apk/Boot;' in z.read(n)]
    print(f"   Boot 类出现在: {boot_in}")
    if not boot_in:
        bad.append('Boot class missing')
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
echo "   dex/manifest 自检: $([ $BOOT_RC -eq 0 ] && echo OK || echo FAIL)"
grep -E "Verifies|Verified using v(1|2|3) scheme" "$BUILD/verify.txt" | sed 's/^/   /' || true
grep -E "certificate SHA-256 digest" "$BUILD/verify.txt" | head -1 | sed 's/^/   /' || true
echo "   out sha256       : $(sha256sum "$OUT" | cut -d' ' -f1)"

if [ $ZIP_RC -ne 0 ] || [ $SIG_RC -ne 0 ] || [ $BOOT_RC -ne 0 ]; then
  echo "== [6/6] FAIL"
  exit 10
fi
echo "== [6/6] OK -> $OUT"
