/*
 * ce2apk_core.h —— 扫描引擎核心（纯 C11，无平台依赖，不依赖 JNI / Android）
 *
 * 语义基准（不要改）：
 *   core/src/com/ce2apk/core/Memory.java
 *   core/src/com/ce2apk/core/Types.java
 *   core/src/com/ce2apk/core/Engine.java
 *   core/src/com/ce2apk/core/SelfTest.java   ← 28 条断言，test_core.c 照搬
 * 逐条对照表见 core/c/README.md。
 *
 * 设计要点：
 *   - 地址/偏移/长度一律 int64_t / uint64_t（**禁止** uint32_t 存地址或偏移）。
 *   - Memory 就是 uint8_t* + len，外加 base 供 base+off 换算；
 *     JNI 层可以把 data 直接指向 /proc/self/maps 里找到的匿名段，PC 自测用 ce2_mem_alloc。
 *   - 小端解码；整数按有符号比较；浮点 f32/double 各按自己精度。
 *   - 首次扫描按 2MB 分块，块间重叠 (elem_size-1) 字节，跨块元素不会漏。
 */
#ifndef CE2APK_CORE_H
#define CE2APK_CORE_H

#include <stdint.h>
#include <stddef.h>

#ifdef __cplusplus
extern "C" {
#endif

/* ------------------------------------------------------------------ *
 * 类型（与 Types.java 同号）
 * ------------------------------------------------------------------ */
#define CE2_TYPE_I8  0
#define CE2_TYPE_I16 1
#define CE2_TYPE_I32 2
#define CE2_TYPE_I64 3
#define CE2_TYPE_F32 4
#define CE2_TYPE_F64 5
#define CE2_TYPE_ALL 6

/* ------------------------------------------------------------------ *
 * 扫描模式（与 Engine.java 同号）
 *   Java: EXACT=0, GT=1, LT=2, BETWEEN=3, UNKNOWN=4,
 *         CHANGED=5, SAME=6, UP=7, DOWN=8, INC_BY=9, DEC_BY=10
 *   （注意：不是从 1 开始的连续编号；以 Java 源码为准）
 * ------------------------------------------------------------------ */
#define CE2_EXACT   0
#define CE2_GT      1
#define CE2_LT      2
#define CE2_BETWEEN 3
#define CE2_UNKNOWN 4
#define CE2_CHANGED 5
#define CE2_SAME    6
#define CE2_UP      7
#define CE2_DOWN    8
#define CE2_INC_BY    9
#define CE2_DEC_BY    10
#define CE2_XOR_EXACT 11

/* 首次扫描分块大小（字节）；块末尾再读 (elem_size-1) 字节的重叠区 */
#define CE2_CHUNK_DEFAULT ((int64_t)(2 * 1024 * 1024))

/* ================================================================== *
 * Memory —— 一段线性内存视图
 * ================================================================== */
typedef struct {
    uint64_t base;   /* 段基址（只用于 base+off 换算真实地址；扫描内部只用偏移） */
    uint8_t *data;   /* 数据指针；JNI 里可指向匿名段，PC 自测是 malloc 的缓冲 */
    int64_t  len;    /* 字节数 */
    int      owns;   /* 1 = data 由 ce2_mem_alloc 分配，ce2_mem_free 释放 */
} Ce2Mem;

/* 分配 base/size 的零填充内存；size < 0 或 OOM 返回 NULL。用完 ce2_mem_free。 */
Ce2Mem *ce2_mem_alloc(uint64_t base, int64_t size);

/* 释放 ce2_mem_alloc 返回的对象（含 data）；NULL 安全。栈上的视图不要传进来。 */
void ce2_mem_free(Ce2Mem *m);

/* 非拥有视图：直接把已有的 data/len 挂上来（JNI：/proc/self/maps 的匿名段）。 */
void ce2_mem_view(Ce2Mem *m, uint64_t base, uint8_t *data, int64_t len);

/* 越界判断：off >= 0 && size > 0 && off + size <= len，全程 int64 加法/比较，不溢出。 */
int ce2_mem_in_range(const Ce2Mem *m, int64_t off, int64_t size);

/* 小端读 size(1/2/4/8) 字节，返回无符号位模式；越界返回 0（Java 版会抛越界，C 侧保守返回 0）。 */
uint64_t ce2_mem_read_raw(const Ce2Mem *m, int64_t off, int size);

/* 小端写 size(1/2/4/8) 字节。 */
void ce2_mem_write_raw(Ce2Mem *m, int64_t off, int size, uint64_t raw);

/* ================================================================== *
 * Types —— 解码 / 范围 / 比较辅助（对应 Types.java）
 * ================================================================== */
int     ce2_type_size(int type);                       /* 1/2/4/8（未知类型按 8，同 Java default） */
uint64_t ce2_type_mask(int type);                      /* 类型位宽掩码：I8=0xFF, I16=0xFFFF, I32/F32=0xFFFFFFFF, I64/F64=UINT64_MAX */
int     ce2_type_is_float(int type);                   /* F32 / F64 */
int64_t ce2_type_signed(uint64_t raw, int type);       /* 有符号补码解码 */
double  ce2_type_as_double(uint64_t raw, int type);    /* F32→float→double，F64→double，整数→signed */
int64_t ce2_type_max(int type);
int64_t ce2_type_min(int type);
double  ce2_type_round_for(double v, int type);        /* F32 先收敛成 float 再比 */
int64_t ce2_jlong(double v);                           /* Java (long) 语义：NaN→0，超范围饱和 */

/* ================================================================== *
 * Engine —— 扫描引擎
 * ================================================================== */
typedef struct {
    int type, align, size;

    int64_t  *offs;   /* 候选偏移（int64_t，绝不是 uint32_t） */
    uint64_t *raws;   /* 上一次的原始位模式 */
    size_t    n, cap;

    int64_t  *u_offs; /* 撤销层（一层） */
    uint64_t *u_raws;
    size_t    u_n, u_cap;
    int       u_type, u_align;   /* 与 Java 的 undoType/undoAlign 对应（保留字段） */
    int       has_undo, undo_identical;
    int       dense_i32, u_dense_i32;

    int64_t   chunk;  /* 首次扫描分块大小，<=0 时用 CE2_CHUNK_DEFAULT */
} Ce2Engine;

void     ce2_engine_init(Ce2Engine *e, int type, int align);   /* align < 1 按 1 处理 */
void     ce2_engine_dispose(Ce2Engine *e);
size_t   ce2_engine_count(const Ce2Engine *e);
int64_t  ce2_engine_addr_at(const Ce2Engine *e, size_t i);      /* 相对 base 的偏移 */
uint64_t ce2_engine_raw_at(const Ce2Engine *e, size_t i);
uint64_t ce2_engine_abs_at(const Ce2Engine *e, const Ce2Mem *m, size_t i); /* base + off */

/* 首次扫描：EXACT/GT/LT/BETWEEN/UNKNOWN。返回候选数，-1 表示 OOM（引擎状态不变）。 */
int64_t ce2_engine_first_long(Ce2Engine *, const Ce2Mem *, int mode, int64_t low, int64_t high);
int64_t ce2_engine_next_long(Ce2Engine *, const Ce2Mem *, int mode, int64_t value);
int ce2_engine_write_long(Ce2Mem *, int64_t off, int type, int64_t value);

int64_t ce2_engine_first(Ce2Engine *e, const Ce2Mem *m, int mode, double v1, double v2);

/* 再次扫描：EXACT/CHANGED/SAME/UP/DOWN/INC_BY/DEC_BY。返回候选数，-1 表示 OOM。 */
int64_t ce2_engine_next(Ce2Engine *e, const Ce2Mem *m, int mode, double v1);

/* XOR 加密再次扫描（仅整数类型 I8..I64）：保留 ((cur_raw ^ old_raw) & mask) == (delta & mask)。 */
int64_t ce2_engine_next_xor(Ce2Engine *e, const Ce2Mem *m, uint64_t delta);

/* 范围再次扫描（支持浮点近似范围如 [12.25, 12.35] 与整数闭区间）：保留落在 [low, high] 的候选。 */
int64_t ce2_engine_next_between(Ce2Engine *e, const Ce2Mem *m, double low, double high);

/* 字节序列搜索：pat 是模式字节，mask[i]!=0 表示第 i 字节必须等于 pat[i]，==0 是 `??` 通配。
 * 步长 1，不分对齐。返回命中数，-1 表示 OOM。 */
int64_t ce2_engine_first_bytes(Ce2Engine *e, const Ce2Mem *m,
                               const uint8_t *pat, const uint8_t *mask, int64_t pat_len);

/* 撤销一层（空候选不会压栈，见 push_undo 注释）。无撤销可用时是 no-op。 */
void ce2_engine_undo(Ce2Engine *e);

/* 写值：范围/补码校验。返回 1 成功，0 被拒（越界 / NaN / 溢出 / 整数类型收到小数）。
 * 注意：越界或非法时内存**不被修改**（先校验后写）。 */
int ce2_engine_write(Ce2Mem *m, int64_t off, int type, double value);

#ifdef __cplusplus
}
#endif

#endif /* CE2APK_CORE_H */
