/*
 * ce2apk_core.c —— 扫描引擎核心实现（纯 C11）
 *
 * 语义基准：core/src/com/ce2apk/core/{Memory,Types,Engine}.java
 * 每个函数都标注了它对应的 Java 方法，方便逐条对拍。
 */
#include "ce2apk_core.h"

#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <float.h>

/* ------------------------------------------------------------------ *
 * 小端读写原语
 *   主机是小端时直接 memcpy；大端主机上额外做 bswap。
 *   这样 PC/Android(arm64, x86_64) 都走同一条路径，且不会有未对齐访问 UB。
 * ------------------------------------------------------------------ */
#if defined(__BYTE_ORDER__) && defined(__ORDER_BIG_ENDIAN__) && (__BYTE_ORDER__ == __ORDER_BIG_ENDIAN__)
#define CE2_BIG_ENDIAN 1
#else
#define CE2_BIG_ENDIAN 0
#endif

static inline uint16_t ce2_bswap16(uint16_t v) {
    return (uint16_t)((uint16_t)(v >> 8) | (uint16_t)(v << 8));
}
static inline uint32_t ce2_bswap32(uint32_t v) {
    return ((v & 0x000000FFu) << 24) | ((v & 0x0000FF00u) << 8) |
           ((v & 0x00FF0000u) >> 8)  | ((v & 0xFF000000u) >> 24);
}
static inline uint64_t ce2_bswap64(uint64_t v) {
    return ((uint64_t)ce2_bswap32((uint32_t)v) << 32) | (uint64_t)ce2_bswap32((uint32_t)(v >> 32));
}

/* 调用方保证 p 可读 size 字节；size ∈ {1,2,4,8} */
static inline uint64_t ce2_ld_le(const uint8_t *p, int size) {
    switch (size) {
        case 1:
            return (uint64_t)p[0];
        case 2: {
            uint16_t v;
            memcpy(&v, p, 2);
            if (CE2_BIG_ENDIAN) v = ce2_bswap16(v);
            return (uint64_t)v;
        }
        case 4: {
            uint32_t v;
            memcpy(&v, p, 4);
            if (CE2_BIG_ENDIAN) v = ce2_bswap32(v);
            return (uint64_t)v;
        }
        default: {
            uint64_t v;
            memcpy(&v, p, 8);
            if (CE2_BIG_ENDIAN) v = ce2_bswap64(v);
            return v;
        }
    }
}

static inline void ce2_st_le(uint8_t *p, int size, uint64_t raw) {
    switch (size) {
        case 1:
            p[0] = (uint8_t)raw;
            return;
        case 2: {
            uint16_t v = (uint16_t)raw;
            if (CE2_BIG_ENDIAN) v = ce2_bswap16(v);
            memcpy(p, &v, 2);
            return;
        }
        case 4: {
            uint32_t v = (uint32_t)raw;
            if (CE2_BIG_ENDIAN) v = ce2_bswap32(v);
            memcpy(p, &v, 4);
            return;
        }
        default: {
            uint64_t v = raw;
            if (CE2_BIG_ENDIAN) v = ce2_bswap64(v);
            memcpy(p, &v, 8);
            return;
        }
    }
}

/* uint64 → int64 的位模式重解释（避免实现定义行为的 cast） */
static inline int64_t ce2_u2s(uint64_t v) {
    int64_t r;
    memcpy(&r, &v, sizeof r);
    return r;
}

/* ================================================================== *
 * Memory —— 对应 Memory.java
 * ================================================================== */
Ce2Mem *ce2_mem_alloc(uint64_t base, int64_t size) {
    if (size < 0) return NULL;
    Ce2Mem *m = (Ce2Mem *)calloc(1, sizeof *m);
    if (!m) return NULL;
    m->data = (uint8_t *)calloc(1, size > 0 ? (size_t)size : 1);   /* 至少 1 字节，calloc(0) 行为不定 */
    if (!m->data) {
        free(m);
        return NULL;
    }
    m->base = base;
    m->len  = size;
    m->owns = 1;
    return m;
}

void ce2_mem_free(Ce2Mem *m) {
    if (!m) return;
    if (m->owns) free(m->data);
    free(m);
}

