#!/usr/bin/env bash
# 动态 Bootstrap：生成一个 extends <目标 Application> 的 Boot 类，编译成 dex
#   用法：dynboot.sh <target.application.Class> <out.dex>
#
# 关键点（codex 评审）：目标类只作为「编译期桩」放进 --classpath，
# 绝不能把桩也打进产物 dex，否则会和 APK 里真正的那个类重复定义。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
# 路径均可用环境变量覆盖（run.sh 会把同一套 SDK/BT/AJ/JDK 传进来）
SDK="${SDK:-/d/android_sdk}"
BT="${BT:-$SDK/build-tools/35.0.1}"
AJ="${AJ:-$SDK/platforms/android-35/android.jar}"
JDK="${JDK:-/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot}"
JAVA="$JDK/bin/java"; JAVAC="$JDK/bin/javac"

TARGET="${1:?usage: dynboot.sh <targetClass> <out.dex>}"
OUT="${2:?usage: dynboot.sh <targetClass> <out.dex>}"
W="$(mktemp -d "${TMPDIR:-/tmp}/ce2apk-dyn.XXXXXX")"
trap 'rm -rf "$W"' EXIT
mkdir -p "$W/stub-src" "$W/stub-classes" "$W/boot-src" "$W/boot-classes" "$W/dex"

PKG="${TARGET%.*}"
CLS="${TARGET##*.}"

# 1) 编译期桩：只有类型，方法都继承自 android.app.Application
mkdir -p "$W/stub-src/$(echo "$PKG" | tr . /)"
cat > "$W/stub-src/$(echo "$PKG" | tr . /)/$CLS.java" <<EOF
package $PKG;
public class $CLS extends android.app.Application {}
EOF
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ" -d "$W/stub-classes" \
  $(find "$W/stub-src" -name '*.java')

# 2) 真正的 Boot：extends 目标类（编译时用桩，运行时解析到 APK 里的真类）
mkdir -p "$W/boot-src/com/ce2apk"
cat > "$W/boot-src/com/ce2apk/Boot.java" <<EOF
package com.ce2apk;

import android.content.Context;
import android.util.Log;

public class Boot extends $PKG.$CLS {
    private static final String TAG = "CE2APK";

    @Override
    protected void attachBaseContext(Context base) {
        Log.i(TAG, "[boot] attach_enter");
        try {
            System.loadLibrary("util");
            Log.i(TAG, "[boot] so_requested");
        } catch (Throwable t) {
            Log.e(TAG, "[boot] so_load_failed: " + t);
        }
        super.attachBaseContext(base);
        Log.i(TAG, "[boot] attach_return");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "[boot] application_created");
    }
}
EOF
"$JAVAC" -encoding UTF-8 -source 8 -target 8 -classpath "$AJ:$W/stub-classes" -d "$W/boot-classes" \
  $(find "$W/boot-src" -name '*.java')

# 3) 只把 Boot.class 作为程序输入；桩放 --classpath，不进产物
"$JAVA" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --lib "$AJ" --min-api 21 \
  --classpath "$W/stub-classes" \
  --output "$W/dex" $(find "$W/boot-classes" -name '*.class')
cp "$W/dex/classes.dex" "$OUT"
echo "[dyn] Boot extends $TARGET -> $OUT ($(stat -c%s "$OUT") bytes)"
