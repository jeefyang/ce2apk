/*
 * JNI 桥（M1 起步）：把 core/c 的扫描引擎和 /proc/self/maps 暴露给 Java。
 * 目前提供三个方法：ping / scannableMaps / selfTest（在自建内存里跑一遍扫描）。
 */
#include <jni.h>
#include <android/log.h>
#include <stdlib.h>
#include <string.h>
#include <stdio.h>

#include "maps.h"
#include "ce2apk_core.h"

#define TAG "CE2APK"

JNIEXPORT jint JNICALL Java_com_ce2apk_core_Native_ping(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    return 1;
}

static void clear_exception(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

/* maps 的 name 是内核原样字节，可能是非法 UTF-8；NewStringUTF 在 CheckJNI 下会崩。
 * 这里把非可打印 ASCII 一律转义成 \xNN，保证送给 NewStringUTF 的永远是纯 ASCII。 */
static size_t escape_name(const char *in, char *out, size_t cap) {
    size_t n = 0;
    for (const unsigned char *p = (const unsigned char *)in; *p; p++) {
        if (*p >= 0x20 && *p < 0x7f) {
            if (n + 1 >= cap) break;
            out[n++] = (char)*p;
        } else {
            if (n + 5 > cap) break;
            int w = snprintf(out + n, cap - n, "\\x%02X", (unsigned)*p);
            if (w < 0) break;
            n += (size_t)w;
        }
    }
    if (cap) out[n] = 0;
    return n;
}

/* 返回所有可扫描区域，格式 "start-end perms name" */
JNIEXPORT jobjectArray JNICALL Java_com_ce2apk_core_Native_scannableMaps(JNIEnv *env, jclass cls) {
    (void) cls;
    /* 每次调用各自分配，不往共享 static 上写（并发 JNI 调用无数据竞争）。 */
    ce2apk_region *regs = malloc(CE2APK_MAX_REGIONS * sizeof *regs);
    if (!regs) return NULL;
    int n = ce2apk_read_maps(regs, CE2APK_MAX_REGIONS);
    if (n < 0) {
        free(regs);
        return NULL;
    }

    int cnt = 0;
    for (int i = 0; i < n; i++) if (regs[i].scannable) cnt++;

    jclass strCls = (*env)->FindClass(env, "java/lang/String");
    if (!strCls || (*env)->ExceptionCheck(env)) {
        if (strCls) (*env)->DeleteLocalRef(env, strCls);
        clear_exception(env);
        free(regs);
        return NULL;
    }
    jobjectArray arr = (*env)->NewObjectArray(env, cnt, strCls, NULL);
    (*env)->DeleteLocalRef(env, strCls);
    if (!arr || (*env)->ExceptionCheck(env)) {
        if (arr) (*env)->DeleteLocalRef(env, arr);
        clear_exception(env);
        free(regs);
        return NULL;
    }

    int k = 0;
    char escaped[CE2APK_NAME_LEN * 4 + 8];
    char buf[CE2APK_NAME_LEN * 4 + 96];
    for (int i = 0; i < n && k < cnt; i++) {
        if (!regs[i].scannable) continue;
        escape_name(regs[i].name, escaped, sizeof escaped);
        snprintf(buf, sizeof(buf), "%llx-%llx %s%s%s %s",
                 (unsigned long long) regs[i].start, (unsigned long long) regs[i].end,
                 regs[i].readable ? "r" : "-", regs[i].writable ? "w" : "-",
                 regs[i].executable ? "x" : "-", escaped);
        jstring s = (*env)->NewStringUTF(env, buf);
        if (!s || (*env)->ExceptionCheck(env)) {
            if (s) (*env)->DeleteLocalRef(env, s);
            (*env)->DeleteLocalRef(env, arr);
            clear_exception(env);
            free(regs);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, arr, k++, s);
        (*env)->DeleteLocalRef(env, s);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, arr);
            clear_exception(env);
            free(regs);
            return NULL;
        }
    }
    free(regs);
    return arr;
}

/*
 * 在自建内存里做一次 i32 精确扫描，验证引擎在设备上跑得通：
 * 填 4096 个 i32，其中 3 个等于 12345 → 首次扫 EXACT 应得 3；改一个值 → 再次扫 EXACT 应得 2。
 * 返回命中的候选数（成功时 2），失败返回 -1。
 */
JNIEXPORT jint JNICALL Java_com_ce2apk_core_Native_selfTest(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    const int N = 4096;
    Ce2Mem *m = ce2_mem_alloc(0x10000000ULL, (int64_t) N * 4);
    if (!m) return -1;
    for (int i = 0; i < N; i++) ce2_mem_write_raw(m, (int64_t) i * 4, 4, (uint64_t)(i % 100));
    ce2_mem_write_raw(m, 100 * 4, 4, 12345);
    ce2_mem_write_raw(m, 200 * 4, 4, 12345);
    ce2_mem_write_raw(m, 300 * 4, 4, 12345);

    Ce2Engine e;
    ce2_engine_init(&e, CE2_TYPE_I32, 4);
    int64_t hits = ce2_engine_first(&e, m, CE2_EXACT, 12345.0, 0.0);
    if (hits == 3) {
        ce2_engine_write(m, 200 * 4, CE2_TYPE_I32, 1.0);
        hits = ce2_engine_next(&e, m, CE2_EXACT, 12345.0);
    } else {
        hits = -1;
    }
    ce2_engine_dispose(&e);
    ce2_mem_free(m);
    return (jint) hits;
}