void ce2_mem_view(Ce2Mem *m, uint64_t base, uint8_t *data, int64_t len) {
    if (!m) return;
    m->base = base;
    m->data = data;
    m->len  = len;
    m->owns = 0;
}

/* Memory.inRange: Java 用 (long) off + size <= data.length；这里用减法形式，绝不溢出。 */
int ce2_mem_in_range(const Ce2Mem *m, int64_t off, int64_t size) {
    if (!m || off < 0 || size <= 0) return 0;
    if (size > m->len) return 0;
    return off <= m->len - size;
}

uint64_t ce2_mem_read_raw(const Ce2Mem *m, int64_t off, int size) {
    if (!m || !m->data) return 0;
    if (!ce2_mem_in_range(m, off, (int64_t)size)) return 0;
    return ce2_ld_le(m->data + off, size);
}

void ce2_mem_write_raw(Ce2Mem *m, int64_t off, int size, uint64_t raw) {
    if (!m || !m->data) return;
    if (!ce2_mem_in_range(m, off, (int64_t)size)) return;
    ce2_st_le(m->data + off, size, raw);
}

/* ================================================================== *
 * Types —— 对应 Types.java
 * ================================================================== */
int ce2_type_size(int type) {
    switch (type) {
        case CE2_TYPE_I8:  return 1;
        case CE2_TYPE_I16: return 2;
        case CE2_TYPE_I32: return 4;
        case CE2_TYPE_I64: return 8;
        case CE2_TYPE_F32: return 4;
        default:           return 8;   /* F64，以及未知类型（与 Java 的 default: return 8 一致） */
    }
}

uint64_t ce2_type_mask(int type) {
    int bits = ce2_type_size(type) * 8;
    if (bits >= 64) return UINT64_MAX;
    return ((uint64_t)1 << bits) - 1;
}

int ce2_type_is_float(int type) {
    return type == CE2_TYPE_F32 || type == CE2_TYPE_F64;
}

int64_t ce2_type_signed(uint64_t raw, int type) {
    int bits = ce2_type_size(type) * 8;
    if (bits >= 64) return ce2_u2s(raw);
    uint64_t mod = (uint64_t)1 << bits;
    uint64_t v = raw & (mod - 1);
    if (v >= mod / 2) return ce2_u2s(v - mod);
    return (int64_t)v;
}

double ce2_type_as_double(uint64_t raw, int type) {
    if (type == CE2_TYPE_F32) {
        uint32_t b = (uint32_t)raw;      /* Float.intBitsToFloat((int) raw) */
        float f;
        memcpy(&f, &b, 4);
        return (double)f;
    }
    if (type == CE2_TYPE_F64) {
        double d;                        /* Double.longBitsToDouble(raw) */
        memcpy(&d, &raw, 8);
        return d;
    }
    return (double)ce2_type_signed(raw, type);
}

int64_t ce2_type_max(int type) {
    int bits = ce2_type_size(type) * 8;
    if (bits >= 64) return INT64_MAX;
    return (int64_t)(((uint64_t)1 << (bits - 1)) - 1);
}

int64_t ce2_type_min(int type) {
    int bits = ce2_type_size(type) * 8;
    if (bits >= 64) return INT64_MIN;
    return -(int64_t)((uint64_t)1 << (bits - 1));
}

double ce2_type_round_for(double v, int type) {
    return type == CE2_TYPE_F32 ? (double)(float)v : v;
}

/* Java 的 (long) 转换：NaN → 0，超出 int64 范围时饱和到 MIN/MAX。
 * C 里 (int64_t) 越界 double 是 UB，所以统一走这个函数，行为和 JVM 对齐。 */
int64_t ce2_jlong(double v) {
    if (isnan(v)) return 0;
    if (v >= 9223372036854775808.0) return INT64_MAX;      /*  2^63 */
    if (v <= -9223372036854775808.0) return INT64_MIN;     /* -2^63 */
    return (int64_t)v;
}

/* ================================================================== *
 * 候选数组（Java 的 int[] cand / long[] prev 的动态版）
 * ================================================================== */
typedef struct {
    int64_t  *offs;
    uint64_t *raws;
    size_t    n, cap;
} Vec;

static void vec_free(Vec *v) {
    free(v->offs);
    free(v->raws);
    v->offs = NULL;
    v->raws = NULL;
    v->n = v->cap = 0;
}

