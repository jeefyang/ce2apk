#!/usr/bin/env bash
# core/c/build_host.sh —— 在 PC 上编译并跑 C 自测（不依赖 Android 工具链）
#
#   第一遍：-O2 -Wall -Wextra -Wpedantic，产出 out/test_core，跑全部用例（含 >4GB 偏移那条）。
#   第二遍：ASan + UBSan（-DCE2_NO_BIG 跳过 4GiB mmap 那条，省时间），验证没有 UB / 越界 / 泄漏。
#
# 编译器选择：
#   1) 显式 CC=xxx
#   2) 本机的 gcc / cc / clang（Windows 上装了 MinGW 就走这条）
#   3) 否则走 WSL 里的 gcc：本机只有 Android NDK 的 clang，那个 sysroot 里没有
#      stdio.h 之类的 host 头文件，编不出 PC 程序（只能编 Android 目标），所以用 WSL 的 gcc 13。
#
# 跑法：  bash core/c/build_host.sh
# 期望：  最后一行 core-c 自测：N 通过 / 0 失败（N >= 28，0 失败）
set -uo pipefail
cd "$(dirname "$0")"

CFLAGS=${CFLAGS:--std=c11 -O2 -Wall -Wextra -Wpedantic}
LDLIBS=${LDLIBS:--lm}
SRC="test_core.c test_properties.c ce2apk_core.c"
OUT=out

# ---------- 选编译器 ----------
MODE=""
CCBIN=""
if [ -n "${CC:-}" ] && command -v "$CC" >/dev/null 2>&1; then
    MODE=native; CCBIN="$CC"
else
    for c in gcc cc clang; do
        if command -v "$c" >/dev/null 2>&1; then MODE=native; CCBIN="$c"; break; fi
    done
fi
if [ -z "$MODE" ]; then
    if command -v wsl >/dev/null 2>&1; then
        MODE=wsl; CCBIN=gcc
    else
        echo "找不到可用的 C 编译器（gcc / cc / clang / wsl 都没有）" >&2
        exit 127
    fi
fi

# Git Bash 的 /d/xxx 或 D:/xxx → WSL 的 /mnt/d/xxx
wsl_path() {
    local p="$1" d
    if command -v wslpath >/dev/null 2>&1; then
        wslpath -a "$p" 2>/dev/null && return 0
    fi
    p=$(printf '%s' "$p" | sed -e 's|\\\\|/|g')
    case "$p" in
        [A-Za-z]:*)                                  # D:/my/ce2apk  →  /mnt/d/my/ce2apk
            d=$(printf '%s' "${p:0:1}" | tr 'A-Z' 'a-z')
            p="/mnt/$d/${p:3}"
            ;;
        /[A-Za-z]/*)                                 # /d/my/ce2apk  →  /mnt/d/my/ce2apk
            p="/mnt$p"
            ;;
    esac
    printf '%s' "$p"
}

# 统一入口：$1 = 要在本目录里执行的 shell 命令串
run_in_dir() {
    local cmd="$1"
    if [ "$MODE" = native ]; then
        ( eval "$cmd" )
    else
        local wd err rc
        wd=$(wsl_path "$(pwd)")
        err=$(mktemp)
        # WSL_UTF8=1：否则 wsl.exe 的警告是 UTF-16，会把终端弄花
        WSL_UTF8=1 wsl -e bash -lc "cd '$wd' || exit 1; $cmd" 2>"$err"
        rc=$?
        # 只滤掉 wsl.exe 自己的 'wsl:' 警告行，编译器的告警/报错原样保留
        grep -v '^wsl:' "$err" | sed -e 's/\r$//' >&2
        rm -f "$err"
        return $rc
    fi
}

echo "== core-c：$MODE 编译器 $CCBIN，CFLAGS=$CFLAGS"
mkdir -p "$OUT"

# ---------- 第一遍：正式编译 + 全量用例 ----------
if ! run_in_dir "$CCBIN $CFLAGS -o $OUT/test_core $SRC $LDLIBS && ./$OUT/test_core"; then
    echo "core-c 编译/自测失败" >&2
    exit 1
fi

# ---------- 第二遍：ASan + UBSan ----------
echo
echo "== core-c：ASan + UBSan 复跑（跳过 >4GB mmap 那条）"
if run_in_dir "$CCBIN -std=c11 -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=all -DCE2_NO_BIG -o $OUT/test_core_asan $SRC $LDLIBS >/dev/null 2>&1"; then
    if ! run_in_dir "./$OUT/test_core_asan"; then
        echo "ASan/UBSan 这一遍报错（见上面的输出）" >&2
        exit 1
    fi
    echo "ASan/UBSan：干净（无越界 / 无 UB / 无泄漏）"
else
    echo "（这台机器的 $CCBIN 没有 asan/ubsan 运行时，跳过这一遍）"
fi
