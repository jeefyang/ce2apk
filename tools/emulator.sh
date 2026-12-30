#!/usr/bin/env bash
# 模拟器开关： emulator.sh up | down | status
set -uo pipefail
. "$(dirname "$0")/env.sh"
EMU=/d/android_sdk/emulator/emulator.exe
LOG=/tmp/ce2apk-emulator.log

case "${1:-status}" in
  up)
    if "$ADB" devices | grep -q emulator-; then echo "已经在跑了"; exit 0; fi
    (ANDROID_SDK_ROOT="$ANDROID_SDK_ROOT" nohup "$EMU" -avd "$AVD_NAME" -no-window -no-audio -no-boot-anim -no-snapshot \
        -gpu swiftshader_indirect > "$LOG" 2>&1 &)
    echo "启动中…（日志 $LOG）"
    for i in $(seq 1 60); do
      b=$("$ADB" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')
      [ "$b" = "1" ] && { echo "boot_completed=1，可以用了"; exit 0; }
      sleep 5
    done
    echo "60 次探测还没起来，看 $LOG"; exit 1 ;;
  down)
    "$ADB" emu kill 2>/dev/null || true
    echo "已关" ;;
  status)
    "$ADB" devices
    "$ADB" shell getprop ro.build.version.release 2>/dev/null | tr -d '\r' ;;
  *)
    echo "usage: emulator.sh up|down|status"; exit 1 ;;
esac