static int vec_reserve(Vec *v, size_t need) {
    if (need <= v->cap) return 1;
    size_t cap = v->cap ? v->cap : 1024;
    while (cap < need) {
        if (cap > (size_t)-1 / 2) return 0;
        cap *= 2;
    }
    int64_t *no = (int64_t *)realloc(v->offs, cap * sizeof *no);
    if (!no) return 0;
    v->offs = no;
    uint64_t *nr = (uint64_t *)realloc(v->raws, cap * sizeof *nr);
    if (!nr) return 0;          /* offs 已经扩了但 cap 没变，只是下次再试；不影响正确性 */
    v->raws = nr;
    v->cap = cap;
    return 1;
}

static int vec_push(Vec *v, int64_t off, uint64_t raw) {
    if (!vec_reserve(v, v->n + 1)) return 0;
    v->offs[v->n] = off;
    v->raws[v->n] = raw;
    v->n++;
    return 1;
}

/* ================================================================== *
 * Engine
 * ================================================================== */
void ce2_engine_init(Ce2Engine *e, int type, int align) {
    if (!e) return;
    memset(e, 0, sizeof *e);
    e->type  = type;
    e->align = align < 1 ? 1 : align;          /* Math.max(1, align) */
    e->size  = ce2_type_size(type);
    e->chunk = CE2_CHUNK_DEFAULT;
}

void ce2_engine_dispose(Ce2Engine *e) {
    if (!e) return;
    free(e->offs);
    free(e->raws);
    free(e->u_offs);
    free(e->u_raws);
    memset(e, 0, sizeof *e);
}

size_t ce2_engine_count(const Ce2Engine *e) {
    return e ? e->n : 0;
}

int64_t ce2_engine_addr_at(const Ce2Engine *e, size_t i) {
    if (!e || i >= e->n) return -1;
    return e->offs[i];
}

uint64_t ce2_engine_raw_at(const Ce2Engine *e, size_t i) {
    if (!e || i >= e->n) return 0;
    return e->raws[i];
}

uint64_t ce2_engine_abs_at(const Ce2Engine *e, const Ce2Mem *m, size_t i) {
    if (!e || !m || i >= e->n) return 0;
    return m->base + (uint64_t)e->offs[i];
}

/*
 * Engine.pushUndo：
 *   空候选不压栈 —— 压了没意义，还会把上一层有效的撤销冲掉。
 *   这里把「当前候选数组」的所有权挪到 undo 槽（不拷贝），当前指针清空，
 *   随后 commit() 把新扫描的结果装进来。
 *   注意：n == 0 时既要保留已有 undo，也要释放本轮的空缓冲（避免泄漏）。
 */
static void push_undo(Ce2Engine *e) {
    if (e->n == 0) {
        free(e->offs);
        free(e->raws);
        e->offs = NULL;
        e->raws = NULL;
        e->cap  = 0;
        return;
    }
    free(e->u_offs);
    free(e->u_raws);
    e->undo_identical = 0;
    e->u_offs  = e->offs;
    e->u_raws  = e->raws;
    e->u_n     = e->n;
    e->u_cap   = e->cap;
    e->u_dense_i32 = e->dense_i32;
    e->u_type  = e->type;
    e->u_align = e->align;
    e->has_undo = 1;
    e->offs = NULL;
    e->raws = NULL;
    e->n    = 0;
    e->cap  = 0;
}

/* 把 out 装上引擎（先压撤销层） */
static void commit(Ce2Engine *e, Vec *out) {
    push_undo(e);
    e->dense_i32 = 0;
    e->offs = out->offs;
    e->raws = out->raws;
    e->n    = out->n;
    e->cap  = out->cap;
    out->offs = NULL;
    out->raws = NULL;
    out->n = out->cap = 0;
}

void ce2_engine_undo(Ce2Engine *e) {
    if (!e || !e->has_undo) return;
    if (e->undo_identical) {
        e->has_undo = e->undo_identical = 0;
        return;
    }
    free(e->offs);
    free(e->raws);
    e->dense_i32 = e->u_dense_i32;
    e->offs = e->u_offs;
    e->raws = e->u_raws;
    e->n    = e->u_n;
    e->cap  = e->u_cap;
    e->u_offs = NULL;
    e->u_raws = NULL;
    e->u_n = e->u_cap = 0;
    e->has_undo = 0;
}

