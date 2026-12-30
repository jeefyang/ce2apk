#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include "ce2apk_core.h"

static double monotonic_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * 1000.0 + ts.tv_nsec / 1e6;
}

JNIEXPORT jdouble JNICALL Java_com_ce2apk_Boot_next32Millis(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    const size_t bytes = 32u << 20;
    const int64_t candidates = bytes / 4;
    uint8_t *data = malloc(bytes);
    if (!data) return -1;
    memset(data, 0x23, bytes);
    Ce2Mem mem;
    Ce2Engine engine;
    ce2_mem_view(&mem, (uintptr_t)data, data, bytes);
    ce2_engine_init(&engine, CE2_TYPE_I32, 4);
    double elapsed = -1;
    if (ce2_engine_first(&engine, &mem, CE2_UNKNOWN, 0, 0) == candidates) {
        double start = monotonic_ms();
        int64_t kept = ce2_engine_next(&engine, &mem, CE2_SAME, 0);
        if (kept == candidates) elapsed = monotonic_ms() - start;
    }
    ce2_engine_dispose(&engine);
    free(data);
    return elapsed;
}
