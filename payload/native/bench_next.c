/* Standalone Android benchmark. See README for build instructions. */
#include "ce2apk_core.h"
#include <stdio.h>
#include <stdlib.h>
#include <time.h>

static double ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec * 1000.0 + t.tv_nsec / 1e6;
}

int main(void) {
    const size_t slots = 1u << 23;
    const size_t counts[] = {10000, 32768, 100000, 1000000, slots};
    int32_t *data = calloc(slots, sizeof *data);
    if (!data) return 1;
    Ce2Mem mem;
    ce2_mem_view(&mem, (uintptr_t)data, (uint8_t *)data, slots * sizeof *data);
    for (size_t k = 0; k < sizeof counts / sizeof counts[0]; ++k) {
        size_t n = counts[k];
        for (size_t i = 0; i < n; ++i) data[(uint64_t)i * slots / n] = 12345;
        for (int trial = 0; trial < 6; ++trial) {
            Ce2Engine e;
            ce2_engine_init(&e, CE2_TYPE_I32, 4);
            if (ce2_engine_first(&e, &mem, n == slots ? CE2_UNKNOWN : CE2_EXACT,
                                 12345, 0) != (int64_t)n) return 2;
            double start = ms();
            int64_t kept = ce2_engine_next(&e, &mem, CE2_SAME, 0);
            double elapsed = ms() - start;
            if (kept != (int64_t)n) return 3;
            if (trial) printf("%zu %.3f ms\n", n, elapsed);
            ce2_engine_dispose(&e);
        }
        for (size_t i = 0; i < n; ++i) data[(uint64_t)i * slots / n] = 0;
    }
    free(data);
    return 0;
}