/* ---------- Engine.match（首次扫描的判定） ---------- */
static int integer_argument(double x) {
    return x >= -0x1p63 && x < 0x1p63 && trunc(x) == x;
}

static int match_raw(int type, uint64_t raw, int mode, double v1, double v2, const int64_t *args) {
    if (ce2_type_is_float(type)) {
        double d = ce2_type_as_double(raw, type);
        double a = ce2_type_round_for(v1, type);
        double b = ce2_type_round_for(v2, type);
        /* Java: if (Double.isNaN(d)) return mode == GT || mode == LT ? false : false;
         * 也就是内存里是 NaN → 任何首次扫描条件都不命中。 */
        if (isnan(d)) return 0;
        switch (mode) {
            case CE2_EXACT:   return d == a;
            case CE2_GT:      return d > a;
            case CE2_LT:      return d < a;
            case CE2_BETWEEN: return d >= a && d <= b;
            default:          return 0;
        }
    }
    int64_t s = ce2_type_signed(raw, type);
    /* 整数类型：输入 NaN / 小数 → 不命中（不能 (long)NaN → 0 去误命中所有 0 值） */
    if (!args && (!integer_argument(v1) ||
        (mode == CE2_BETWEEN && !integer_argument(v2)))) return 0;
    switch (mode) {
        case CE2_EXACT:   return s == (args ? args[0] : ce2_jlong(v1));
        case CE2_GT:      return s >  (args ? args[0] : ce2_jlong(v1));
        case CE2_LT:      return s <  (args ? args[0] : ce2_jlong(v1));
        case CE2_BETWEEN: return s >= (args ? args[0] : ce2_jlong(v1)) && s <= (args ? args[1] : ce2_jlong(v2));
        default:          return 0;
    }
}

static int difference_equals(int64_t a, int64_t b, int64_t expected) {
    if ((b > 0 && a < INT64_MIN + b) || (b < 0 && a > INT64_MAX + b)) return 0;
    return a - b == expected;
}

/* ---------- Engine.keep（再次扫描的判定） ---------- */
static int keep_raw(int type, uint64_t raw, uint64_t prev_raw, int mode, double v1, const int64_t *args) {
    if (ce2_type_is_float(type)) {
        /* f32 用 float 精度、f64 用 double —— 不要一起截成 float */
        double dd = ce2_type_as_double(raw, type);
        double pp = ce2_type_as_double(prev_raw, type);
        double a  = v1;
        int dNaN = isnan(dd), pNaN = isnan(pp);
        if (dNaN || pNaN) {                    /* NaN 之间视为「没变」 */
            switch (mode) {
                case CE2_CHANGED: return dNaN != pNaN;
                case CE2_SAME:    return dNaN == pNaN;
                default:          return 0;
            }
        }
        if (type == CE2_TYPE_F32) {            /* Java: dd = (float) dd; pp = (float) pp; a = (float) a; */
            dd = (double)(float)dd;
            pp = (double)(float)pp;
            a  = (double)(float)a;
        }
        double tol = fabs(a) * 1e-6;                /* f32 的 INC_BY/DEC_BY 相对容差 max(1e-6, |a|*1e-6) */
        if (tol < 1e-6) tol = 1e-6;
        switch (mode) {
            case CE2_EXACT:   return dd == a;
            case CE2_CHANGED: return dd != pp;
            case CE2_SAME:    return dd == pp;
            case CE2_UP:      return dd >  pp;
            case CE2_DOWN:    return dd <  pp;
            case CE2_INC_BY:  return fabs(dd - pp - a) <= tol;
            case CE2_DEC_BY:  return fabs(pp - dd - a) <= tol;
            default:          return 0;
        }
    }
    int64_t d = ce2_type_signed(raw, type);
    int64_t p = ce2_type_signed(prev_raw, type);
    int64_t a = (args ? args[0] : ce2_jlong(v1));
    switch (mode) {
        case CE2_EXACT:   return d == a;
        case CE2_CHANGED: return d != p;
        case CE2_SAME:    return d == p;
        case CE2_UP:      return d >  p;
        case CE2_DOWN:    return d <  p;
        case CE2_INC_BY: return difference_equals(d, p, a);
        case CE2_DEC_BY: return difference_equals(p, d, a);
        default:          return 0;
    }
}

