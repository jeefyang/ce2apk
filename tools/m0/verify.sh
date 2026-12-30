#!/usr/bin/env bash
# M0 设备侧验收：装包 → 清日志 → 启动 → 抓 CE2APK 日志
#   有设备：执行并给 PASS/FAIL
#   没设备：打印 NOT_RUN（不要假装通过）
#
# 用法：verify.sh <patched.apk> <package> [--no-so]
set -uo pipefail

# adb 路径可覆盖：ADB=... 或 SDK=...；Windows（Git Bash / Cygwin）下加 .exe
case "${OSTYPE:-}" in msys*|cygwin*) _EXE=".exe" ;; *) _EXE="" ;; esac
SDK="${SDK:-/d/android_sdk}"
ADB="${ADB:-$SDK/platform-tools/adb$_EXE}"
APK="${1:?usage: verify.sh <patched.apk> <package> [--no-so]}"
PKG="${2:?usage: verify.sh <patched.apk> <package> [--no-so]}"

if (( $# > 3 )) || [[ -n "${3:-}" && "$3" != --no-so ]]; then
  echo "usage: verify.sh <patched.apk> <package> [--no-so]"
  exit 2
fi
devs=$("$ADB" devices 2>/dev/null | tr -d '\r' | awk 'NR>1 && $2=="device"{c++} END{print c+0}')
if [ "$devs" -eq 0 ]; then
  echo "NOT_RUN: 没有连接设备（adb devices 为空）—— 请连上手机或启动模拟器后重跑"
  echo "         APK=$APK  PKG=$PKG"
  exit 2  # 2 = NOT_RUN（不要当成 PASS）
fi

echo "== device: $("$ADB" shell getprop ro.product.model | tr -d '\r')  sdk=$("$ADB" shell getprop ro.build.version.sdk | tr -d '\r')  page=$("$ADB" shell getconf PAGESIZE | tr -d '\r')"

echo "== install"
"$ADB" install -r -t "$APK" 2>&1 | tail -2
RC=$?
[ $RC -ne 0 ] && { echo "FAIL: install 失败"; exit 1; }

echo "== clear logcat + launch"
"$ADB" shell am force-stop "$PKG" || exit 1
"$ADB" logcat -c || exit 1
"$ADB" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
sleep 5

PID=$("$ADB" shell pidof "$PKG" | tr -d '\r')
echo "== pid: ${PID:-<none>}"

LOGS=$("$ADB" logcat -d --pid="$PID" -s CE2APK:I 2>/dev/null | tr -d '\r')
echo "== CE2APK 日志:"
echo "$LOGS" | sed 's/^/   /'

ok=1
echo "$LOGS" | grep -q "\[boot\] attach_enter" || ok=0
echo "$LOGS" | grep -q "\[boot\] application_created" || ok=0
if [[ "${3:-}" != --no-so ]]; then
  grep -Fq '[boot] so_loaded' <<< "$LOGS" || { echo "缺少 [boot] so_loaded"; ok=0; }
fi
[ -n "$PID" ] || ok=0

if [ $ok -eq 1 ]; then
  echo "PASS: 进程存活 + 所需 boot 日志都在"
else
  echo "FAIL: 缺日志或进程没起来"
  exit 1
fi
