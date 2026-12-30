#!/usr/bin/env bash
# 编 libscan-<abi>.so（NDK r27c，只依赖 libc）
#   用法：bash build.sh [abi ...]      默认：armeabi-v7a arm64-v8a x86_64
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
NDK="${ANDROID_NDK:-/d/android_sdk/ndk/27.2.12479018}"
TOOL="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
OUT="${CE2_OUT:-$HERE/out}"
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(armeabi-v7a arm64-v8a x86_64)

mkdir -p "$OUT"
for abi in "${ABIS[@]}"; do
  case "$abi" in
    armeabi-v7a) CC="$TOOL/armv7a-linux-androideabi24-clang.cmd" ;;
    arm64-v8a)   CC="$TOOL/aarch64-linux-android24-clang.cmd" ;;
    x86_64)      CC="$TOOL/x86_64-linux-android24-clang.cmd" ;;
    x86)         CC="$TOOL/i686-linux-android24-clang.cmd" ;;
    *) echo "unknown abi: $abi"; exit 1 ;;
  esac
  OUTF="$OUT/libscan-$abi.so"
  "$CC" -shared -fPIC -O2 -Wall -Wextra -Werror \
      -fvisibility=hidden ${CE2_SMOKE:+-DCE2_SMOKE} \
       -o "$OUTF" "$HERE/bench.c" "$HERE/util.c" "$HERE/jni_core.c" "$HERE/maps.c" "$HERE/mem_io.c" "$HERE/sig_guard.c" "$HERE/scan_session.c" "$HERE/jni_scan.c" "$HERE/probe.c" "$HERE/../../core/c/ce2apk_core.c" -I"$HERE/../../core/c" -llog -ldl
  # 缺 JNI_OnLoad 导出 → 白编，直接判失败
  if ! "$TOOL/llvm-nm.exe" -D --defined-only "$OUTF" | grep -q "JNI_OnLoad"; then
    echo "FAIL: $OUTF 没导出 JNI_OnLoad"; exit 1
  fi
  echo "OK  $OUTF  $(stat -c%s "$OUTF") bytes  $(file -b "$OUTF" | cut -d, -f1-2)"
done