/* ---------- Engine.first ---------- */
static int integer_type(int type) {
    return type >= CE2_TYPE_I8 && type <= CE2_TYPE_I64;
}

static int64_t first_impl(Ce2Engine *e, const Ce2Mem *m, int mode, double v1, double v2, const int64_t *args) {
    if (!e || !m || !m->data) return -1;
    if (mode == CE2_XOR_EXACT) {
        if (!integer_type(e->type) || (!args && !integer_argument(v1))) return -1;
        int64_t pv = args ? args[0] : ce2_jlong(v1);
        if (pv < ce2_type_min(e->type) || pv > ce2_type_max(e->type)) return -1;
    }

    const int size = e->size;
    const int align = e->align > 0 ? e->align : 1;
    const int64_t chunk = e->chunk > 0 ? e->chunk : CE2_CHUNK_DEFAULT;
    const int64_t overlap = size - 1;          /* 块间重叠：跨块元素 */

    Vec out;
    memset(&out, 0, sizeof out);

    for (int64_t block = 0; block < m->len; block += chunk) {
        int64_t block_end = (block > m->len - chunk) ? m->len : block + chunk;
        int64_t window_end = block_end + overlap;      /* 本块允许读到的末尾（含重叠区） */
        if (window_end > m->len) window_end = m->len;

        /* 对齐：偏移必须是 align 的整数倍，和「从 0 起步进 align」等价 */
        int64_t off = block;
        if (align > 1) {
            int64_t r = off % align;
            if (r != 0) off += align - r;
        }
        for (; off + size <= window_end; off += align) {
            uint64_t raw = ce2_ld_le(m->data + off, size);
            if (mode != CE2_UNKNOWN && mode != CE2_XOR_EXACT &&
                !match_raw(e->type, raw, mode, v1, v2, args)) continue;
            if (!vec_push(&out, off, raw)) {
                vec_free(&out);
                return -1;                      /* OOM：引擎状态不变 */
            }
        }
    }

    int64_t n = (int64_t)out.n;
    commit(e, &out);
    e->dense_i32 = e->type == CE2_TYPE_I32 && align == 4 && n == m->len / 4;
    return n;
}

/* Integer SAME needs no new snapshot if all candidates survive. */
static int64_t next_same(Ce2Engine *e, const Ce2Mem *m) {
    size_t i = 0;
    /* A complete aligned i32 scan has implicit offsets, one page per block. */
    if (e->dense_i32 && ce2_mem_in_range(m, e->offs[e->n - 1], 4)) {
        for (; e->n - i >= 1024; i += 1024) {
            uint64_t diff = 0;
            for (size_t j = i; j < i + 1024; ++j)
                diff |= ce2_ld_le(m->data + 4*j, 4) ^ e->raws[j];
            if (diff) break;
        }
    }
    Vec out = {0};
    for (; i < e->n; ) {
        size_t count = e->n - i < 64 ? e->n - i : 64;
        uint64_t mask = 0;
        for (size_t j = 0; j < count; ++j) {
            int64_t off = e->offs[i+j];
            if (ce2_mem_in_range(m, off, e->size) &&
                ce2_ld_le(m->data + off, e->size) == e->raws[i+j])
                mask |= UINT64_C(1) << j;
        }
        if (!out.offs && mask != (UINT64_MAX >> (64 - count))) {
            if (!vec_reserve(&out, i + 1)) goto oom;
            memcpy(out.offs, e->offs, i * sizeof *out.offs);
            memcpy(out.raws, e->raws, i * sizeof *out.raws);
            out.n = i;
        }
        if (out.offs) {
            while (mask) {
                size_t k = i + (size_t)__builtin_ctzll(mask);
                if (!vec_push(&out, e->offs[k], e->raws[k])) goto oom;
                mask &= mask - 1;
            }
        }
        i += count;
    }
    if (out.offs) commit(e, &out);
    else {
        free(e->u_offs);
        free(e->u_raws);
        e->u_offs = NULL;
        e->u_raws = NULL;
        e->u_n = e->u_cap = 0;
        e->has_undo = e->undo_identical = 1;
    }
    return (int64_t)e->n;
oom:
    vec_free(&out);
    return -1;
}

