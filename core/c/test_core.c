/*
 * test_core.c —— C 版扫描引擎自测
 *
 *   1) 前 28 条：把 core/src/com/ce2apk/core/SelfTest.java 的 28 条断言
 *      照搬过来（同名、同参数、同预期），逐条对拍 Java 语义。
 *   2) 之后是 C 侧自己关心的边界（int64 偏移、分块重叠、NaN、容差、
 *      write 拒绝路径、OOM/越界保护、>4GB 偏移等）。
 *
 * 打印：core-c 自测：N 通过 / M 失败    （M>0 时退出码 1）
 */
#include "ce2apk_core.h"

#include <inttypes.h>
#include <limits.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(__unix__) || defined(__APPLE__)
#include <sys/mman.h>
#define CE2_TEST_BIG 1
#endif

/* 地址/偏移一律 8 字节（禁止 uint32_t 存地址） */
_Static_assert(sizeof(int64_t) == 8, "int64_t 必须是 8 字节");
_Static_assert(sizeof(((Ce2Mem *)0)->len) == 8, "Ce2Mem.len 必须是 int64_t");
_Static_assert(sizeof(((Ce2Mem *)0)->base) == 8, "Ce2Mem.base 必须是 uint64_t");
_Static_assert(sizeof(((Ce2Engine *)0)->offs[0]) == 8, "候选偏移必须存 int64_t");
_Static_assert(sizeof(((Ce2Engine *)0)->raws[0]) == 8, "位模式必须存 uint64_t");

static int pass = 0, fail = 0;

static void check(const char *name, int ok, const char *detail) {
    if (ok) {
        pass++;
        printf("  ✓ %s\n", name);
    } else {
        fail++;
        printf("  ✗ %s%s%s\n", name, (detail && detail[0]) ? "  → " : "", detail ? detail : "");
    }
}

/* 在候选里找某个偏移（Java 版循环扫 addrAt 的写法） */
static int has_addr(const Ce2Engine *e, int64_t want) {
    for (size_t i = 0; i < ce2_engine_count(e); i++)
        if (ce2_engine_addr_at(e, i) == want) return 1;
    return 0;
}

void test_properties(void);

