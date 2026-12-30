#!/usr/bin/env bash
# Linux / WSL, GCC or clang and JDK headers. No VM or Android runtime needed.
set -euo pipefail
cd "$(dirname "$0")"
case "$OSTYPE" in
    msys*|cygwin*) exec wsl.exe -e bash ./test_host.sh ;;
esac
ulimit -c 0
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
jdk=${JAVA_HOME:-}
if [[ ! -f "$jdk/include/jni.h" ]]; then
    if command -v javac >/dev/null; then
        jdk=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")
    else
        jdk="/mnt/d/Program Files/Eclipse Adoptium/jdk-11.0.26.4-hotspot"
    fi
fi
test -f "$jdk/include/jni.h" || { echo "Set JAVA_HOME to a JDK" >&2; exit 1; }
if [[ ! -f "$jdk/include/linux/jni_md.h" ]]; then
    # Windows JDK on WSL: use the Linux ABI for the three platform types.
    cat > "$tmp/jni_md.h" <<'EOF'
#define JNIEXPORT
#define JNIIMPORT
#define JNICALL
typedef int jint;
typedef long long jlong;
typedef signed char jbyte;
EOF
fi
mkdir "$tmp/android"
touch "$tmp/android/log.h"
cc=( "${CC:-gcc}" -std=gnu11 -D_GNU_SOURCE -O2 -Wall -Wextra -I../../core/c
     -I"$tmp" -I"$jdk/include" -I"$jdk/include/linux" )
"${cc[@]}" test_host.c jni_scan.c probe.c sig_guard.c ../../core/c/ce2apk_core.c -pthread -lm -o "$tmp/test"
"$tmp/test"