/* ---------- Engine.next ---------- */
static int64_t next_impl(Ce2Engine *e, const Ce2Mem *m, int mode, double v1, const int64_t *args) {
    if (!e || !m || mode == CE2_XOR_EXACT) return -1;
    if (e->n && mode == CE2_SAME && integer_type(e->type)) return next_same(e, m);
    const int delta = mode == CE2_INC_BY || mode == CE2_DEC_BY;
    if (!ce2_type_is_float(e->type)) {
        if ((mode == CE2_EXACT || delta) && !integer_argument(v1)) return -1;
    } else if (delta && (!isfinite(v1) ||
                         (e->type == CE2_TYPE_F32 && fabs(v1) > FLT_MAX))) {
        return -1;
    }

    const int size = e->size;
    Vec out;
    memset(&out, 0, sizeof out);

    for (size_t i = 0; i < e->n; i++) {
        int64_t off = e->offs[i];
        if (!ce2_mem_in_range(m, off, size)) continue;   /* 越界候选保护（区间缩小/取消映射） */
        uint64_t raw = ce2_ld_le(m->data + off, size);
        if (!keep_raw(e->type, raw, e->raws[i], mode, v1, args)) continue;
        if (!vec_push(&out, off, raw)) {
            vec_free(&out);
            return -1;
        }
    }

    int64_t n = (int64_t)out.n;
    commit(e, &out);
    return n;
}

/* ---------- Engine.firstBytes ---------- */
int64_t ce2_engine_first_bytes(Ce2Engine *e, const Ce2Mem *m,
                               const uint8_t *pat, const uint8_t *mask, int64_t pat_len) {
    if (!e || !m || !m->data || pat_len < 0) return -1;
    if (pat_len > 0 && (!pat || !mask)) return -1;

    const int64_t chunk = e->chunk > 0 ? e->chunk : CE2_CHUNK_DEFAULT;
    const int64_t overlap = pat_len > 0 ? pat_len - 1 : 0;

    Vec out;
    memset(&out, 0, sizeof out);

    for (int64_t block = 0; block < m->len; block += chunk) {
        int64_t block_end = (block > m->len - chunk) ? m->len : block + chunk;
        int64_t window_end = block_end + overlap;
        if (window_end > m->len) window_end = m->len;

        for (int64_t off = block; off + pat_len <= window_end; off++) {
            int hit = 1;
            for (int64_t i = 0; i < pat_len; i++) {
                if (mask[i] && m->data[off + i] != pat[i]) {
                    hit = 0;
                    break;
                }
            }
            if (!hit) continue;
            if (!vec_push(&out, off, 0)) {      /* Java 里 bytes 扫描的 prev 存 0 */
                vec_free(&out);
                return -1;
            }
        }
    }

    int64_t n = (int64_t)out.n;
    commit(e, &out);
    return n;
}

/* ---------- Engine.write ---------- */
int ce2_engine_write(Ce2Mem *m, int64_t off, int type, double value) {
    const int size = ce2_type_size(type);
    if (!ce2_mem_in_range(m, off, (int64_t)size)) return 0;

    if (ce2_type_is_float(type)) {
        if (isnan(value)) return 0;                       /* 不允许把 NaN 写进游戏 */
        if (type == CE2_TYPE_F32) {
            float f = (float)value;
            if (isinf(f)) return 0;                       /* f32 溢出直接拒绝 */
            uint32_t bits;
            memcpy(&bits, &f, 4);
            ce2_st_le(m->data + off, 4, (uint64_t)bits);
        } else {
            if (isinf(value)) return 0;
            uint64_t bits;
            memcpy(&bits, &value, 8);
            ce2_st_le(m->data + off, 8, bits);
        }
        return 1;
    }

    if (!integer_argument(value)) return 0;
    int64_t iv = ce2_jlong(value);
    if (iv < ce2_type_min(type) || iv > ce2_type_max(type)) return 0;

    const int bits = size * 8;
    uint64_t raw;
    if (bits >= 64) {
        raw = (uint64_t)iv;
    } else {
        uint64_t mod = (uint64_t)1 << bits;
        raw = (uint64_t)iv & (mod - 1);                   /* 等价于 Java 的 ((iv % mod) + mod) % mod */
    }
    ce2_st_le(m->data + off, size, raw);
    return 1;
}

