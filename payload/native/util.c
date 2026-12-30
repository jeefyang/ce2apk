/*
 * CE2APK 载荷的 native 部分（M0b）
 *
 * 入包名：lib/<abi>/libutil.so      运行时：System.loadLibrary("util")
 * 构建产物：libscan-<abi>.so         （中性名字见 docs/02 F-109 / docs/05）
 *
 * M0b 只做一件事：JNI_OnLoad 打 `[boot] so_loaded` —— 这是 M0b 的验收信号，
 * 不能用 Java 日志替代（docs/04 M0b）。
 *
 * 后续 M1 在这里挂：/proc/self/maps 枚举、读/写原语、扫描引擎（core/c 语义基准）。
 */
#include <jni.h>
#include <android/log.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include "lifecycle.h"

#define CE2APK_TAG "CE2APK"
#define CE2APK_NATIVE_VERSION 1

static void ce2apk_log(const char *fmt, ...) {
    char buf[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    __android_log_print(ANDROID_LOG_INFO, CE2APK_TAG, "%s", buf);
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    /* 这一行就是 M0b 的验收点 */
    ce2apk_log("[boot] so_loaded");
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM *vm, void *reserved) {
    (void) vm;
    (void) reserved;
    freeze_shutdown();
    probe_shutdown();
    scan_release();
    ce2apk_log("[boot] so_unloaded");
}
