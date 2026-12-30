#include "ce2apk_core.h"
#include <assert.h>
#include <stdio.h>

int main(void) {
    Ce2Engine e;
    Ce2Mem m;
    uint8_t data[2101 * 4] = {0};
    ce2_mem_view(&m, 0, data, 24);
    ce2_engine_init(&e, CE2_TYPE_I64, 8);
    const int64_t v = INT64_C(9007199254740993);
    assert(ce2_engine_write_long(&m, 0, e.type, v - 1));
    assert(ce2_engine_write_long(&m, 8, e.type, v));
    assert(ce2_engine_write_long(&m, 16, e.type, INT64_MAX));
    assert(!ce2_engine_write(&m, 16, e.type, 0x1p63));
    assert(ce2_engine_first(&e, &m, CE2_EXACT, 0x1p63, 0) == 0);
    assert(ce2_engine_first_long(&e, &m, CE2_EXACT, INT64_MAX, 0) == 1);
    assert(ce2_engine_next(&e, &m, CE2_EXACT, 0x1p63) == -1);
    assert(ce2_engine_write(&m, 16, e.type, -0x1p63));
    assert(ce2_engine_next(&e, &m, CE2_DEC_BY, -0x1p63) == 0);
    assert(ce2_engine_first(&e, &m, CE2_EXACT, -0x1p63, 0) == 1);
    assert(ce2_engine_write_long(&m, 16, e.type, INT64_MAX));
    assert(ce2_engine_next(&e, &m, CE2_INC_BY, -0x1p63) == 0);
    assert(!ce2_engine_write_long(&m, 17, e.type, 0));
    assert(!ce2_engine_write_long(&m, 0, CE2_TYPE_I8, 128));
    assert(!ce2_engine_write_long(&m, 0, CE2_TYPE_F32, 1));
    assert(ce2_engine_first_long(&e, &m, CE2_BETWEEN, v, INT64_MAX) == 2);
    assert(ce2_engine_next_long(&e, &m, CE2_EXACT, v) == 1 && e.offs[0] == 8);
    ce2_engine_undo(&e);
    assert(ce2_engine_write_long(&m, 16, e.type, INT64_MIN));
    assert(ce2_engine_next_long(&e, &m, CE2_INC_BY, INT64_MAX) == 0);
    ce2_engine_undo(&e);
    assert(ce2_engine_next_long(&e, &m, CE2_EXACT, INT64_MIN) == 1);
    ce2_engine_dispose(&e);

    ce2_mem_view(&m, 0, data, sizeof data);
    ce2_engine_init(&e, CE2_TYPE_I32, 4);
    assert(ce2_engine_first(&e, &m, CE2_UNKNOWN, 0, 0) == 2101);
    assert(ce2_engine_next(&e, &m, CE2_SAME, 0) == 2101);
    ce2_engine_undo(&e);
    assert(!e.has_undo && e.n == 2101);
    for (int i = 1024; i < 2101; ++i)
        if (i % 67) data[i * 4] = 1;
    assert(ce2_engine_next_long(&e, &m, CE2_SAME, 0) == 1040);
    for (int i = 0; i < 1040; ++i)
        assert(e.offs[i] == 4 * (i < 1024 ? i : (16 + i - 1024) * 67));
    ce2_engine_undo(&e);
    assert(e.n == 2101 && e.raws[1024] == 0);
    m.len = 4096;
    assert(ce2_engine_next(&e, &m, CE2_SAME, 0) == 1024);
    assert(ce2_engine_next(&e, &m, CE2_SAME, 0) == 1024);
    ce2_engine_undo(&e);
    assert(!e.has_undo && e.n == 1024);
    ce2_engine_dispose(&e);
    puts("long + SAME regression PASS");
}