int64_t ce2_engine_first(Ce2Engine *e, const Ce2Mem *m, int mode, double v, double high) {
    return first_impl(e, m, mode, v, high, NULL);
}

int64_t ce2_engine_first_long(Ce2Engine *e, const Ce2Mem *m, int mode, int64_t v, int64_t high) {
    if (!e || !integer_type(e->type)) return -1;
    return first_impl(e, m, mode, 0, 0, (int64_t[]){v, high});
}

int64_t ce2_engine_next(Ce2Engine *e, const Ce2Mem *m, int mode, double v) {
    return next_impl(e, m, mode, v, NULL);
}

int64_t ce2_engine_next_long(Ce2Engine *e, const Ce2Mem *m, int mode, int64_t v) {
    if (!e || !integer_type(e->type)) return -1;
    return next_impl(e, m, mode, 0, &v);
}

int64_t ce2_engine_next_xor(Ce2Engine *e, const Ce2Mem *m, uint64_t delta) {
    if (!e || !m || !m->data || !integer_type(e->type)) return -1;

    const int size = e->size;
    const uint64_t mask = ce2_type_mask(e->type);
    const uint64_t want = delta & mask;

    Vec out;
    memset(&out, 0, sizeof out);

    for (size_t i = 0; i < e->n; i++) {
        int64_t off = e->offs[i];
        if (!ce2_mem_in_range(m, off, size)) continue;
        uint64_t cur_raw = ce2_ld_le(m->data + off, size);
        if (((cur_raw ^ e->raws[i]) & mask) != want) continue;
        if (!vec_push(&out, off, cur_raw)) {
            vec_free(&out);
            return -1;
        }
    }

    int64_t n = (int64_t)out.n;
    commit(e, &out);
    return n;
}

int64_t ce2_engine_next_between(Ce2Engine *e, const Ce2Mem *m, double low, double high) {
    if (!e || !m || !m->data || isnan(low) || isnan(high)) return -1;

    const int size = e->size;
    const int is_flt = ce2_type_is_float(e->type);
    double a = 0.0, b = 0.0;
    int64_t lo_i = 0, hi_i = 0;
    int possible = (low <= high);

    if (possible) {
        if (is_flt) {
            a = ce2_type_round_for(low, e->type);
            b = ce2_type_round_for(high, e->type);
            if (a > b) possible = 0;
        } else {
            double cl = ceil(low);
            double fh = floor(high);
            if (cl > fh || cl >= 9223372036854775808.0 || fh < -9223372036854775808.0) {
                possible = 0;
            } else {
                lo_i = (cl <= -9223372036854775808.0) ? INT64_MIN : (int64_t)cl;
                hi_i = (fh >= 9223372036854775808.0) ? INT64_MAX : (int64_t)fh;
                if (lo_i > hi_i) possible = 0;
            }
        }
    }

    Vec out;
    memset(&out, 0, sizeof out);

    if (possible) {
        for (size_t i = 0; i < e->n; i++) {
            int64_t off = e->offs[i];
            if (!ce2_mem_in_range(m, off, size)) continue;
            uint64_t cur_raw = ce2_ld_le(m->data + off, size);
            int hit;
            if (is_flt) {
                double d = ce2_type_as_double(cur_raw, e->type);
                hit = !isnan(d) && d >= a && d <= b;
            } else {
                int64_t s = ce2_type_signed(cur_raw, e->type);
                hit = s >= lo_i && s <= hi_i;
            }
            if (!hit) continue;
            if (!vec_push(&out, off, cur_raw)) {
                vec_free(&out);
                return -1;
            }
        }
    }

    int64_t n = (int64_t)out.n;
    commit(e, &out);
    return n;
}

int ce2_engine_write_long(Ce2Mem *m, int64_t off, int type, int64_t value) {
    int size = ce2_type_size(type);
    if (!integer_type(type) || !ce2_mem_in_range(m, off, size) ||
        value < ce2_type_min(type) || value > ce2_type_max(type)) return 0;
    ce2_st_le(m->data + off, size, (uint64_t)value);
    return 1;
}