int main(void) {
    test_properties();
    char d[192];
    d[0] = '\0';

    /* ============================================================ *
     * 第一部分：照搬 SelfTest.java 的 28 条
     * ============================================================ */

    /* 1) 精确搜索 + 收敛 */
    Ce2Mem *m = ce2_mem_alloc(0x10000, 4096);
    if (!m) { printf("OOM\n"); return 2; }
    const int64_t hp = 0x100, gold = 0x200;
    ce2_mem_write_raw(m, hp, 4, 100);
    ce2_mem_write_raw(m, gold, 4, 100);
    for (int i = 0; i < 200; i++) ce2_mem_write_raw(m, 0x400 + i * 4, 4, (uint64_t)(i % 50)); /* 噪声 */

    Ce2Engine e;
    ce2_engine_init(&e, CE2_TYPE_I32, 4);
    int64_t n0 = ce2_engine_first(&e, m, CE2_EXACT, 100, 0);
    snprintf(d, sizeof d, "n=%" PRId64, n0);
    check("精确搜索能找到 =100 的候选", n0 >= 2 && n0 < 20, d);
    check("整数复扫拒绝非法参数并保留候选",
          ce2_engine_next(&e, m, CE2_EXACT, NAN) == -1 &&
          ce2_engine_next(&e, m, CE2_INC_BY, 0.5) == -1 &&
          ce2_engine_count(&e) == (size_t)n0, "");
    Ce2Engine numeric;
    ce2_engine_init(&numeric, CE2_TYPE_F32, 4);
    check("F32 拒绝溢出和非有限差值",
          ce2_engine_next(&numeric, m, CE2_DEC_BY, 0x1p128) == -1 &&
          ce2_engine_next(&numeric, m, CE2_INC_BY, INFINITY) == -1, "");
    ce2_engine_dispose(&numeric);
    ce2_engine_init(&numeric, CE2_TYPE_F64, 8);
    check("F64 拒绝 NaN 差值", ce2_engine_next(&numeric, m, CE2_DEC_BY, NAN) == -1, "");
    ce2_engine_dispose(&numeric);

    ce2_mem_write_raw(m, gold, 4, 90);                       /* 金币 100 → 90 */
    int64_t n1 = ce2_engine_next(&e, m, CE2_EXACT, 90);
    snprintf(d, sizeof d, "n=%" PRId64, n1);
    check("再次搜索收敛到金币", n1 == 1 && ce2_engine_addr_at(&e, 0) == gold, d);

    /* 2) 撤销恢复上一轮条件 */
    ce2_engine_undo(&e);
    snprintf(d, sizeof d, "count=%zu", ce2_engine_count(&e));
    check("撤销回到上一轮候选", ce2_engine_count(&e) == (size_t)n0, d);

    /* 3) 未知初始 + 变化 */
    Ce2Engine e2;
    ce2_engine_init(&e2, CE2_TYPE_I32, 4);
    int64_t u0 = ce2_engine_first(&e2, m, CE2_UNKNOWN, 0, 0);
    snprintf(d, sizeof d, "u0=%" PRId64, u0);
    check("未知初始值收下全部对齐槽位", u0 == 4096 / 4, d);
    ce2_mem_write_raw(m, hp, 4, 80);
    int64_t u1 = ce2_engine_next(&e2, m, CE2_CHANGED, 0);
    snprintf(d, sizeof d, "u1=%" PRId64, u1);
    check("变化过滤收敛到 HP", u1 == 1 && ce2_engine_addr_at(&e2, 0) == hp, d);

    /* 4) 增大 / 减小 / 增减 N */
    ce2_mem_write_raw(m, hp, 4, 100);
    Ce2Engine e3;
    ce2_engine_init(&e3, CE2_TYPE_I32, 4);
    ce2_engine_first(&e3, m, CE2_UNKNOWN, 0, 0);
    ce2_mem_write_raw(m, hp, 4, 130);
    check("变大", ce2_engine_next(&e3, m, CE2_UP, 0) == 1 && ce2_engine_addr_at(&e3, 0) == hp, "");
    ce2_mem_write_raw(m, hp, 4, 120);
    check("减了 10", ce2_engine_next(&e3, m, CE2_DEC_BY, 10) == 1, "");
    ce2_mem_write_raw(m, hp, 4, 130);
    check("增了 10", ce2_engine_next(&e3, m, CE2_INC_BY, 10) == 1, "");

    /* 5) 区间 */
    Ce2Engine e4;
    ce2_engine_init(&e4, CE2_TYPE_I32, 4);
    int64_t b = ce2_engine_first(&e4, m, CE2_BETWEEN, 100, 130);
    snprintf(d, sizeof d, "b=%" PRId64, b);
    check("介于 100..130", b >= 1, d);

    /* 6) 字节序列 + 通配 */
    ce2_engine_write(m, 0x900, CE2_TYPE_I32, 100);           /* 造一个 100 出来 */
    Ce2Engine e5;
    ce2_engine_init(&e5, CE2_TYPE_I32, 1);
    const uint8_t pat[4] = { (uint8_t)0x64, 0, 0, 0 };       /* 小端 100 */
    const uint8_t mask[4] = { 1, 1, 1, 1 };
    int64_t bp = ce2_engine_first_bytes(&e5, m, pat, mask, 4);
    snprintf(d, sizeof d, "bp=%" PRId64, bp);
    check("字节序列搜索", bp >= 1, d);

    /* 7) 写值：范围 / 补码 / 小数 */
    check("i8 写 127 允许（有符号上限）", ce2_engine_write(m, 0x800, CE2_TYPE_I8, 127), "");
    check("i8 写 128 被拒（超出有符号 i8）", !ce2_engine_write(m, 0x800, CE2_TYPE_I8, 128), "");
    check("i8 写 12.5 被拒", !ce2_engine_write(m, 0x800, CE2_TYPE_I8, 12.5), "");
    check("i32 写 -1 → 原始位 FFFFFFFF",
          ce2_engine_write(m, 0x804, CE2_TYPE_I32, -1) && ce2_mem_read_raw(m, 0x804, 4) == 0xFFFFFFFFULL, "");
    Ce2Engine e6;
    ce2_engine_init(&e6, CE2_TYPE_I32, 4);
    check("i32 的 -1 能被精确搜到", ce2_engine_first(&e6, m, CE2_EXACT, -1, 0) == 1, "");

    /* 8) f32 精度：写 0.1，用 double 的 0.1 搜能命中（fround） */
    ce2_engine_write(m, 0x808, CE2_TYPE_F32, 0.1);
    Ce2Engine e7;
    ce2_engine_init(&e7, CE2_TYPE_F32, 4);
    double v = ce2_type_round_for(0.1, CE2_TYPE_F32);
    check("f32 0.1 精确搜索命中", ce2_engine_first(&e7, m, CE2_EXACT, v, 0) == 1, "");

    /* 9) i8 用 FF 搜 -1 */
    ce2_engine_write(m, 0x80C, CE2_TYPE_I8, -1);
    Ce2Engine e8;
    ce2_engine_init(&e8, CE2_TYPE_I8, 1);
    int64_t n8 = ce2_engine_first(&e8, m, CE2_EXACT, -1, 0);
    snprintf(d, sizeof d, "n=%" PRId64, n8);
    check("i8 的 -1（0xFF）可搜到", n8 >= 1 && has_addr(&e8, 0x80C), d);

    /* ===== 追加的边界用例 ===== */

    /* 10) i16 边界：-32768 / 32767 允许，32768 被拒 */
    snprintf(d, sizeof d, "raw=%" PRIX64, ce2_mem_read_raw(m, 0x820, 2));
    check("i16 写 -32768 允许",
          ce2_engine_write(m, 0x820, CE2_TYPE_I16, -32768) && ce2_mem_read_raw(m, 0x820, 2) == 0x8000ULL, d);
    snprintf(d, sizeof d, "raw=%" PRIX64, ce2_mem_read_raw(m, 0x822, 2));
    check("i16 写 32767 允许",
          ce2_engine_write(m, 0x822, CE2_TYPE_I16, 32767) && ce2_mem_read_raw(m, 0x822, 2) == 0x7FFFULL, d);
    ce2_mem_write_raw(m, 0x824, 2, 0);
    snprintf(d, sizeof d, "raw=%" PRIX64, ce2_mem_read_raw(m, 0x824, 2));
    check("i16 写 32768 被拒且不落内存",
          !ce2_engine_write(m, 0x824, CE2_TYPE_I16, 32768) && ce2_mem_read_raw(m, 0x824, 2) == 0, d);
    Ce2Engine eI16;
    ce2_engine_init(&eI16, CE2_TYPE_I16, 2);
    int64_t nI16 = ce2_engine_first(&eI16, m, CE2_EXACT, -32768, 0);
    snprintf(d, sizeof d, "n=%" PRId64, nI16);
    check("i16 的 -32768 能被精确搜到", nI16 >= 1 && has_addr(&eI16, 0x820), d);

    /* 11) align=2 的 i32 扫描：只扫 2 字节对齐地址 */
    Ce2Mem *m2 = ce2_mem_alloc(0x2000, 0x400);               /* 1024 字节，全 0 */
    if (!m2) { printf("OOM\n"); return 2; }
    ce2_mem_write_raw(m2, 0x100, 4, 12345);                  /* 偶地址放一个 12345 */
    ce2_mem_write_raw(m2, 0x201, 4, 12345);                  /* 奇地址再放一个 */
    Ce2Engine eA;
    ce2_engine_init(&eA, CE2_TYPE_I32, 2);
    int64_t nA = ce2_engine_first(&eA, m2, CE2_EXACT, 12345, 0);
    int allEven = 1;
    for (size_t i = 0; i < ce2_engine_count(&eA); i++)
        if ((ce2_engine_addr_at(&eA, i) & 1) != 0) allEven = 0;
    snprintf(d, sizeof d, "n=%" PRId64, nA);
    check("align=2 只命中偶地址的 12345", nA == 1 && ce2_engine_addr_at(&eA, 0) == 0x100 && allEven, d);

    Ce2Engine eA2;
    ce2_engine_init(&eA2, CE2_TYPE_I32, 2);
    int64_t nA2 = ce2_engine_first(&eA2, m2, CE2_UNKNOWN, 0, 0);
    int allEven2 = 1;
    for (size_t i = 0; i < ce2_engine_count(&eA2); i++)
        if ((ce2_engine_addr_at(&eA2, i) & 1) != 0) allEven2 = 0;
    snprintf(d, sizeof d, "n=%" PRId64, nA2);
    check("align=2 的 UNKNOWN 槽位数 = (size-4)/2+1 且全偶",
          nA2 == (0x400 - 4) / 2 + 1 && allEven2, d);

    /* 12) BETWEEN 反向区间（v1 > v2）：命中 0 个，不崩 */
    Ce2Engine eB;
    ce2_engine_init(&eB, CE2_TYPE_I32, 4);
    int64_t nB = ce2_engine_first(&eB, m, CE2_BETWEEN, 130, 100);
    snprintf(d, sizeof d, "n=%" PRId64, nB);
    check("BETWEEN 反向区间 130..100 命中 0 个", nB == 0 && ce2_engine_count(&eB) == 0, d);

    /* 13) f64 精确搜索：写 0.1 搜 0.1 NTB 命中 */
    snprintf(d, sizeof d, "raw=%" PRIX64, ce2_mem_read_raw(m, 0x810, 8));
    check("f64 写 0.1 允许", ce2_engine_write(m, 0x810, CE2_TYPE_F64, 0.1), d);
    Ce2Engine eF64;
    ce2_engine_init(&eF64, CE2_TYPE_F64, 8);
    double dv = ce2_type_round_for(0.1, CE2_TYPE_F64);
    int64_t nF64 = ce2_engine_first(&eF64, m, CE2_EXACT, dv, 0);
    snprintf(d, sizeof d, "n=%" PRId64, nF64);
    check("f64 0.1 精确搜索命中", nF64 == 1 && ce2_engine_addr_at(&eF64, 0) == 0x810, d);

    /* 14) 字节序列带 ?? 通配（64 ?? 00 00） */
    ce2_mem_write_raw(m, 0x840, 4, 0x00007764ULL);           /* 64 77 00 00 */
    const uint8_t pat2[4] = { 0x64, 0x00, 0x00, 0x00 };
    const uint8_t maskWild[4] = { 1, 0, 1, 1 };              /* 第二个字节通配 */
    Ce2Engine eW;
    ce2_engine_init(&eW, CE2_TYPE_I32, 1);
    int64_t nW = ce2_engine_first_bytes(&eW, m, pat2, maskWild, 4);
    snprintf(d, sizeof d, "n=%" PRId64, nW);
    check("字节序列通配 64 ?? 00 00 命中 0x840", nW >= 1 && has_addr(&eW, 0x840), d);

    const uint8_t maskFull[4] = { 1, 1, 1, 1 };              /* 全掩码：第二个字节必须是 00 */
    Ce2Engine eW2;
    ce2_engine_init(&eW2, CE2_TYPE_I32, 1);
    int64_t nW2 = ce2_engine_first_bytes(&eW2, m, pat2, maskFull, 4);
    snprintf(d, sizeof d, "n=%" PRId64, nW2);
    check("全掩码 64 00 00 00 不命中 0x840（该处第二字节是 0x77）", !has_addr(&eW2, 0x840), d);

    /* ============================================================ *
     * 第二部分：C 侧边界 / int64 偏移 / 分块重叠 / NaN / 容差
     * ============================================================ */

    /* --- 内存原语：小端 + inRange（int64 不溢出） --- */
    ce2_mem_write_raw(m, 0x10, 4, 0x11223344ULL);
    check("readRaw 小端解码：11 22 33 44 → 字节 44 33 22 11",
          m->data[0x10] == 0x44 && m->data[0x11] == 0x33 && m->data[0x12] == 0x22 && m->data[0x13] == 0x11 &&
          ce2_mem_read_raw(m, 0x10, 4) == 0x11223344ULL, "");
    check("inRange：off=0 是界内、off=-1 是界外、off=len-size 是界内、off=len-size+1 是界外、size=0 是界外",
          ce2_mem_in_range(m, 0, 4) == 1 &&
          ce2_mem_in_range(m, -1, 4) == 0 &&
          ce2_mem_in_range(m, 4096 - 4, 4) == 1 &&
          ce2_mem_in_range(m, 4096 - 3, 4) == 0 &&
          ce2_mem_in_range(m, 0, 0) == 0 &&
          ce2_mem_in_range(m, 0, 4097) == 0, "");
    check("inRange：INT64_MAX 附近的偏移不溢出（int64 加法）",
          ce2_mem_in_range(m, INT64_MAX - 2, 8) == 0 &&
          ce2_mem_in_range(m, INT64_MAX, 1) == 0 &&
          ce2_mem_in_range(m, INT64_MAX, 8) == 0 &&
          ce2_mem_in_range(m, 1, INT64_MAX) == 0, "");
    check("write 越界被拒且不落内存",
          !ce2_engine_write(m, 4096 - 2, CE2_TYPE_F64, 1.0) &&
          !ce2_engine_write(m, -4, CE2_TYPE_I32, 1) &&
          ce2_mem_read_raw(m, 4096 - 2, 2) == 0 && ce2_mem_read_raw(m, 0, 4) == 0, "");

    /* --- 对齐参数：align < 1 按 1 处理（Math.max(1, align)） --- */
    {
        Ce2Engine ea;
        ce2_engine_init(&ea, CE2_TYPE_I8, 0);
        check("Engine(align=0) 归一化为 align=1", ea.align == 1, "");
        ce2_engine_dispose(&ea);
    }

    /* --- 空候选不许压栈（保留上一层有效撤销） --- */
    {
        Ce2Mem *md = ce2_mem_alloc(0x3000, 256);
        if (!md) { printf("OOM\n"); return 2; }
        ce2_mem_write_raw(md, 0x10, 4, 100);
        ce2_mem_write_raw(md, 0x20, 4, 100);

        Ce2Engine eu;
        ce2_engine_init(&eu, CE2_TYPE_I32, 4);
        int64_t a0 = ce2_engine_first(&eu, md, CE2_EXACT, 100, 0);        /* {0x10,0x20}，首次无撤销 */
        int64_t a1 = ce2_engine_next(&eu, md, CE2_SAME, 0);               /* undo ← {0x10,0x20} */
        ce2_mem_write_raw(md, 0x20, 4, 7);
        int64_t a2 = ce2_engine_next(&eu, md, CE2_SAME, 0);               /* {0x10}，undo ← {0x10,0x20} */
        int64_t a3 = ce2_engine_first(&eu, md, CE2_EXACT, 999, 0);        /* 0 个，undo ← {0x10} */
        int64_t a4 = ce2_engine_first(&eu, md, CE2_EXACT, 7, 0);          /* {0x20}，此前候选为空 → 不压栈 */
        int undo_ok_after_empty = (ce2_engine_count(&eu) == 1 && ce2_engine_addr_at(&eu, 0) == 0x20 &&
                                   eu.has_undo == 1 && eu.u_n == 1 && eu.u_offs[0] == 0x10);
        ce2_engine_undo(&eu);
        int undone_ok = (ce2_engine_count(&eu) == 1 && ce2_engine_addr_at(&eu, 0) == 0x10 && eu.has_undo == 0);
        ce2_engine_undo(&eu);                                             /* 再撤销 → no-op */
        snprintf(d, sizeof d, "a0=%" PRId64 " a1=%" PRId64 " a2=%" PRId64 " a3=%" PRId64 " a4=%" PRId64
                               " undo=%zu", a0, a1, a2, a3, a4, ce2_engine_count(&eu));
        check("空候选不压栈：撤销仍回到 {0x10}，再撤销是 no-op",
              a0 == 2 && a1 == 2 && a2 == 1 && a3 == 0 && a4 == 1 && undo_ok_after_empty &&
              undone_ok && ce2_engine_count(&eu) == 1, d);
        ce2_engine_dispose(&eu);
        ce2_mem_free(md);
    }

    /* --- next() 对越界候选的保护（视图缩小，等价于区间被取消映射） --- */
    {
        Ce2Mem *ms = ce2_mem_alloc(0x4000, 4096);
        if (!ms) { printf("OOM\n"); return 2; }
        Ce2Engine en;
        ce2_engine_init(&en, CE2_TYPE_I32, 4);
        int64_t s0 = ce2_engine_first(&en, ms, CE2_UNKNOWN, 0, 0);        /* 1024 个槽位 */
        ms->len = 100;                                                    /* 视图缩到 100 字节 */
        int64_t s1 = ce2_engine_next(&en, ms, CE2_SAME, 0);               /* 只剩 off+4<=100 → 25 个 */
        ms->len = 4096;                                                   /* 还原 */
        snprintf(d, sizeof d, "s0=%" PRId64 " s1=%" PRId64, s0, s1);
        check("next() 跳过越界候选（视图 100 字节时只剩 25 个槽位）",
              s0 == 1024 && s1 == (100 - 4) / 4 + 1 && ce2_engine_addr_at(&en, 24) == 96, d);
        ce2_engine_dispose(&en);
        ce2_mem_free(ms);
    }

    /* --- 浮点 NaN 语义：NaN 之间视为「没变」 --- */
    {
        Ce2Mem *mn = ce2_mem_alloc(0x5000, 16);
        if (!mn) { printf("OOM\n"); return 2; }
        const uint32_t NaN_BITS = 0x7FC00000u;                            /* quiet NaN */
        ce2_mem_write_raw(mn, 0, 4, NaN_BITS);                            /* slot0 = NaN */
        ce2_engine_write(mn, 4, CE2_TYPE_F32, 1.0);                       /* slot1 = 1.0 */
        ce2_mem_write_raw(mn, 8, 4, NaN_BITS);                            /* slot2 = NaN */
        ce2_engine_write(mn, 12, CE2_TYPE_F32, 2.0);                      /* slot3 = 2.0 */

        Ce2Engine ef;
        ce2_engine_init(&ef, CE2_TYPE_F32, 4);
        int64_t f0 = ce2_engine_first(&ef, mn, CE2_UNKNOWN, 0, 0);        /* 4 个槽位 */
        int64_t f1 = ce2_engine_next(&ef, mn, CE2_SAME, 0);               /* NaN==NaN 视为没变 → 4 */
        check("NaN 与 NaN 在 SAME 下视为没变（4 个槽位全留）", f0 == 4 && f1 == 4, "");

        ce2_engine_write(mn, 0, CE2_TYPE_F32, 1.0);                       /* slot0: NaN → 1.0 */
        int64_t f2 = ce2_engine_next(&ef, mn, CE2_CHANGED, 0);            /* 只有 slot0 变 */
        snprintf(d, sizeof d, "f2=%" PRId64, f2);
        check("NaN → 数值 记作 CHANGED（只有 slot0 命中）",
              f2 == 1 && ce2_engine_addr_at(&ef, 0) == 0, d);
        int64_t f3 = ce2_engine_next(&ef, mn, CE2_SAME, 0);               /* prev 已是 1.0，1.0==1.0 → 仍在 */
        snprintf(d, sizeof d, "f3=%" PRId64, f3);
        check("CHANGED 之后 prev 跟着更新（1.0 vs 1.0 → SAME 命中）",
              f3 == 1 && ce2_engine_addr_at(&ef, 0) == 0, d);
        int64_t f4 = ce2_engine_first(&ef, mn, CE2_EXACT, NAN, 0);
        check("浮点 EXACT 用 NaN 搜：内存里的 NaN 也不命中（match 对 NaN 一律 false）", f4 == 0, "");
        ce2_engine_dispose(&ef);
        ce2_mem_free(mn);
    }

    /* --- f64 不截成 float --- */
    {
        Ce2Mem *mf = ce2_mem_alloc(0x6000, 16);
        if (!mf) { printf("OOM\n"); return 2; }
        ce2_engine_write(mf, 0, CE2_TYPE_F64, 1.0000000001);
        Ce2Engine eg;
        ce2_engine_init(&eg, CE2_TYPE_F64, 8);
        int64_t g0 = ce2_engine_first(&eg, mf, CE2_EXACT, 1.0000000001, 0);
        ce2_engine_write(mf, 0, CE2_TYPE_F64, 1.0000000002);
        int64_t g1 = ce2_engine_next(&eg, mf, CE2_SAME, 0);
        snprintf(d, sizeof d, "g0=%" PRId64 " g1=%" PRId64, g0, g1);
        check("f64 保持 double 精度：1.0000000001 与 1.0000000002 不算 SAME",
              g0 == 1 && g1 == 0, d);
        ce2_engine_dispose(&eg);
        ce2_mem_free(mf);
    }

    /* --- f32 的 INC_BY / DEC_BY 用相对容差 max(1e-6, |a|*1e-6) --- */
    {
        Ce2Mem *mr = ce2_mem_alloc(0x7000, 8);
        if (!mr) { printf("OOM\n"); return 2; }
        Ce2Engine er;
        ce2_engine_init(&er, CE2_TYPE_F32, 4);

        ce2_engine_write(mr, 0, CE2_TYPE_F32, 0.1f);
        int64_t r0 = ce2_engine_first(&er, mr, CE2_EXACT, 0.1f, 0);
        /* 1000000.125f - 0.1f - 1000000.0 ≈ 0.025：固定 1e-6 容差会漏，相对容差 1.0 能吸收 */
        ce2_engine_write(mr, 0, CE2_TYPE_F32, 1000000.125f);
        int64_t r1 = ce2_engine_next(&er, mr, CE2_INC_BY, 1000000.0);
        snprintf(d, sizeof d, "r0=%" PRId64 " r1=%" PRId64, r0, r1);
        check("f32 INC_BY 相对容差（+1000000.0，float 舍入 0.025 被 1.0 的容差吸收）",
              r0 == 1 && r1 == 1, d);

        ce2_engine_write(mr, 0, CE2_TYPE_F32, 0.1f);                      /* 1000000.125 → 0.1 */
        int64_t r2 = ce2_engine_next(&er, mr, CE2_DEC_BY, 1000000.0);
        snprintf(d, sizeof d, "r2=%" PRId64, r2);
        check("f32 DEC_BY 相对容差（-1000000.0）", r2 == 1, d);

        ce2_engine_write(mr, 0, CE2_TYPE_F32, 2.0f);                      /* 0.1 → 2.0，差 1.9 */
        int64_t r3 = ce2_engine_next(&er, mr, CE2_INC_BY, 1.0);
        snprintf(d, sizeof d, "r3=%" PRId64, r3);
        check("f32 INC_BY 超出容差被拒（+1.0 但实际 +1.9）", r3 == 0, d);
        ce2_engine_dispose(&er);
        ce2_mem_free(mr);
    }

    /* --- 整数类型搜索：输入 NaN / 小数 → 不命中 --- */
    {
        Ce2Mem *mi = ce2_mem_alloc(0x8000, 64);                           /* 全 0，另有 1 个 5 */
        if (!mi) { printf("OOM\n"); return 2; }
        ce2_mem_write_raw(mi, 0, 4, 5);
        Ce2Engine ez;
        ce2_engine_init(&ez, CE2_TYPE_I32, 4);
        int64_t z0 = ce2_engine_first(&ez, mi, CE2_EXACT, NAN, 0);         /* 不能 (long)NaN→0 命中 15 个 */
        int64_t z1 = ce2_engine_first(&ez, mi, CE2_EXACT, 5.5, 0);
        int64_t z2 = ce2_engine_first(&ez, mi, CE2_GT, 4.5, 0);
        int64_t z3 = ce2_engine_first(&ez, mi, CE2_LT, NAN, 0);
        int64_t z4 = ce2_engine_first(&ez, mi, CE2_BETWEEN, 0.5, 10.5);
        check("整数上界拒绝小数和无穷",
              ce2_engine_first(&ez, mi, CE2_BETWEEN, 0, 100.5) == 0 &&
              ce2_engine_first(&ez, mi, CE2_BETWEEN, 0, INFINITY) == 0, "");
        snprintf(d, sizeof d, "z0=%" PRId64 " z1=%" PRId64 " z2=%" PRId64 " z3=%" PRId64 " z4=%" PRId64,
                 z0, z1, z2, z3, z4);
        check("整数 EXACT/GT/LT/BETWEEN 收到 NaN 或小数 → 0 命中（NaN 不会变 0 去误命中）",
              z0 == 0 && z1 == 0 && z2 == 0 && z3 == 0 && z4 == 0, d);
        /* 对照：整数 EXACT 5 确实命中 1 个，说明引擎本身是活的 */
        check("对照：整数 EXACT 5 命中 1 个", ce2_engine_first(&ez, mi, CE2_EXACT, 5, 0) == 1, "");
        /* GT 用 1e30（(long) 饱和到 INT64_MAX，与 Java 一致）→ 没有任何 i32 能大于 */
        int64_t z5 = ce2_engine_first(&ez, mi, CE2_GT, 1e30, 0);
        int64_t z6 = ce2_engine_first(&ez, mi, CE2_LT, -1e30, 0);
        snprintf(d, sizeof d, "z5=%" PRId64 " z6=%" PRId64, z5, z6);
        check("GT 1e30 / LT -1e30 与 Java 的 (long) 饱和一致 → 0 命中", z5 == 0 && z6 == 0, d);
        ce2_engine_dispose(&ez);
        ce2_mem_free(mi);
    }

    /* --- write 的拒绝路径 --- */
    {
        Ce2Mem *mw = ce2_mem_alloc(0x9000, 32);
        if (!mw) { printf("OOM\n"); return 2; }
        check("write f32：1e39 溢出被拒、NaN 被拒、Inf 被拒，且内存不动",
              !ce2_engine_write(mw, 0, CE2_TYPE_F32, 1e39) &&
              !ce2_engine_write(mw, 0, CE2_TYPE_F32, NAN) &&
              !ce2_engine_write(mw, 0, CE2_TYPE_F32, INFINITY) &&
              ce2_mem_read_raw(mw, 0, 4) == 0, "");
        check("write f64：Infinity / NaN 被拒，1e300 允许",
              !ce2_engine_write(mw, 8, CE2_TYPE_F64, INFINITY) &&
              !ce2_engine_write(mw, 8, CE2_TYPE_F64, NAN) &&
              ce2_mem_read_raw(mw, 8, 8) == 0 &&
              ce2_engine_write(mw, 8, CE2_TYPE_F64, 1e300) &&
              ce2_engine_write(mw, 8, CE2_TYPE_F64, 0.0), "");
        check("write 整数：i64 1e30 / -1e30 被拒（不饱和成 MAX 蒙混）、i32 NaN 被拒",
              !ce2_engine_write(mw, 16, CE2_TYPE_I64, 1e30) &&
              !ce2_engine_write(mw, 16, CE2_TYPE_I64, -1e30) &&
              !ce2_engine_write(mw, 16, CE2_TYPE_I64, INFINITY) &&
              !ce2_engine_write(mw, 16, CE2_TYPE_I64, NAN) &&
              !ce2_engine_write(mw, 16, CE2_TYPE_I32, NAN) &&
              ce2_mem_read_raw(mw, 16, 8) == 0, "");
        uint64_t before_max = ce2_mem_read_raw(mw, 16, 8);
        int ok_max = !ce2_engine_write(mw, 16, CE2_TYPE_I64, 0x1p63) &&
                     ce2_mem_read_raw(mw, 16, 8) == before_max;
        int ok_min = ce2_engine_write(mw, 16, CE2_TYPE_I64, -9223372036854775808.0) &&
                     ce2_mem_read_raw(mw, 16, 8) == 0x8000000000000000ULL;
        check("write i64：拒绝 +2^63 且保留原值，接受 -2^63",
              ok_max && ok_min, "");
        check("write 小数到 i64 / i8 被拒",
              !ce2_engine_write(mw, 16, CE2_TYPE_I64, 1.5) &&
              !ce2_engine_write(mw, 24, CE2_TYPE_I8, -1.5) &&
              ce2_engine_write(mw, 24, CE2_TYPE_I8, -1) &&
              ce2_mem_read_raw(mw, 24, 1) == 0xFF, "");
        ce2_mem_free(mw);
    }

    /* --- 字节序列的其它边界 --- */
    {
        Ce2Mem *mb = ce2_mem_alloc(0xA000, 16);
        if (!mb) { printf("OOM\n"); return 2; }
        static const uint8_t patb[4] = { 1, 2, 3, 4 };
        static const uint8_t mask0[4] = { 0, 0, 0, 0 };
        Ce2Engine eb;
        ce2_engine_init(&eb, CE2_TYPE_I8, 1);
        int64_t b0 = ce2_engine_first_bytes(&eb, mb, patb, mask0, 4);     /* 全通配 → len-4+1 */
        check("字节序列 mask 全 0 → 命中 len-pat_len+1 个偏移（且 prev 存 0）",
              b0 == 16 - 4 + 1 && ce2_engine_count(&eb) == (size_t)b0 &&
              ce2_engine_raw_at(&eb, 0) == 0, "");
        int64_t b1 = ce2_engine_first_bytes(&eb, mb, patb, mask0, 17);    /* 模式比内存长 → 0 */
        check("字节序列 pat_len > len → 0 命中", b1 == 0, "");
        static const uint8_t mask1[4] = { 1, 1, 1, 1 };
        int64_t b2 = ce2_engine_first_bytes(&eb, mb, patb, mask1, 0);     /* pat_len=0：与 Java 一致命中 len+1 */
        snprintf(d, sizeof d, "b2=%" PRId64, b2);
        check("字节序列 pat_len=0 与 Java 一致：命中 len+1 个偏移", b2 == 16 + 1, d);
        int64_t b3 = ce2_engine_first_bytes(&eb, mb, patb, mask1, -1);    /* 负数长度 → 参数错误 */
        check("字节序列 pat_len<0 返回 -1（不崩）", b3 == -1, "");
        ce2_engine_dispose(&eb);
        ce2_mem_free(mb);
    }

    /* --- 分块 + 块间重叠：跨 2MB 块边界的元素/字节序列不能漏 --- */
    {
        const int64_t SZ = 3 * 1024 * 1024;                               /* 3MB，跨过一个 2MB 块边界 */
        const int64_t B = CE2_CHUNK_DEFAULT;                              /* 2MB */
        Ce2Mem *mc = ce2_mem_alloc(0xB000, SZ);
        if (!mc) { printf("OOM\n"); return 2; }

        /* i64（align=4）放在 2MB-4：元素 [2MB-4, 2MB+4) 正好骑在块边界上 */
        ce2_mem_write_raw(mc, B - 4, 8, 1000000007ULL);
        Ce2Engine ec;
        ce2_engine_init(&ec, CE2_TYPE_I64, 4);
        int64_t c0 = ce2_engine_first(&ec, mc, CE2_EXACT, 1000000007.0, 0);
        snprintf(d, sizeof d, "c0=%" PRId64, c0);
        check("分块重叠：i64 值骑在 2MB 块边界上仍被命中",
              c0 == 1 && ce2_engine_addr_at(&ec, 0) == B - 4, d);
        ce2_engine_dispose(&ec);

        /* 字节序列放在 2MB-2 跨边界 */
        ce2_mem_write_raw(mc, B - 2, 4, 0xDDCCBBAAULL);                   /* AA BB CC DD */
        static const uint8_t patc[4] = { 0xAA, 0xBB, 0xCC, 0xDD };
        static const uint8_t maskc[4] = { 1, 1, 1, 1 };
        Ce2Engine ec2;
        ce2_engine_init(&ec2, CE2_TYPE_I32, 1);
        int64_t c1 = ce2_engine_first_bytes(&ec2, mc, patc, maskc, 4);
        snprintf(d, sizeof d, "c1=%" PRId64, c1);
        check("分块重叠：字节序列跨 2MB 块边界仍被命中",
              c1 == 1 && ce2_engine_addr_at(&ec2, 0) == B - 2, d);
        ce2_engine_dispose(&ec2);

        /* UNKNOWN 全量：槽位数公式 + 严格递增（块边界无重复、无遗漏） */
        Ce2Engine ec3;
        ce2_engine_init(&ec3, CE2_TYPE_I32, 4);
        int64_t c2 = ce2_engine_first(&ec3, mc, CE2_UNKNOWN, 0, 0);
        int mono = 1;
        for (size_t i = 1; i < ce2_engine_count(&ec3); i++)
            if (ce2_engine_addr_at(&ec3, i) != ce2_engine_addr_at(&ec3, i - 1) + 4) mono = 0;
        snprintf(d, sizeof d, "c2=%" PRId64, c2);
        check("分块 UNKNOWN：槽位数 = (3MB-4)/4+1，偏移严格 +4 递增（块边界不重不漏）",
              c2 == (SZ - 4) / 4 + 1 && mono &&
              ce2_engine_addr_at(&ec3, 0) == 0 &&
              ce2_engine_addr_at(&ec3, ce2_engine_count(&ec3) - 1) == SZ - 4, d);
        ce2_engine_dispose(&ec3);
        ce2_mem_free(mc);
    }

    /* --- 64 位地址：base + off 不截断；i64 极值可搜 --- */
    {
        Ce2Mem *ma = ce2_mem_alloc(0x7F0012340000ULL, 64);                /* base 超过 32 位 */
        if (!ma) { printf("OOM\n"); return 2; }
        ce2_engine_write(ma, 0x20, CE2_TYPE_I64, -9223372036854775808.0); /* INT64_MIN */
        Ce2Engine ei;
        ce2_engine_init(&ei, CE2_TYPE_I64, 8);
        int64_t i0 = ce2_engine_first(&ei, ma, CE2_EXACT, (double)INT64_MIN, 0);
        uint64_t abs = ce2_engine_abs_at(&ei, ma, 0);
        snprintf(d, sizeof d, "i0=%" PRId64 " abs=0x%" PRIX64, i0, abs);
        check("i64 INT64_MIN 可精确搜到；base+off 是 64 位不截断",
              i0 == 1 && ce2_engine_addr_at(&ei, 0) == 0x20 &&
              abs == 0x7F0012340000ULL + 0x20ULL, d);
        ce2_engine_dispose(&ei);
        ce2_mem_free(ma);
    }

#ifdef CE2_TEST_BIG
#ifndef CE2_NO_BIG
    /* --- >4GB 偏移：真的映射 4GiB+64KiB 匿名段，把值放在 4GiB+0x100 --- */
    {
        const int64_t BLEN = (int64_t)4 * 1024 * 1024 * 1024 + 65536;
        void *p = mmap(NULL, (size_t)BLEN, PROT_READ | PROT_WRITE,
                       MAP_PRIVATE | MAP_ANONYMOUS | MAP_NORESERVE, -1, 0);
        if (p == MAP_FAILED) {
            check(">4GB 偏移扫描", 0, "mmap 4GiB+ 失败，跳过");
        } else {
            const uint64_t BASE = 0x7F0000000000ULL;
            const int64_t OFF_BIG = (int64_t)4 * 1024 * 1024 * 1024 + 0x100;   /* 超出 32 位 */
            Ce2Mem mv;
            ce2_mem_view(&mv, BASE, (uint8_t *)p, BLEN);
            ce2_mem_write_raw(&mv, OFF_BIG, 4, 0x1337C0DEu);

            Ce2Engine eb2;
            ce2_engine_init(&eb2, CE2_TYPE_I32, 4);
            int64_t n = ce2_engine_first(&eb2, &mv, CE2_EXACT, (double)0x1337C0DE, 0);
            snprintf(d, sizeof d, "n=%" PRId64 " off=%" PRId64 " abs=0x%" PRIX64,
                     n, n > 0 ? ce2_engine_addr_at(&eb2, 0) : -1,
                     n > 0 ? ce2_engine_abs_at(&eb2, &mv, 0) : 0);
            check(">4GB 偏移：i32 EXACT 命中位于 4GiB+0x100 的值，偏移不被截成 32 位",
                  n == 1 && ce2_engine_addr_at(&eb2, 0) == OFF_BIG &&
                  ce2_engine_abs_at(&eb2, &mv, 0) == BASE + (uint64_t)OFF_BIG, d);
            ce2_engine_dispose(&eb2);
            munmap(p, (size_t)BLEN);
        }
    }
#endif
#endif

    /* --- XOR 加密扫描引擎直接自测 --- */
    {
        Ce2Mem *mx = ce2_mem_alloc(0xC000, 64);
        if (!mx) { printf("OOM\n"); return 2; }
        const uint32_t K = 0x5A5A1234u;
        ce2_mem_write_raw(mx, 0x10, 4, (uint32_t)100 ^ K);
        ce2_mem_write_raw(mx, 0x20, 4, (uint32_t)100 ^ K); /* 静态副本 */
        Ce2Engine ex;
        ce2_engine_init(&ex, CE2_TYPE_I32, 4);
        check("ce2_type_mask 返回各类型精确位宽掩码",
              ce2_type_mask(CE2_TYPE_I8) == 0xFFULL &&
              ce2_type_mask(CE2_TYPE_I16) == 0xFFFFULL &&
              ce2_type_mask(CE2_TYPE_I32) == 0xFFFFFFFFULL &&
              ce2_type_mask(CE2_TYPE_I64) == UINT64_MAX, "");
        int64_t x0 = ce2_engine_first_long(&ex, mx, CE2_XOR_EXACT, 100, 0);
        ce2_mem_write_raw(mx, 0x10, 4, (uint32_t)85 ^ K);
        int64_t x1 = ce2_engine_next_xor(&ex, mx, (uint64_t)(100 ^ 85));
        uint64_t rec_k = (ce2_engine_raw_at(&ex, 0) ^ 85ULL) & ce2_type_mask(CE2_TYPE_I32);
        check("XOR 引擎收敛到真实密文地址并准确反推密钥",
              x0 == 16 && x1 == 1 && ce2_engine_addr_at(&ex, 0) == 0x10 && rec_k == K, "");
        check("ce2_engine_next/next_long 拒绝 CE2_XOR_EXACT 并保留候选",
              ce2_engine_next(&ex, mx, CE2_XOR_EXACT, 85.0) == -1 &&
              ce2_engine_next_long(&ex, mx, CE2_XOR_EXACT, 85) == -1 &&
              ce2_engine_count(&ex) == 1, "");
        ce2_engine_dispose(&ex);

        Ce2Engine ex8;
        ce2_engine_init(&ex8, CE2_TYPE_I8, 1);
        check("XOR 首次扫描拒绝越界明文（i8: 128/-129）",
              ce2_engine_first_long(&ex8, mx, CE2_XOR_EXACT, 128, 0) == -1 &&
              ce2_engine_first_long(&ex8, mx, CE2_XOR_EXACT, -129, 0) == -1, "");
        ce2_engine_dispose(&ex8);

        Ce2Engine exf;
        ce2_engine_init(&exf, CE2_TYPE_F32, 4);
        check("XOR 引擎拒绝浮点类型",
              ce2_engine_first(&exf, mx, CE2_XOR_EXACT, 100.0, 0) == -1 &&
              ce2_engine_next_xor(&exf, mx, 1) == -1, "");
        ce2_engine_dispose(&exf);

        /* next_between：浮点近似与整数区间 */
        ce2_engine_write(mx, 0x00, CE2_TYPE_F32, 12.28);
        ce2_engine_write(mx, 0x04, CE2_TYPE_F32, 12.90);
        Ce2Engine enb;
        ce2_engine_init(&enb, CE2_TYPE_F32, 4);
        ce2_engine_first(&enb, mx, CE2_UNKNOWN, 0, 0);
        check("ce2_engine_next_between 拒绝 NaN 并精确筛选 f32 [12.25, 12.35]",
              ce2_engine_next_between(&enb, mx, NAN, 13.0) == -1 &&
              ce2_engine_next_between(&enb, mx, 12.25, 12.35) == 1 &&
              ce2_engine_addr_at(&enb, 0) == 0x00, "");
        ce2_engine_dispose(&enb);

        ce2_mem_free(mx);
    }

    ce2_engine_dispose(&e);
    ce2_engine_dispose(&e2);
    ce2_engine_dispose(&e3);
    ce2_engine_dispose(&e4);
    ce2_engine_dispose(&e5);
    ce2_engine_dispose(&e6);
    ce2_engine_dispose(&e7);
    ce2_engine_dispose(&e8);
    ce2_engine_dispose(&eI16);
    ce2_engine_dispose(&eA);
    ce2_engine_dispose(&eA2);
    ce2_engine_dispose(&eB);
    ce2_engine_dispose(&eF64);
    ce2_engine_dispose(&eW);
    ce2_engine_dispose(&eW2);
    ce2_mem_free(m2);
    ce2_mem_free(m);

    printf("\ncore-c 自测：%d 通过 / %d 失败\n", pass, fail);
    return fail > 0 ? 1 : 0;
}
