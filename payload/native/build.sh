#!/usr/bin/env bash
# 编 libscan-<abi>.so（NDK r27c，只依赖 libc）
#   用法：bash build.sh [abi ...]      默认：armeabi-v7a arm64-v8a x86_64 x86
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="${ANDROID_NDK:-/d/android_sdk/ndk/27.2.12479018}"
# Windows（Git Bash / Cygwin）与 Linux 的 NDK 预编译目录名/后缀不同，都能跑
case "${OSTYPE:-}" in
  msys*|cygwin*) _HOST=windows-x86_64; _SUF=".cmd"; _NM="llvm-nm.exe" ;;
  *)             _HOST=linux-x86_64;   _SUF="";     _NM="llvm-nm" ;;
esac
TOOL="${TOOL:-$NDK/toolchains/llvm/prebuilt/$_HOST/bin}"
OUT="${CE2_OUT:-$HERE/out}"
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(armeabi-v7a arm64-v8a x86_64 x86)

mkdir -p "$OUT"
for abi in "${ABIS[@]}"; do
  case "$abi" in
    armeabi-v7a) CC="$TOOL/armv7a-linux-androideabi24-clang$_SUF" ;;
    arm64-v8a)   CC="$TOOL/aarch64-linux-android24-clang$_SUF" ;;
    x86_64)      CC="$TOOL/x86_64-linux-android24-clang$_SUF" ;;
    x86)         CC="$TOOL/i686-linux-android24-clang$_SUF" ;;
    *) echo "unknown abi: $abi"; exit 1 ;;
  esac
  OUTF="$OUT/libscan-$abi.so"
  "$CC" -shared -fPIC -O2 -Wall -Wextra -Werror \
      -fvisibility=hidden ${CE2_SMOKE:+-DCE2_SMOKE} \
       -o "$OUTF" "$HERE/bench.c" "$HERE/util.c" "$HERE/jni_core.c" "$HERE/maps.c" "$HERE/mem_io.c" "$HERE/sig_guard.c" "$HERE/scan_session.c" "$HERE/jni_scan.c" "$HERE/probe.c" "$HERE/../../core/c/ce2apk_core.c" -I"$HERE/../../core/c" -llog -ldl
  # 缺 JNI_OnLoad 导出 → 白编，直接判失败
  if ! "$TOOL/$_NM" -D --defined-only "$OUTF" | grep -q "JNI_OnLoad"; then
    echo "FAIL: $OUTF 没导出 JNI_OnLoad"; exit 1
  fi
  KB="$(stat -c%s "$OUTF" 2>/dev/null || wc -c < "$OUTF")"
  DESC="$(file -b "$OUTF" 2>/dev/null | cut -d, -f1-2 || echo "?")"
  echo "OK  $OUTF  $KB bytes  $DESC"
done

