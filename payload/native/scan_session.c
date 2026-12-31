#include "scan_session.h"
#include "mem_io.h"
#include "ce2apk_core.h"
#include "maps.h"
#include "lifecycle.h"
#include <pthread.h>
#ifdef __ANDROID__
#include <android/log.h>
#endif
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <limits.h>
#include <math.h>
#include <float.h>

// Avoid reproducing the search value in later heap regions.
#define RAW_MASK UINT64_C(0xa596c37d59b43f81)
typedef struct { uint64_t addr, masked; } Hit;
typedef struct {
    Hit *hits;
    uint8_t *types;       /* 仅 type == CE2_TYPE_ALL 时分配，与 hits[] 一一对应 */
    uint64_t *first_masked; /* 首次扫描值（加 RAW_MASK），超大基线 > 2M 时暂不分配 */
    size_t n, cap;
    int type, align, incomplete;
    int big_endian;
    int xor_active;
    uint64_t xor_plain_masked;
    int xor_round;
} Session;
#define UNDO_MAX_DEPTH 8
#define FIRST_VAL_LIMIT (2u * 1024 * 1024)
static Session current;
static Session undo_stack[UNDO_MAX_DEPTH];
static int undo_depth = 0;
#define HIT_LIMIT (16u * 1024 * 1024)

/* ------------------------------------------------------------------ *
 * 会话状态：扫描忙碌状态、代号、进度、取消、范围、字节序与错误码打包在同一把锁下。
 * 扫描线程只在开始/批次进度/提交/收尾时短暂持锁，绝不跨整个扫描持锁，
 * 所以 UI 的 clear / undo / resultCount / scanCancel 不会被扫描卡住。
 * ------------------------------------------------------------------ */
static pthread_mutex_t state_lock = PTHREAD_MUTEX_INITIALIZER;
typedef struct {
    int busy;
    uint64_t generation;
    int cancelled;
    int progress;          /* -1 = 空闲/取消 */
    int scope;             /* SCAN_SCOPE_* */
    uint64_t scope_start;
    uint64_t scope_end;
    int big_endian;        /* 0 = 小端（默认）, 1 = 大端（2/4/8B 翻转） */
    int last_error;        /* SCAN_ERR_* */
} ScanState;
static ScanState state = {
    .progress = -1,
    .scope = SCAN_SCOPE_ALL,
    .big_endian = 0,
    .last_error = SCAN_ERR_NONE
};

/* 写入类操作（普通写、writeBytes、冻结写回、探针写哨兵/回滚）共用一把锁。
 * 同一把锁保护「正在探测区间」占位表，避免探针与冻结/普通写互相踩值。 */
static pthread_mutex_t write_lock = PTHREAD_MUTEX_INITIALIZER;
#define PROBE_SLOTS 8
typedef struct { uint64_t addr; size_t len; int active; } ProbeSlot;
static ProbeSlot probe_slots[PROBE_SLOTS];

static int valid(int type) { return type >= CE2_TYPE_I8 && type <= CE2_TYPE_F64; }
static int valid_scan_type(int type) { return valid(type) || type == CE2_TYPE_ALL; }

static void session_free(Session *s) {
    free(s->hits);
    free(s->types);
    free(s->first_masked);
    *s = (Session){0};
}

static void undo_clear_locked(void) {
    for (int i = 0; i < undo_depth; i++) session_free(&undo_stack[i]);
    undo_depth = 0;
}

static uint64_t bswap_raw(uint64_t raw, int size) {
    switch (size) {
        case 2: {
            uint16_t v = (uint16_t)raw;
            return (uint64_t)((uint16_t)((v >> 8) | (v << 8)));
        }
        case 4: {
            uint32_t v = (uint32_t)raw;
            return (uint64_t)(((v & 0x000000FFu) << 24) | ((v & 0x0000FF00u) << 8) |
                              ((v & 0x00FF0000u) >> 8)  | ((v & 0xFF000000u) >> 24));
        }
        case 8: {
            uint32_t lo = (uint32_t)raw;
            uint32_t hi = (uint32_t)(raw >> 32);
            uint64_t blo = ((lo & 0x000000FFu) << 24) | ((lo & 0x0000FF00u) << 8) |
                           ((lo & 0x00FF0000u) >> 8)  | ((lo & 0xFF000000u) >> 24);
            uint64_t bhi = ((hi & 0x000000FFu) << 24) | ((hi & 0x0000FF00u) << 8) |
                           ((hi & 0x00FF0000u) >> 8)  | ((hi & 0xFF000000u) >> 24);
            return (blo << 32) | bhi;
        }
        default:
            return raw;
    }
}

static void reverse_bytes(uint8_t *buf, int size) {
    for (int i = 0; i < size / 2; i++) {
        uint8_t t = buf[i];
        buf[i] = buf[size - 1 - i];
        buf[size - 1 - i] = t;
    }
}

void scan_set_big_endian(int enabled) {
    pthread_mutex_lock(&state_lock);
    state.big_endian = enabled ? 1 : 0;
    pthread_mutex_unlock(&state_lock);
}

int scan_is_big_endian(void) {
    pthread_mutex_lock(&state_lock);
    int be = state.big_endian;
    pthread_mutex_unlock(&state_lock);
    return be;
}

int scan_undo_depth(void) {
    pthread_mutex_lock(&state_lock);
    int d = undo_depth;
    pthread_mutex_unlock(&state_lock);
    return d;
}

static int is_exact_int_double(double x) {
    return isfinite(x) && x >= -0x1p63 && x < 0x1p63 && trunc(x) == x;
}

static void set_last_error(int err) {
    pthread_mutex_lock(&state_lock);
    state.last_error = err;
    pthread_mutex_unlock(&state_lock);
}

static void finish_locked(uint64_t gen) {
    if (state.generation == gen) {
        state.busy = 0;
        state.cancelled = 0;
        state.progress = -1;
    }
}

static uint64_t begin_scan(void) {
    pthread_mutex_lock(&state_lock);
    if (state.busy) {
        state.last_error = SCAN_ERR_BUSY;
        pthread_mutex_unlock(&state_lock);
        return 0;
    }
    state.generation++;
    if (state.generation == 0) state.generation = 1;
    state.busy = 1;
    state.cancelled = 0;
    state.progress = 0;
    uint64_t gen = state.generation;
    pthread_mutex_unlock(&state_lock);
    return gen;
}

int scan_set_scope(int scope, uint64_t start, uint64_t end) {
    if (scope < SCAN_SCOPE_ALL || scope > SCAN_SCOPE_EMU_LARGE) return 0;
    if (scope == SCAN_SCOPE_RANGE && start >= end) return 0;
    pthread_mutex_lock(&state_lock);
    state.scope = scope;
    state.scope_start = (scope == SCAN_SCOPE_RANGE) ? start : 0;
    state.scope_end = (scope == SCAN_SCOPE_RANGE) ? end : 0;
    pthread_mutex_unlock(&state_lock);
    return 1;
}

int scan_last_error(void) {
    pthread_mutex_lock(&state_lock);
    int err = state.last_error;
    pthread_mutex_unlock(&state_lock);
    return err;
}

int scan_xor_active(void) {
    pthread_mutex_lock(&state_lock);
    int active = current.xor_active ? 1 : 0;
    pthread_mutex_unlock(&state_lock);
    return active;
}

int64_t scan_xor_plain(void) {
    pthread_mutex_lock(&state_lock);
    int64_t plain = current.xor_active
        ? ce2_type_signed(current.xor_plain_masked ^ RAW_MASK, CE2_TYPE_I64)
        : 0;
    pthread_mutex_unlock(&state_lock);
    return plain;
}

int scan_xor_round(void) {
    pthread_mutex_lock(&state_lock);
    int round = current.xor_active ? current.xor_round : 0;
    pthread_mutex_unlock(&state_lock);
    return round;
}

uint64_t scan_xor_key_at(size_t index) {
    pthread_mutex_lock(&state_lock);
    uint64_t key = 0;
    if (current.xor_active && index < current.n) {
        uint64_t raw = current.hits[index].masked ^ RAW_MASK;
        uint64_t plain = current.xor_plain_masked ^ RAW_MASK;
        key = (raw ^ plain) & ce2_type_mask(current.type);
    }
    pthread_mutex_unlock(&state_lock);
    return key;
}

uint64_t scan_xor_key_for_addr(uint64_t addr) {
    pthread_mutex_lock(&state_lock);
    uint64_t key = 0;
    if (current.xor_active && current.n > 0) {
        size_t lo = 0, hi = current.n;
        while (lo < hi) {
            size_t mid = lo + (hi - lo) / 2;
            uint64_t a = current.hits[mid].addr;
            if (a == addr) {
                uint64_t raw = current.hits[mid].masked ^ RAW_MASK;
                uint64_t plain = current.xor_plain_masked ^ RAW_MASK;
                key = (raw ^ plain) & ce2_type_mask(current.type);
                break;
            }
            if (a < addr) lo = mid + 1;
            else hi = mid;
        }
    }
    pthread_mutex_unlock(&state_lock);
    return key;
}

static void set_progress(uint64_t gen, int pct) {
    pthread_mutex_lock(&state_lock);
    if (state.generation == gen && state.busy && !state.cancelled)
        state.progress = pct;
    pthread_mutex_unlock(&state_lock);
}

static int is_cancelled(uint64_t gen) {
    pthread_mutex_lock(&state_lock);
    int c = state.generation == gen && state.busy && state.cancelled;
    pthread_mutex_unlock(&state_lock);
    return c;
}

int scan_progress(void) {
    pthread_mutex_lock(&state_lock);
    int value = (!state.busy || state.cancelled) ? -1 : state.progress;
    pthread_mutex_unlock(&state_lock);
    return value;
}

int scan_cancel(void) {
    pthread_mutex_lock(&state_lock);
    int ok = 0;
    if (state.busy && !state.cancelled) {
        state.cancelled = 1;
        ok = 1;
    }
    pthread_mutex_unlock(&state_lock);
    return ok;
}

int scan_undo(void) {
    pthread_mutex_lock(&state_lock);
    int ok = 0;
    /* 扫描进行中不阻塞，直接按「忙」返回 0。 */
    if (!state.busy && undo_depth > 0) {
        session_free(&current);
        current = undo_stack[--undo_depth];
        undo_stack[undo_depth] = (Session){0};
        ok = 1;
    }
    pthread_mutex_unlock(&state_lock);
    return ok;
}

void scan_clear(void) {
    pthread_mutex_lock(&state_lock);
    /* 扫描进行中忽略 clear（忙语义），既不等待也不破坏扫描正在用的 current。 */
    if (!state.busy) {
        session_free(&current);
        undo_clear_locked();
    }
    pthread_mutex_unlock(&state_lock);
}

int scan_incomplete(void) {
    pthread_mutex_lock(&state_lock);
    int incomplete = current.incomplete;
    pthread_mutex_unlock(&state_lock);
    return incomplete;
}

size_t scan_count(void) {
    pthread_mutex_lock(&state_lock);
    size_t n = current.n;
    pthread_mutex_unlock(&state_lock);
    return n;
}

uint64_t scan_addr(size_t i) {
    pthread_mutex_lock(&state_lock);
    uint64_t a = i < current.n ? current.hits[i].addr : 0;
    pthread_mutex_unlock(&state_lock);
    return a;
}

int64_t scan_copy_addrs(int from, int count, uint64_t **out) {
    if (out) *out = NULL;
    if (!out || from < 0 || count <= 0) return 0;
    pthread_mutex_lock(&state_lock);
    size_t total = current.n;
    if ((size_t)from >= total) {
        pthread_mutex_unlock(&state_lock);
        return 0;
    }
    size_t n = (size_t)count;
    if (n > total - (size_t)from) n = total - (size_t)from;
    uint64_t *buf = malloc(n * sizeof *buf);
    if (!buf) {
        pthread_mutex_unlock(&state_lock);
        return -1;
    }
    for (size_t i = 0; i < n; i++) buf[i] = current.hits[(size_t)from + i].addr;
    pthread_mutex_unlock(&state_lock);
    *out = buf;
    return (int64_t)n;
}

void scan_release(void) {
    pthread_mutex_lock(&state_lock);
    if (!state.busy) {
        session_free(&current);
        undo_clear_locked();
    }
    pthread_mutex_unlock(&state_lock);
}

int64_t scan_copy_prev_raws(int from, int count, uint64_t **out) {
    if (out) *out = NULL;
    if (!out || from < 0 || count <= 0) return 0;
    pthread_mutex_lock(&state_lock);
    size_t total = current.n;
    if ((size_t)from >= total) {
        pthread_mutex_unlock(&state_lock);
        return 0;
    }
    size_t n = (size_t)count;
    if (n > total - (size_t)from) n = total - (size_t)from;
    uint64_t *buf = malloc(n * sizeof *buf);
    if (!buf) {
        pthread_mutex_unlock(&state_lock);
        return -1;
    }
    for (size_t i = 0; i < n; i++) buf[i] = current.hits[(size_t)from + i].masked ^ RAW_MASK;
    pthread_mutex_unlock(&state_lock);
    *out = buf;
    return (int64_t)n;
}

int64_t scan_copy_first_raws(int from, int count, uint64_t **out) {
    if (out) *out = NULL;
    if (!out || from < 0 || count <= 0) return 0;
    pthread_mutex_lock(&state_lock);
    size_t total = current.n;
    if (!current.first_masked || (size_t)from >= total) {
        pthread_mutex_unlock(&state_lock);
        return 0;
    }
    size_t n = (size_t)count;
    if (n > total - (size_t)from) n = total - (size_t)from;
    uint64_t *buf = malloc(n * sizeof *buf);
    if (!buf) {
        pthread_mutex_unlock(&state_lock);
        return -1;
    }
    for (size_t i = 0; i < n; i++) buf[i] = current.first_masked[(size_t)from + i] ^ RAW_MASK;
    pthread_mutex_unlock(&state_lock);
    *out = buf;
    return (int64_t)n;
}

int scan_result_type_at(size_t index) {
    pthread_mutex_lock(&state_lock);
    int t = -1;
    if (index < current.n) {
        t = (current.type == CE2_TYPE_ALL && current.types)
            ? (int)current.types[index]
            : current.type;
    }
    pthread_mutex_unlock(&state_lock);
    return t;
}

int64_t scan_copy_types(int from, int count, uint8_t **out) {
    if (out) *out = NULL;
    if (!out || from < 0 || count <= 0) return 0;
    pthread_mutex_lock(&state_lock);
    size_t total = current.n;
    if ((size_t)from >= total) {
        pthread_mutex_unlock(&state_lock);
        return 0;
    }
    size_t n = (size_t)count;
    if (n > total - (size_t)from) n = total - (size_t)from;
    uint8_t *buf = malloc(n);
    if (!buf) {
        pthread_mutex_unlock(&state_lock);
        return -1;
    }
    if (current.type == CE2_TYPE_ALL && current.types) {
        memcpy(buf, current.types + (size_t)from, n);
    } else {
        memset(buf, (uint8_t)current.type, n);
    }
    pthread_mutex_unlock(&state_lock);
    *out = buf;
    return (int64_t)n;
}

static size_t escape_region_name(const char *in, char *out, size_t cap) {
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

int scan_region_for_addr(uint64_t addr, char *buf, size_t cap) {
    if (!buf || !cap) return 0;
    buf[0] = '\0';
    if (!addr || addr > UINTPTR_MAX) return 0;
    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) return 0;
    char *line = NULL;
    size_t lcap = 0;
    ce2apk_region r;
    int found = 0;
    while (getline(&line, &lcap, maps) >= 0) {
        if (ce2apk_parse_maps_line(line, &r) || r.end <= addr) continue;
        if (r.start > addr) break;
        if (r.scannable) {
            char escaped[CE2APK_NAME_LEN * 4 + 8];
            escape_region_name(r.name, escaped, sizeof escaped);
            snprintf(buf, cap, "%llx-%llx %c%c%c%c %s",
                     (unsigned long long)r.start, (unsigned long long)r.end,
                     r.readable ? 'r' : '-', r.writable ? 'w' : '-',
                     r.executable ? 'x' : '-', r.shared ? 's' : 'p', escaped);
            found = 1;
        }
        break;
    }
    free(line);
    fclose(maps);
    return found;
}

static int region(FILE *maps, ce2apk_region *r, int scope, uint64_t range_start, uint64_t range_end) {
    char line[1024];
    // The worker's own stack contains the current query, even on every rescan.
    // Exclude only its mapping, independent of Android's VMA naming scheme.
    const uintptr_t stack_addr = (uintptr_t)line;
    while (fgets(line, sizeof line, maps)) {
        if (!ce2apk_parse_maps_line(line, r) && r->scannable &&
            !(r->start <= stack_addr && stack_addr < r->end) &&
            r->start && r->start < r->end && r->end - 1 <= UINTPTR_MAX) {
            if (scope == SCAN_SCOPE_ANON_HEAP && !r->is_anon_heap) continue;
            if (scope == SCAN_SCOPE_EMU_SMALL || scope == SCAN_SCOPE_EMU_MED ||
                scope == SCAN_SCOPE_EMU_LARGE) {
                if (!r->is_anon_heap) continue;
                uint64_t sz = r->end - r->start;
                if (scope == SCAN_SCOPE_EMU_SMALL && (sz < 32768ULL || sz > 524288ULL)) continue;
                if (scope == SCAN_SCOPE_EMU_MED   && (sz < 1048576ULL || sz > 8388608ULL)) continue;
                if (scope == SCAN_SCOPE_EMU_LARGE && (sz < 16777216ULL || sz > 67108864ULL)) continue;
            }
            if (scope == SCAN_SCOPE_RANGE) {
                uint64_t lo = r->start > range_start ? r->start : range_start;
                uint64_t hi = r->end < range_end ? r->end : range_end;
                if (lo >= hi) continue;
                r->start = lo;
                r->end = hi;
            }
            return 1;
        }
    }
    return 0;
}

int scan_access(uint64_t addr, size_t len, int writing) {
    if (!addr || !len || addr > UINTPTR_MAX || len - 1 > UINTPTR_MAX - addr) return 0;
    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) return 0;
    char *line = NULL;
    size_t cap = 0;
    ce2apk_region r;
    while (getline(&line, &cap, maps) >= 0) {
        if (ce2apk_parse_maps_line(line, &r) || r.end <= addr) continue;
        if (r.start > addr || !r.readable || (writing && !r.scannable)) break;
        if (r.end - addr >= len) {
            len = 0;
            break;
        }
        len -= r.end - addr;
        addr = r.end;
    }
    free(line);
    fclose(maps);
    return len == 0;
}

static int maps_cover(const ce2apk_region *regs, int n, uint64_t addr, size_t len,
                      int writing) {
    if (!regs || n <= 0 || !addr || !len || addr > UINTPTR_MAX ||
        len - 1 > UINTPTR_MAX - addr) return 0;
    for (int i = 0; i < n && len; i++) {
        const ce2apk_region *r = &regs[i];
        if (r->end <= addr) continue;
        if (r->start > addr || !r->readable || (writing && !r->scannable)) return 0;
        if (r->end - addr >= len) {
            len = 0;
            break;
        }
        len -= (size_t)(r->end - addr);
        addr = r->end;
    }
    return len == 0;
}

int scan_read_bytes(uint64_t addr, void *buf, size_t len) {
    if (!buf || !len) return 0;
    if (!scan_access(addr, len, 0)) return 0;
    return ce2_vm_read(addr, buf, len);
}

uint64_t scan_read(uint64_t addr, int type) {
    if (!valid(type)) return 0;
    int size = ce2_type_size(type);
    uint8_t bytes[8] = {0};
    if (!scan_read_bytes(addr, bytes, (size_t)size)) return 0;
    if (scan_is_big_endian() && size > 1) reverse_bytes(bytes, size);
    Ce2Mem m;
    ce2_mem_view(&m, 0, bytes, size);
    return ce2_mem_read_raw(&m, 0, size);
}

/* ---------- 探针区间占位 + 写入互斥 ---------- */

static int range_end(uint64_t addr, size_t len, uint64_t *end) {
    if (!len || addr > UINTPTR_MAX || len - 1 > UINTPTR_MAX - addr) return 0;
    *end = addr + len;
    return 1;
}

static int ranges_overlap(uint64_t a, size_t alen, uint64_t b, size_t blen) {
    uint64_t ae = 0, be = 0;
    if (!range_end(a, alen, &ae) || !range_end(b, blen, &be)) return 1;
    return a < be && b < ae;
}

static int probe_overlap_locked(uint64_t addr, size_t len) {
    for (int i = 0; i < PROBE_SLOTS; i++)
        if (probe_slots[i].active &&
            ranges_overlap(addr, len, probe_slots[i].addr, probe_slots[i].len))
            return 1;
    return 0;
}

static int probe_owned_locked(uint64_t addr, size_t len) {
    uint64_t end = 0;
    if (!range_end(addr, len, &end)) return 0;
    for (int i = 0; i < PROBE_SLOTS; i++) {
        if (!probe_slots[i].active) continue;
        uint64_t pe = 0;
        if (!range_end(probe_slots[i].addr, probe_slots[i].len, &pe)) continue;
        if (addr >= probe_slots[i].addr && end <= pe) return 1;
    }
    return 0;
}

int scan_probe_begin(uint64_t addr, size_t len) {
    uint64_t end = 0;
    if (!range_end(addr, len, &end)) return 0;
    pthread_mutex_lock(&write_lock);
    int ok = 0;
    if (!probe_overlap_locked(addr, len)) {
        for (int i = 0; i < PROBE_SLOTS; i++) {
            if (!probe_slots[i].active) {
                probe_slots[i] = (ProbeSlot){addr, len, 1};
                ok = 1;
                break;
            }
        }
    }
    pthread_mutex_unlock(&write_lock);
    return ok;
}

void scan_probe_end(uint64_t addr, size_t len) {
    pthread_mutex_lock(&write_lock);
    for (int i = 0; i < PROBE_SLOTS; i++) {
        if (probe_slots[i].active && probe_slots[i].addr == addr &&
            probe_slots[i].len == len) {
            probe_slots[i] = (ProbeSlot){0, 0, 0};
            break;
        }
    }
    pthread_mutex_unlock(&write_lock);
}

/* 调用方持 write_lock。成功必须完整写入且逐块回读一致。 */
static WriteStatus write_bytes_impl(uint64_t addr, const void *data, size_t len,
                            const ScanMapsView *cached, const void *expected) {
    if (!data || !len) return 0;
    if (addr > UINTPTR_MAX || len - 1 > UINTPTR_MAX - addr) return 0;
    if (expected) {
        if (!probe_owned_locked(addr, len)) return 0;
    } else {
        if (probe_overlap_locked(addr, len)) return 0;
    }
    if (cached) {
        if (!maps_cover(cached->regs, cached->count, addr, len, 1) &&
            (!cached->truncated || !scan_access(addr, len, 1))) return WRITE_NONE;
    } else {
        if (!scan_access(addr, len, 1)) return 0;
    }
    if (expected) {
        uint8_t current_bytes[8];
        if (len > sizeof current_bytes || !ce2_vm_read(addr, current_bytes, len)) return WRITE_NONE;
        if (memcmp(current_bytes, expected, len)) return WRITE_CONFLICT;
    }
    if (ce2_vm_read_disabled()) return WRITE_NONE;
    size_t written = ce2_vm_write(addr, data, len);
    if (!written) return WRITE_NONE;
    if (written != len) return WRITE_PARTIAL;
    for (size_t off = 0; off < len; ) {
        size_t chunk = len - off > 256 ? 256 : len - off;
        uint8_t tmp[256];
        if (!ce2_vm_read(addr + off, tmp, chunk)) return WRITE_UNVERIFIED;
        if (memcmp(tmp, (const uint8_t *)data + off, chunk)) return WRITE_UNVERIFIED;
        off += chunk;
    }
    return WRITE_OK;
}

static int encode_value(int type, double value, uint8_t bytes[8]) {
    Ce2Mem expected;
    ce2_mem_view(&expected, 0, bytes, 8);
    if (!valid(type) || (type == CE2_TYPE_I64 && value >= 0x1p63) ||
        !ce2_engine_write(&expected, 0, type, value)) return 0;
    return 1;
}

int scan_write_bytes(uint64_t addr, const void *data, size_t len) {
    pthread_mutex_lock(&write_lock);
    int ok = write_bytes_impl(addr, data, len, NULL, NULL) == WRITE_OK;
    pthread_mutex_unlock(&write_lock);
    return ok;
}

WriteStatus scan_probe_write(uint64_t addr, const void *expected, const void *data, size_t len) {
    pthread_mutex_lock(&write_lock);
    WriteStatus ok = expected ? write_bytes_impl(addr, data, len, NULL, expected) : WRITE_NONE;
    pthread_mutex_unlock(&write_lock);
    return ok;
}

int scan_write(uint64_t addr, int type, double value) {
    uint8_t bytes[8] = {0};
    if (!encode_value(type, value, bytes)) return 0;
    int size = ce2_type_size(type);
    if (scan_is_big_endian() && size > 1) reverse_bytes(bytes, size);
    return scan_write_bytes(addr, bytes, (size_t)size);
}

int scan_write_long(uint64_t addr, int type, int64_t value) {
    uint8_t bytes[8];
    Ce2Mem expected;
    ce2_mem_view(&expected, 0, bytes, 8);
    if (!ce2_engine_write_long(&expected, 0, type, value)) return 0;
    int size = ce2_type_size(type);
    if (scan_is_big_endian() && size > 1) reverse_bytes(bytes, size);
    return scan_write_bytes(addr, bytes, (size_t)size);
}

int scan_write_cached(uint64_t addr, int type, uint64_t bits, const ScanMapsView *maps) {
    if (!valid(type)) return 0;
    int size = ce2_type_size(type);
    uint8_t bytes[8];
    memcpy(bytes, &bits, 8);
    if (scan_is_big_endian() && size > 1) reverse_bytes(bytes, size);
    pthread_mutex_lock(&write_lock);
    int ok = write_bytes_impl(addr, bytes, (size_t)size, maps, NULL) == WRITE_OK;
    pthread_mutex_unlock(&write_lock);
    return ok;
}

int scan_read_cached(uint64_t addr, int type, uint64_t *raw_out, const ScanMapsView *maps) {
    if (!valid(type) || !raw_out) return 0;
    int size = ce2_type_size(type);
    if (maps) {
        if (!maps_cover(maps->regs, maps->count, addr, (size_t)size, 0) &&
            (!maps->truncated || !scan_access(addr, (size_t)size, 0))) return 0;
    } else {
        if (!scan_access(addr, (size_t)size, 0)) return 0;
    }
    uint8_t bytes[8] = {0};
    if (!ce2_vm_read(addr, bytes, (size_t)size)) return 0;
    if (scan_is_big_endian() && size > 1) reverse_bytes(bytes, size);
    Ce2Mem m;
    ce2_mem_view(&m, 0, bytes, size);
    *raw_out = ce2_mem_read_raw(&m, 0, size);
    return 1;
}

int scan_can_write(uint64_t addr, int type) {
    if (!valid(type)) return 0;
    size_t len = (size_t)ce2_type_size(type);
    if (!addr || addr > UINTPTR_MAX || len - 1 > UINTPTR_MAX - addr) return 0;
    pthread_mutex_lock(&write_lock);
    int ok = !probe_overlap_locked(addr, len) && !ce2_vm_degraded() && scan_access(addr, len, 1);
    pthread_mutex_unlock(&write_lock);
    return ok;
}

static int append(Session *s, Ce2Engine *e, Ce2Mem *m, int *err) {
    // Bound candidate storage before Android's low-memory killer intervenes.
    if (e->n > HIT_LIMIT - s->n) {
        *err = SCAN_ERR_HIT_LIMIT;
        return 0;
    }
    if (s->n + e->n > s->cap) {
        size_t cap = s->cap ? s->cap : 256;
        while (cap < s->n + e->n) cap *= 2;
        if (cap > HIT_LIMIT) cap = HIT_LIMIT;
        Hit *p = realloc(s->hits, cap * sizeof *p);
        if (!p) {
            *err = SCAN_ERR_OOM;
            return 0;
        }
        s->hits = p;
        s->cap = cap;
    }
    for (size_t i = 0; i < e->n; i++)
        s->hits[s->n++] = (Hit){ce2_engine_abs_at(e, m, i), e->raws[i] ^ RAW_MASK};
    return 1;
}

static int append_with_first(Session *s, Ce2Engine *e, Ce2Mem *m,
                             size_t begin, size_t end, int *err) {
    if (e->n > HIT_LIMIT - s->n) {
        *err = SCAN_ERR_HIT_LIMIT;
        return 0;
    }
    if (s->n + e->n > s->cap) {
        size_t cap = s->cap ? s->cap : 256;
        while (cap < s->n + e->n) cap *= 2;
        if (cap > HIT_LIMIT) cap = HIT_LIMIT;
        Hit *p = realloc(s->hits, cap * sizeof *p);
        if (!p) { *err = SCAN_ERR_OOM; return 0; }
        s->hits = p;
        uint64_t *fp = realloc(s->first_masked, cap * sizeof *fp);
        if (!fp) { *err = SCAN_ERR_OOM; return 0; }
        s->first_masked = fp;
        s->cap = cap;
    }
    size_t cur = begin;
    for (size_t i = 0; i < e->n; i++) {
        uint64_t abs_a = ce2_engine_abs_at(e, m, i);
        while (cur < end && current.hits[cur].addr < abs_a) cur++;
        uint64_t fm = (cur < end && current.hits[cur].addr == abs_a && current.first_masked)
            ? current.first_masked[cur]
            : (e->raws[i] ^ RAW_MASK);
        s->hits[s->n] = (Hit){abs_a, e->raws[i] ^ RAW_MASK};
        s->first_masked[s->n] = fm;
        s->n++;
    }
    return 1;
}

static int filter(Ce2Engine *e, Ce2Mem *m, size_t *cursor, int mode, double v, double high,
                  const int64_t *args, uint64_t xor_delta, size_t *begin_out, size_t *end_out, int *err) {
    size_t i = *cursor;
    while (i < current.n && current.hits[i].addr < m->base) i++;
    size_t begin = i;
    while (i < current.n && current.hits[i].addr <= m->base + (uint64_t)m->len - (uint64_t)e->size) i++;
    *cursor = i;
    if (begin_out) *begin_out = begin;
    if (end_out) *end_out = i;
    if (begin == i) return 1;
    e->cap = e->n = i - begin;
    e->offs = malloc(e->n * sizeof *e->offs);
    e->raws = malloc(e->n * sizeof *e->raws);
    if (!e->offs || !e->raws) {
        *err = SCAN_ERR_OOM;
        return 0;
    }
    for (size_t j = 0; j < e->n; j++) {
        Hit h = current.hits[begin + j];
        e->offs[j] = (int64_t)(h.addr - m->base);
        e->raws[j] = h.masked ^ RAW_MASK;
    }
    int64_t rc;
    if (mode == CE2_XOR_EXACT) rc = ce2_engine_next_xor(e, m, xor_delta);
    else if (mode == CE2_BETWEEN) rc = ce2_engine_next_between(e, m, v, high);
    else if (args) rc = ce2_engine_next_long(e, m, mode, args[0]);
    else rc = ce2_engine_next(e, m, mode, v);
    if (rc < 0) {
        *err = SCAN_ERR_OOM;
        return 0;
    }
    return 1;
}

/* ---------- T_ALL (i16 / i32 / f32 联合扫描) 与大端序扫描辅助 ---------- */

static int append_item(Session *s, uint64_t addr, uint64_t raw, int with_type, uint8_t hit_type,
                       int with_first, uint64_t first_masked, int *err) {
    if (s->n >= HIT_LIMIT) {
        *err = SCAN_ERR_HIT_LIMIT;
        return 0;
    }
    if (s->n == s->cap) {
        size_t cap = s->cap ? s->cap * 2 : 256;
        if (cap > HIT_LIMIT) cap = HIT_LIMIT;
        Hit *hp = realloc(s->hits, cap * sizeof *hp);
        if (!hp) { *err = SCAN_ERR_OOM; return 0; }
        s->hits = hp;
        if (with_type) {
            uint8_t *tp = realloc(s->types, cap * sizeof *tp);
            if (!tp) { *err = SCAN_ERR_OOM; return 0; }
            s->types = tp;
        }
        if (with_first) {
            uint64_t *fp = realloc(s->first_masked, cap * sizeof *fp);
            if (!fp) { *err = SCAN_ERR_OOM; return 0; }
            s->first_masked = fp;
        }
        s->cap = cap;
    }
    s->hits[s->n] = (Hit){addr, raw ^ RAW_MASK};
    if (with_type) s->types[s->n] = hit_type;
    if (with_first) s->first_masked[s->n] = first_masked;
    s->n++;
    return 1;
}

static uint64_t load_raw_bytes(const uint8_t *p, int size, int big_endian) {
    Ce2Mem m;
    ce2_mem_view(&m, 0, (uint8_t *)p, size);
    uint64_t raw = ce2_mem_read_raw(&m, 0, size);
    if (big_endian && size > 1) raw = bswap_raw(raw, size);
    return raw;
}

static int int_bounds_from_double(double low, double high, int64_t *lo_out, int64_t *hi_out) {
    if (isnan(low) || isnan(high) || low > high) return 0;
    double cl = ceil(low);
    double fh = floor(high);
    if (cl > fh || cl >= 9223372036854775808.0 || fh < -9223372036854775808.0) return 0;
    *lo_out = (cl <= -9223372036854775808.0) ? INT64_MIN : (int64_t)cl;
    *hi_out = (fh >= 9223372036854775808.0) ? INT64_MAX : (int64_t)fh;
    return *lo_out <= *hi_out;
}

static int all_match_typed(int ht, uint64_t raw, int mode, double v1, double v2, const int64_t *args) {
    double d1 = args ? (double)args[0] : v1;
    double d2 = args ? (double)args[1] : v2;
    if (ht == CE2_TYPE_F32) {
        float f = (float)ce2_type_as_double(raw, CE2_TYPE_F32);
        if (isnan(f)) return 0;
        if (mode == CE2_EXACT) {
            if (!isfinite(d1) || fabs(d1) > (double)FLT_MAX) return 0;
            return fabsf(f - (float)d1) <= 1e-4f;
        }
        if (mode == CE2_BETWEEN) {
            if (isnan(d1) || isnan(d2) || d1 > d2) return 0;
            return f >= (float)d1 && f <= (float)d2;
        }
        if (mode == CE2_GT) return !isnan(d1) && f > (float)d1;
        if (mode == CE2_LT) return !isnan(d1) && f < (float)d1;
        return 0;
    }
    int is16 = (ht == CE2_TYPE_I16);
    int64_t s = ce2_type_signed(raw, ht);
    uint64_t u = raw & (is16 ? UINT64_C(0xFFFF) : UINT64_C(0xFFFFFFFF));
    if (mode == CE2_EXACT) {
        int64_t iv;
        if (args) iv = args[0];
        else if (is_exact_int_double(v1)) iv = ce2_jlong(v1);
        else return 0;
        if (is16) {
            if (iv < -32768 || iv > 65535) return 0;
            return u == ((uint64_t)iv & UINT64_C(0xFFFF));
        }
        if (iv < INT64_C(-2147483648) || iv > INT64_C(4294967295)) return 0;
        return u == ((uint64_t)iv & UINT64_C(0xFFFFFFFF));
    }
    if (mode == CE2_BETWEEN) {
        int64_t lo_i = 0, hi_i = 0;
        if (args) {
            if (args[0] > args[1]) return 0;
            lo_i = args[0]; hi_i = args[1];
        } else if (!int_bounds_from_double(v1, v2, &lo_i, &hi_i)) {
            return 0;
        }
        int64_t smax = is16 ? 32767 : INT64_C(2147483647);
        int64_t umax = is16 ? 65535 : INT64_C(4294967295);
        if (lo_i >= 0 && hi_i > smax) {
            if (lo_i > umax) return 0;
            return (int64_t)u >= lo_i && (int64_t)u <= hi_i;
        }
        return s >= lo_i && s <= hi_i;
    }
    if (mode == CE2_GT || mode == CE2_LT) {
        if (!args && isnan(v1)) return 0;
        double cmp = args ? (double)args[0] : v1;
        return mode == CE2_GT ? ((double)s > cmp) : ((double)s < cmp);
    }
    return 0;
}

static int all_keep_typed(int ht, uint64_t raw, uint64_t prev_raw,
                          int mode, double v, double high, const int64_t *args) {
    if (mode == CE2_EXACT || mode == CE2_BETWEEN) {
        return all_match_typed(ht, raw, mode, v, high, args);
    }
    if (ht == CE2_TYPE_F32) {
        float dd = (float)ce2_type_as_double(raw, CE2_TYPE_F32);
        float pp = (float)ce2_type_as_double(prev_raw, CE2_TYPE_F32);
        int dNaN = isnan(dd), pNaN = isnan(pp);
        if (dNaN || pNaN) {
            if (mode == CE2_CHANGED) return dNaN != pNaN;
            if (mode == CE2_SAME) return dNaN == pNaN;
            return 0;
        }
        double a = args ? (double)args[0] : v;
        double tol = fabs(a) * 1e-6;
        if (tol < 1e-6) tol = 1e-6;
        switch (mode) {
            case CE2_CHANGED: return dd != pp;
            case CE2_SAME:    return dd == pp;
            case CE2_UP:      return dd > pp;
            case CE2_DOWN:    return dd < pp;
            case CE2_INC_BY:  return isfinite(a) && fabs((double)dd - (double)pp - (double)(float)a) <= tol;
            case CE2_DEC_BY:  return isfinite(a) && fabs((double)pp - (double)dd - (double)(float)a) <= tol;
            default:          return 0;
        }
    }
    int64_t d = ce2_type_signed(raw, ht);
    int64_t p = ce2_type_signed(prev_raw, ht);
    switch (mode) {
        case CE2_CHANGED: return d != p;
        case CE2_SAME:    return d == p;
        case CE2_UP:      return d > p;
        case CE2_DOWN:    return d < p;
        case CE2_INC_BY:
        case CE2_DEC_BY: {
            int64_t a;
            if (args) a = args[0];
            else if (is_exact_int_double(v)) a = ce2_jlong(v);
            else return 0;
            return (mode == CE2_INC_BY) ? (d - p == a) : (p - d == a);
        }
        default: return 0;
    }
}

static int scan_all_first_span(Session *out, const uint8_t *data, uint64_t m_base,
                               uint64_t span_len, uint64_t own_end_abs, int align, int big_endian,
                               int mode, double v1, double v2, const int64_t *args, int *err) {
    uint64_t step_a = align > 0 ? (uint64_t)align : 1u;
    for (uint64_t off = 0; off < span_len && m_base + off < own_end_abs; off += step_a) {
        uint64_t addr = m_base + off;
        if (span_len - off >= 2u) {
            uint64_t raw16 = load_raw_bytes(data + off, 2, big_endian);
            if (all_match_typed(CE2_TYPE_I16, raw16, mode, v1, v2, args)) {
                if (!append_item(out, addr, raw16, 1, CE2_TYPE_I16, 0, 0, err)) return 0;
            }
        }
        if (span_len - off >= 4u) {
            uint64_t raw32 = load_raw_bytes(data + off, 4, big_endian);
            if (all_match_typed(CE2_TYPE_I32, raw32, mode, v1, v2, args)) {
                if (!append_item(out, addr, raw32, 1, CE2_TYPE_I32, 0, 0, err)) return 0;
            }
            if (all_match_typed(CE2_TYPE_F32, raw32, mode, v1, v2, args)) {
                if (!append_item(out, addr, raw32, 1, CE2_TYPE_F32, 0, 0, err)) return 0;
            }
        }
    }
    return 1;
}

static int filter_all_span(Session *out, const uint8_t *data, uint64_t m_base,
                           uint64_t span_len, uint64_t own_end_abs, size_t *cursor, int big_endian,
                           int mode, double v, double high, const int64_t *args, int *err) {
    size_t i = *cursor;
    int keep_first = (current.first_masked != NULL);
    while (i < current.n && current.hits[i].addr < m_base) i++;
    while (i < current.n && current.hits[i].addr < own_end_abs) {
        uint64_t addr = current.hits[i].addr;
        uint8_t ht = current.types ? current.types[i] : (uint8_t)current.type;
        int w = ce2_type_size(ht);
        if (addr - m_base + (uint64_t)w > span_len) break;
        uint64_t cur_raw = load_raw_bytes(data + (addr - m_base), w, big_endian);
        uint64_t prev_raw = current.hits[i].masked ^ RAW_MASK;
        if (all_keep_typed(ht, cur_raw, prev_raw, mode, v, high, args)) {
            uint64_t fm = keep_first ? current.first_masked[i] : 0;
            if (!append_item(out, addr, cur_raw, 1, ht, keep_first, fm, err)) return 0;
        }
        i++;
    }
    *cursor = i;
    return 1;
}

static int be_diff_eq(int64_t a, int64_t b, int64_t expected) {
    if ((b > 0 && a < INT64_MIN + b) || (b < 0 && a > INT64_MAX + b)) return 0;
    return a - b == expected;
}

static int be_match_raw(int type, uint64_t raw, int mode, double v1, double v2, const int64_t *args) {
    if (mode == CE2_UNKNOWN || mode == CE2_XOR_EXACT) return 1;
    if (ce2_type_is_float(type)) {
        double d = ce2_type_as_double(raw, type);
        double a = ce2_type_round_for(v1, type);
        double b = ce2_type_round_for(v2, type);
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
    if (!args && (!is_exact_int_double(v1) || (mode == CE2_BETWEEN && !is_exact_int_double(v2))))
        return 0;
    int64_t a = args ? args[0] : ce2_jlong(v1);
    int64_t b = args ? args[1] : ce2_jlong(v2);
    switch (mode) {
        case CE2_EXACT:   return s == a;
        case CE2_GT:      return s > a;
        case CE2_LT:      return s < a;
        case CE2_BETWEEN: return s >= a && s <= b;
        default:          return 0;
    }
}

static int be_keep_raw(int type, uint64_t raw, uint64_t prev_raw,
                       int mode, double v, double high, const int64_t *args, uint64_t xor_delta) {
    if (mode == CE2_XOR_EXACT) {
        uint64_t mask = ce2_type_mask(type);
        return ((raw ^ prev_raw) & mask) == (xor_delta & mask);
    }
    if (mode == CE2_BETWEEN) {
        if (ce2_type_is_float(type)) {
            double d = ce2_type_as_double(raw, type);
            double a = ce2_type_round_for(v, type);
            double b = ce2_type_round_for(high, type);
            return !isnan(d) && d >= a && d <= b;
        }
        int64_t lo_i = 0, hi_i = 0;
        if (!int_bounds_from_double(v, high, &lo_i, &hi_i)) return 0;
        int64_t s = ce2_type_signed(raw, type);
        return s >= lo_i && s <= hi_i;
    }
    if (ce2_type_is_float(type)) {
        double dd = ce2_type_as_double(raw, type);
        double pp = ce2_type_as_double(prev_raw, type);
        double a = v;
        int dNaN = isnan(dd), pNaN = isnan(pp);
        if (dNaN || pNaN) {
            if (mode == CE2_CHANGED) return dNaN != pNaN;
            if (mode == CE2_SAME) return dNaN == pNaN;
            return 0;
        }
        if (type == CE2_TYPE_F32) {
            dd = (double)(float)dd;
            pp = (double)(float)pp;
            a = (double)(float)a;
        }
        double tol = fabs(a) * 1e-6;
        if (tol < 1e-6) tol = 1e-6;
        switch (mode) {
            case CE2_EXACT:   return dd == a;
            case CE2_CHANGED: return dd != pp;
            case CE2_SAME:    return dd == pp;
            case CE2_UP:      return dd > pp;
            case CE2_DOWN:    return dd < pp;
            case CE2_INC_BY:  return fabs(dd - pp - a) <= tol;
            case CE2_DEC_BY:  return fabs(pp - dd - a) <= tol;
            default:          return 0;
        }
    }
    int64_t d = ce2_type_signed(raw, type);
    int64_t p = ce2_type_signed(prev_raw, type);
    int64_t a = args ? args[0] : ce2_jlong(v);
    switch (mode) {
        case CE2_EXACT:   return d == a;
        case CE2_CHANGED: return d != p;
        case CE2_SAME:    return d == p;
        case CE2_UP:      return d > p;
        case CE2_DOWN:    return d < p;
        case CE2_INC_BY:  return be_diff_eq(d, p, a);
        case CE2_DEC_BY:  return be_diff_eq(p, d, a);
        default:          return 0;
    }
}

static int scan_be_first_span(Session *out, const uint8_t *data, uint64_t m_base,
                              uint64_t span_len, int type, int align,
                              int mode, double v1, double v2, const int64_t *args, int *err) {
    int size = ce2_type_size(type);
    uint64_t step_a = align > 0 ? (uint64_t)align : 1u;
    for (uint64_t off = 0; off + (uint64_t)size <= span_len; off += step_a) {
        uint64_t raw = load_raw_bytes(data + off, size, 1);
        if (!be_match_raw(type, raw, mode, v1, v2, args)) continue;
        if (!append_item(out, m_base + off, raw, 0, 0, 0, 0, err)) return 0;
    }
    return 1;
}

static int filter_be_span(Session *out, const uint8_t *data, uint64_t m_base,
                          uint64_t span_len, size_t *cursor, int type,
                          int mode, double v, double high, const int64_t *args,
                          uint64_t xor_delta, int *err) {
    int size = ce2_type_size(type);
    size_t i = *cursor;
    int keep_first = (current.first_masked != NULL);
    while (i < current.n && current.hits[i].addr < m_base) i++;
    while (i < current.n && current.hits[i].addr <= m_base + span_len - (uint64_t)size) {
        uint64_t addr = current.hits[i].addr;
        uint64_t cur_raw = load_raw_bytes(data + (addr - m_base), size, 1);
        uint64_t prev_raw = current.hits[i].masked ^ RAW_MASK;
        if (be_keep_raw(type, cur_raw, prev_raw, mode, v, high, args, xor_delta)) {
            uint64_t fm = keep_first ? current.first_masked[i] : 0;
            if (!append_item(out, addr, cur_raw, 0, 0, keep_first, fm, err)) return 0;
        }
        i++;
    }
    *cursor = i;
    return 1;
}

static int64_t run(int next, int type, int align, int mode, double v, double high,
                   const int64_t *args, const uint8_t *pat, const uint8_t *mask, int width) {
    uint64_t gen = begin_scan();
    if (!gen) return -1;

    int eff_type = type;
    int eff_align = align;
    int eff_be = 0;
    int scan_scope = SCAN_SCOPE_ALL;
    uint64_t scan_range_start = 0, scan_range_end = 0;
    int prev_xor_active = 0;
    uint64_t prev_xor_plain_masked = 0;
    int prev_xor_round = 0;
    int prev_incomplete = 0;

    pthread_mutex_lock(&state_lock);
    if (next) {
        if (mode == CE2_XOR_EXACT) {
            if (!current.xor_active || ce2_type_is_float(current.type) || !args ||
                args[0] < ce2_type_min(current.type) || args[0] > ce2_type_max(current.type)) {
                state.last_error = SCAN_ERR_INVALID;
                finish_locked(gen);
                pthread_mutex_unlock(&state_lock);
                return -1;
            }
        }
        if (!current.n) {
            state.last_error = SCAN_ERR_NONE;
            finish_locked(gen);
            pthread_mutex_unlock(&state_lock);
            return 0;
        }
        eff_type = current.type;
        eff_align = current.align;
        eff_be = current.big_endian;
        prev_xor_active = current.xor_active;
        prev_xor_plain_masked = current.xor_plain_masked;
        prev_xor_round = current.xor_round;
        prev_incomplete = current.incomplete;
    } else {
        scan_scope = state.scope;
        scan_range_start = state.scope_start;
        scan_range_end = state.scope_end;
        eff_be = pat ? 0 : state.big_endian;
    }
    pthread_mutex_unlock(&state_lock);

    Session out = {.type = eff_type, .align = eff_align, .incomplete = prev_incomplete, .big_endian = eff_be};
    uint64_t xor_delta = 0;
    int err = SCAN_ERR_OOM;
    FILE *maps = NULL;
    uint8_t *snap = NULL;
    ce2apk_region r;
    size_t cursor = 0;
    int is_all = (eff_type == CE2_TYPE_ALL);
    int size = pat ? width : (is_all ? 4 : ce2_type_size(eff_type));
    int min_size = is_all ? 2 : size;
    int last = 0;
    uint64_t total = 0, done = 0;
    size_t skipped_blocks = 0;
    char first_skipped[CE2APK_NAME_LEN] = {0};

    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) { err = SCAN_ERR_INVALID; goto fail; }
    if (is_all && (mode == CE2_XOR_EXACT || mode == CE2_UNKNOWN)) {
        err = SCAN_ERR_INVALID;
        goto fail;
    }
    if (args && ce2_type_is_float(eff_type)) { err = SCAN_ERR_INVALID; goto fail; }
    if (mode == CE2_XOR_EXACT &&
        (is_all || ce2_type_is_float(eff_type) || !args ||
         args[0] < ce2_type_min(eff_type) || args[0] > ce2_type_max(eff_type))) {
        err = SCAN_ERR_INVALID;
        goto fail;
    }
    if (next && mode == CE2_BETWEEN && (isnan(v) || isnan(high))) {
        err = SCAN_ERR_INVALID;
        goto fail;
    }
    if (next && !args && !is_all && mode != CE2_BETWEEN) {
        int is_delta = (mode == CE2_INC_BY || mode == CE2_DEC_BY);
        if (!ce2_type_is_float(eff_type)) {
            if ((mode == CE2_EXACT || is_delta) && !is_exact_int_double(v)) {
                err = SCAN_ERR_INVALID;
                goto fail;
            }
        } else if (is_delta && (!isfinite(v) || (eff_type == CE2_TYPE_F32 && fabs(v) > FLT_MAX))) {
            err = SCAN_ERR_INVALID;
            goto fail;
        }
    }
    if (next && !args && is_all) {
        int is_delta = (mode == CE2_INC_BY || mode == CE2_DEC_BY);
        if ((mode == CE2_EXACT && isnan(v)) || (is_delta && !isfinite(v))) {
            err = SCAN_ERR_INVALID;
            goto fail;
        }
    }

    if (!next && mode == CE2_XOR_EXACT) {
        out.xor_active = 1;
        out.xor_plain_masked = (uint64_t)args[0] ^ RAW_MASK;
        out.xor_round = 0;
    } else if (next && mode == CE2_XOR_EXACT) {
        uint64_t old_plain = prev_xor_plain_masked ^ RAW_MASK;
        uint64_t new_plain = (uint64_t)args[0];
        xor_delta = (new_plain ^ old_plain) & ce2_type_mask(eff_type);
        out.xor_active = 1;
        out.xor_plain_masked = new_plain ^ RAW_MASK;
        out.xor_round = prev_xor_round + 1;
    } else if (next && mode == CE2_SAME && prev_xor_active) {
        out.xor_active = 1;
        out.xor_plain_masked = prev_xor_plain_masked;
        out.xor_round = prev_xor_round;
    }

    maps = fopen("/proc/self/maps", "r");
    if (!maps) { err = SCAN_ERR_OOM; goto fail; }
    while (region(maps, &r, scan_scope, scan_range_start, scan_range_end)) {
        if (is_cancelled(gen)) { err = SCAN_ERR_CANCELLED; goto fail; }
        total += r.end - r.start;
    }
    if (ferror(maps) || fseek(maps, 0, SEEK_SET)) { err = SCAN_ERR_OOM; goto fail; }
    if (!next && total == 0 &&
        (scan_scope == SCAN_SCOPE_RANGE ||
         scan_scope == SCAN_SCOPE_EMU_SMALL ||
         scan_scope == SCAN_SCOPE_EMU_MED ||
         scan_scope == SCAN_SCOPE_EMU_LARGE)) {
        err = SCAN_ERR_EMPTY_RANGE;
        goto fail;
    }

    // Keep batches aligned relative to the VMA and overlap only trailing bytes.
    // Bound worst-case comparisons for long wildcard prefixes.
    const uint64_t batch = size > 32 ? (8u * 1024 * 1024) / (uint64_t)size
                                     : 256 * 1024;
    uint64_t step = align > (int)batch ? (uint64_t)align : batch / (uint64_t)align * (uint64_t)align;
    size_t snap_cap = (size_t)(batch + (uint64_t)size + 1);
    snap = malloc(snap_cap);
    if (!snap) { err = SCAN_ERR_OOM; goto fail; }

    while ((!next || cursor < current.n) &&
           region(maps, &r, scan_scope, scan_range_start, scan_range_end)) {
        if (!next && !pat && align > 1) {
            uint64_t rem = r.start % (uint64_t)align;
            if (rem != 0) {
                uint64_t add = (uint64_t)align - rem;
                if (r.end - r.start <= add) continue;
                r.start += add;
            }
        }
        for (uint64_t base = r.start; r.end - base >= (uint64_t)min_size; ) {
            if (is_cancelled(gen)) { err = SCAN_ERR_CANCELLED; goto fail; }
            int pct = total && done < total ? (int)(100.0 * (double)done / (double)total) : 100;
            if (pct != last) {
                set_progress(gen, pct);
                last = pct;
            }
            uint64_t rem_bytes = r.end - base;
            done += step < rem_bytes ? step : rem_bytes;
            uint64_t own_len = step < rem_bytes ? step : rem_bytes;
            uint64_t own_end_abs = base + own_len;
            uint64_t len = step > batch ? (uint64_t)size : step + (uint64_t)size - 1;
            if (len > rem_bytes) len = rem_bytes;
            if (!next || (cursor < current.n && current.hits[cursor].addr < base + len)) {
                // Retry a failed snapshot page by page. Scan each contiguous readable
                // span once, preserving alignment and cross-page matches.
                int retry = !ce2_vm_read(base, snap, (size_t)len);
                uint64_t pos = 0;
                while (pos < len) {
                    uint64_t start = pos, end = pos;
                    if (!retry) end = pos = len;
                    while (pos < len) {
                        uint64_t chunk = (uint64_t)page_size - (base + pos) % (uint64_t)page_size;
                        if (chunk > len - pos) chunk = len - pos;
                        int readable = ce2_vm_read(base + pos, snap + pos, (size_t)chunk);
                        pos += chunk;
                        if (!readable) {
                            out.incomplete = 1;
                            skipped_blocks++;
                            if (!first_skipped[0])
                                snprintf(first_skipped, sizeof first_skipped, "%s",
                                         r.name[0] ? r.name : "<anon>");
                            break;
                        }
                        end = pos;
                    }
                    if (!next && !pat && align > 1) {
                        uint64_t rem = (base + start) % (uint64_t)align;
                        if (rem != 0) {
                            uint64_t add = (uint64_t)align - rem;
                            if (end - start <= add) continue;
                            start += add;
                        }
                    } else if (align > 1) {
                        uint64_t rem = start % (uint64_t)align;
                        if (rem != 0) {
                            uint64_t add = (uint64_t)align - rem;
                            if (end - start <= add) continue;
                            start += add;
                        }
                    }
                    if (end - start < (uint64_t)min_size) continue;
                    if (next && cursor < current.n && current.hits[cursor].addr < base + start) {
                        out.incomplete = 1;
                        skipped_blocks++;
                        if (!first_skipped[0])
                            snprintf(first_skipped, sizeof first_skipped, "%s",
                                     r.name[0] ? r.name : "<unmapped>");
                    }
                    if (is_all) {
                        int ok = next
                            ? filter_all_span(&out, snap + start, base + start, end - start,
                                              own_end_abs, &cursor, eff_be, mode, v, high, args, &err)
                            : scan_all_first_span(&out, snap + start, base + start, end - start,
                                                  own_end_abs, align, eff_be, mode, v, high, args, &err);
                        if (!ok) goto fail;
                        continue;
                    }
                    if (eff_be && !pat && size > 1) {
                        int ok = next
                            ? filter_be_span(&out, snap + start, base + start, end - start,
                                             &cursor, eff_type, mode, v, high, args, xor_delta, &err)
                            : scan_be_first_span(&out, snap + start, base + start, end - start,
                                                 eff_type, align, mode, v, high, args, &err);
                        if (!ok) goto fail;
                        continue;
                    }
                    Ce2Mem m;
                    Ce2Engine e;
                    ce2_mem_view(&m, base + start, snap + start, (int64_t)(end - start));
                    ce2_engine_init(&e, eff_type, align);
                    int ok;
                    size_t f_begin = 0, f_end = 0;
                    if (next) ok = filter(&e, &m, &cursor, mode, v, high, args, xor_delta, &f_begin, &f_end, &err);
                    else if (pat) {
                        ok = ce2_engine_first_bytes(&e, &m, pat, mask, size) >= 0;
                        if (!ok) err = SCAN_ERR_OOM;
                        // Core byte hits carry zero. Keep the leading byte for scanNext.
                        if (ok)
                            for (size_t j = 0; j < e.n; j++) e.raws[j] = m.data[e.offs[j]];
                    } else if (args) {
                        ok = ce2_engine_first_long(&e, &m, mode, args[0], args[1]) >= 0;
                        if (!ok) err = SCAN_ERR_OOM;
                    } else {
                        ok = ce2_engine_first(&e, &m, mode, v, high) >= 0;
                        if (!ok) err = SCAN_ERR_OOM;
                    }
                    if (ok) {
                        if (next && current.first_masked)
                            ok = append_with_first(&out, &e, &m, f_begin, f_end, &err);
                        else
                            ok = append(&out, &e, &m, &err);
                    }
                    if (e.raws) {
                        volatile uint64_t *p = e.raws;
                        for (size_t j = 0; j < e.n; j++) p[j] = 0;
                    }
                    ce2_engine_dispose(&e);
                    if (!ok) goto fail;
                }
            }
            if (rem_bytes <= step) break;
            base += step;
        }
    }
    if (ferror(maps)) { err = SCAN_ERR_OOM; goto fail; }
    fclose(maps);
    maps = NULL;
    free(snap);
    snap = NULL;

    /* 为合理规模（<= 2M）的首次扫描或缩小后的首轮建立首值快照。 */
    if (!out.first_masked && out.n > 0 && out.n <= FIRST_VAL_LIMIT) {
        out.first_masked = malloc(out.n * sizeof *out.first_masked);
        if (out.first_masked) {
            for (size_t i = 0; i < out.n; i++) out.first_masked[i] = out.hits[i].masked;
        }
    }

    int64_t result = -1;
    pthread_mutex_lock(&state_lock);
    if (state.generation == gen && state.cancelled) {
        state.last_error = SCAN_ERR_CANCELLED;
        finish_locked(gen);
        pthread_mutex_unlock(&state_lock);
        session_free(&out);
        return -1;
    }
    if (next && cursor < current.n) {
        out.incomplete = 1;
        skipped_blocks++;
        if (!first_skipped[0]) snprintf(first_skipped, sizeof first_skipped, "<unmapped>");
    }
    // 多层撤销栈（最多 8 层）：空结果（或旧 current 为空）不压栈；满 8 层或超总预算时淘汰最老栈底。
    if (current.n) {
        if (undo_depth == UNDO_MAX_DEPTH) {
            session_free(&undo_stack[0]);
            memmove(&undo_stack[0], &undo_stack[1], (UNDO_MAX_DEPTH - 1) * sizeof undo_stack[0]);
            undo_stack[UNDO_MAX_DEPTH - 1] = (Session){0};
            undo_depth--;
        }
        undo_stack[undo_depth++] = current;
        current = (Session){0};
    } else {
        session_free(&current);
    }
    {
        size_t budget = (size_t)HIT_LIMIT * 2u;
        size_t used = out.cap;
        for (int i = 0; i < undo_depth; i++) used += undo_stack[i].cap;
        while (undo_depth > 0 && used > budget) {
            used -= undo_stack[0].cap;
            session_free(&undo_stack[0]);
            if (undo_depth > 1) {
                memmove(&undo_stack[0], &undo_stack[1], (size_t)(undo_depth - 1) * sizeof undo_stack[0]);
            }
            undo_stack[--undo_depth] = (Session){0};
        }
    }
    current = out;
    result = (int64_t)out.n;
    state.last_error = SCAN_ERR_NONE;
    finish_locked(gen);
    pthread_mutex_unlock(&state_lock);
    if (out.incomplete) {
#ifdef __ANDROID__
        __android_log_print(ANDROID_LOG_WARN, "CE2APK",
                            "[scan] incomplete results: skipped=%zu first=%s",
                            skipped_blocks, first_skipped[0] ? first_skipped : "<unknown>");
#else
        fprintf(stderr, "[scan] incomplete results: skipped=%zu first=%s\n",
                skipped_blocks, first_skipped[0] ? first_skipped : "<unknown>");
#endif
    }
    return result;

fail:
    if (err == SCAN_ERR_HIT_LIMIT) {
#ifdef __ANDROID__
        __android_log_print(ANDROID_LOG_WARN, "CE2APK",
                            "[scan] hit_limit scope=%d total=%llu align=%d hits=%zu",
                            scan_scope, (unsigned long long)total, eff_align, out.n);
#else
        fprintf(stderr, "[scan] hit_limit scope=%d total=%llu align=%d hits=%zu\n",
                scan_scope, (unsigned long long)total, eff_align, out.n);
#endif
    }
    if (maps) fclose(maps);
    free(snap);
    session_free(&out);
    pthread_mutex_lock(&state_lock);
    state.last_error = err;
    finish_locked(gen);
    pthread_mutex_unlock(&state_lock);
    return -1;
}

int64_t scan_first(int type, int align, int mode, double v, double high) {
    if (!valid_scan_type(type) || ((mode < CE2_EXACT || mode > CE2_UNKNOWN) && mode != CE2_XOR_EXACT)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    if (type == CE2_TYPE_ALL && (mode == CE2_UNKNOWN || mode == CE2_XOR_EXACT)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    if (mode == CE2_XOR_EXACT) {
        if (ce2_type_is_float(type) || !is_exact_int_double(v)) {
            set_last_error(SCAN_ERR_INVALID);
            return -1;
        }
        int64_t iv = ce2_jlong(v);
        return run(0, type, align < 1 ? 1 : align, mode, 0, 0, (int64_t[]){iv, 0}, NULL, NULL, 0);
    }
    return run(0, type, align < 1 ? 1 : align, mode, v, high, NULL, NULL, NULL, 0);
}

int64_t scan_next(int mode, double v) {
    if (mode != CE2_EXACT && mode != CE2_XOR_EXACT && (mode < CE2_CHANGED || mode > CE2_DEC_BY)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    if (mode == CE2_XOR_EXACT) {
        if (!is_exact_int_double(v)) {
            set_last_error(SCAN_ERR_INVALID);
            return -1;
        }
        int64_t iv = ce2_jlong(v);
        return run(1, 0, 1, mode, 0, 0, &iv, NULL, NULL, 0);
    }
    return run(1, 0, 1, mode, v, 0, NULL, NULL, NULL, 0);
}

int64_t scan_next_between(double low, double high) {
    if (isnan(low) || isnan(high)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    return run(1, 0, 1, CE2_BETWEEN, low, high, NULL, NULL, NULL, 0);
}

int64_t scan_first_bytes(const uint8_t *pat, const uint8_t *mask, int len) {
    if (!pat || !mask || len < 1 || len > SCAN_PATTERN_MAX) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    for (int i = 0; i < len; i++)
        if (mask[i]) return run(0, CE2_TYPE_I8, 1, 0, 0, 0, NULL, pat, mask, len);
    set_last_error(SCAN_ERR_INVALID);
    return -1;
}

int64_t scan_first_long(int type, int align, int mode, int64_t v, int64_t high) {
    if (!valid_scan_type(type) || ce2_type_is_float(type) ||
        ((mode < CE2_EXACT || mode > CE2_UNKNOWN) && mode != CE2_XOR_EXACT)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    if (type == CE2_TYPE_ALL && (mode == CE2_UNKNOWN || mode == CE2_XOR_EXACT)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    return run(0, type, align < 1 ? 1 : align, mode, 0, 0, (int64_t[]){v, high}, NULL, NULL, 0);
}

int64_t scan_next_long(int mode, int64_t v) {
    if (mode != CE2_EXACT && mode != CE2_XOR_EXACT && (mode < CE2_CHANGED || mode > CE2_DEC_BY)) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    return run(1, 0, 1, mode, 0, 0, &v, NULL, NULL, 0);
}

/* Android little endian. Separate columns allow runs of zero values to form holes. */
typedef struct {
    uint32_t magic, version, type, align, incomplete, reserved;
    uint64_t count;
} SnapHeader;
_Static_assert(sizeof(SnapHeader) == 32, "snapshot header");
#define SNAP_MAGIC UINT32_C(0x53324543)
#define SNAP_PAGE 4096u
#define SNAP_WORDS (SNAP_PAGE / sizeof(uint64_t))

static size_t raw_offset(size_t n) {
    return (sizeof(SnapHeader) + n * sizeof(uint64_t) + SNAP_PAGE - 1) & ~(size_t)(SNAP_PAGE - 1);
}

static int save_file(const char *path, uint64_t gen) {
    size_t n = current.n, off = raw_offset(n), len = off + n * sizeof(uint64_t);
    char tmp[PATH_MAX];
    if (!valid(current.type) || !current.align || snprintf(tmp, sizeof tmp, "%s.XXXXXX", path) >= (int)sizeof tmp)
        return 0;
    int fd = mkstemp(tmp);
    if (fd < 0) return 0;
    int ok = 0;
    // Reserve written ranges before touching shared pages to catch ENOSPC.
    if (ftruncate(fd, len) || fallocate(fd, 0, 0, off)) goto done;
    uint8_t *map = mmap(NULL, len, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (map == MAP_FAILED) goto done;
    SnapHeader header = {SNAP_MAGIC, 1, current.type, current.align, current.incomplete, 0, n};
    memcpy(map, &header, sizeof header);
    uint64_t *addresses = (uint64_t *)(map + sizeof header);
    uint64_t *values = (uint64_t *)(map + off);
    for (size_t i = 0; i < n;) {
        if (is_cancelled(gen)) goto unmap;
        size_t end = n - i > SNAP_WORDS ? i + SNAP_WORDS : n;
        uint64_t bits = 0;
        for (size_t j = i; j < end; ++j) {
            addresses[j] = current.hits[j].addr;
            bits |= current.hits[j].masked ^ RAW_MASK;
        }
        if (bits) {
            if (fallocate(fd, 0, off + i * 8, (end - i) * 8)) goto unmap;
            for (size_t j = i; j < end; ++j)
                values[j] = current.hits[j].masked ^ RAW_MASK;
        }
        i = end;
    }
    ok = msync(map, len, MS_SYNC) == 0;
unmap:
    munmap(map, len);
done:
    if (close(fd) || !ok || is_cancelled(gen) || rename(tmp, path)) {
        unlink(tmp);
        return 0;
    }
    return 1;
}

// pread avoids SIGBUS if another process truncates the input during validation.
static int load_file(int fd, Session *out, uint64_t gen) {
    struct stat st;
    SnapHeader h;
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) ||
        pread(fd, &h, sizeof h, 0) != sizeof h ||
        h.magic != SNAP_MAGIC || h.version != 1 || h.reserved || h.incomplete > 1 ||
        !valid(h.type) || !h.align || h.align > INT_MAX || h.count > HIT_LIMIT)
        return 0;
    size_t n = h.count, off = raw_offset(n);
    if (st.st_size != (off_t)(off + n * 8)) return 0;
    *out = (Session){.n = n, .cap = n, .type = h.type, .align = h.align, .incomplete = h.incomplete};
    if (n && !(out->hits = malloc(n * sizeof(Hit)))) return 0;
    uint64_t prev = 0;
    int width = ce2_type_size(h.type);
    for (size_t i = 0; i < n; i += SNAP_WORDS) {
        uint64_t addr[SNAP_WORDS], raw[SNAP_WORDS];
        size_t count = n - i > SNAP_WORDS ? SNAP_WORDS : n - i;
        ssize_t bytes = count * 8;
        if (is_cancelled(gen) ||
            pread(fd, addr, bytes, sizeof h + i * 8) != bytes ||
            pread(fd, raw, bytes, off + i * 8) != bytes) return 0;
        for (size_t j = 0; j < count; ++j) {
            if (addr[j] <= prev || addr[j] > UINTPTR_MAX - (width - 1) ||
                (width < 8 && raw[j] >> (width * 8))) return 0;
            out->hits[i + j] = (Hit){addr[j], raw[j] ^ RAW_MASK};
            prev = addr[j];
        }
    }
    return 1;
}

int64_t scan_snapshot(const char *path, int load) {
    if (!path || !*path) {
        set_last_error(SCAN_ERR_INVALID);
        return -1;
    }
    uint64_t gen = begin_scan();
    if (!gen) return -1;
    Session out = {0};
    int ok;
    if (load) {
        int fd = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
        ok = fd >= 0 && load_file(fd, &out, gen);
        if (fd >= 0) close(fd);
    } else {
        ok = save_file(path, gen);
    }
    pthread_mutex_lock(&state_lock);
    if (load && ok && !state.cancelled) {
        session_free(&current);
        undo_clear_locked();
        current = out;
    } else if (load) {
        session_free(&out);
        ok = 0;
    }
    int64_t result = ok ? (int64_t)current.n : -1;
    state.last_error = ok ? SCAN_ERR_NONE : (state.cancelled ? SCAN_ERR_CANCELLED : SCAN_ERR_INVALID);
    finish_locked(gen);
    pthread_mutex_unlock(&state_lock);
    return result;
}

/* ------------------------------------------------------------------ *
 * v0.8.6: 邻域指纹验证 / 地址搬家自动重追 + 1 级指针扫描
 * ------------------------------------------------------------------ */

static int valid_elem_size(int elem_size) {
    return elem_size == 1 || elem_size == 2 || elem_size == 4 || elem_size == 8;
}

static uint64_t elem_size_mask(int elem_size) {
    switch (elem_size) {
        case 1:  return UINT64_C(0xFF);
        case 2:  return UINT64_C(0xFFFF);
        case 4:  return UINT64_C(0xFFFFFFFF);
        default: return UINT64_MAX;
    }
}

static int validate_anchor_args(int elem_size,
                                const uint8_t *pre, size_t pre_len,
                                const uint8_t *post, size_t post_len,
                                uint32_t *max_nz_out, uint32_t *max_ctx_out) {
    if (!valid_elem_size(elem_size)) return 0;
    if (pre_len > SCAN_ANCHOR_MAX_CTX || post_len > SCAN_ANCHOR_MAX_CTX) return 0;
    if (pre_len + post_len < 4) return 0;
    if ((pre_len > 0 && !pre) || (post_len > 0 && !post)) return 0;
    uint32_t max_nz = 0, max_ctx = 0;
    for (size_t i = 0; i < pre_len; i++) {
        if (pre[i] != 0) { max_nz += 4; max_ctx += 4; }
        else { max_ctx += 1; }
    }
    for (size_t i = 0; i < post_len; i++) {
        if (post[i] != 0) { max_nz += 4; max_ctx += 4; }
        else { max_ctx += 1; }
    }
    *max_nz_out = max_nz;
    *max_ctx_out = max_ctx;
    return 1;
}

int scan_verify_anchor(uint64_t addr, int elem_size,
                       const uint8_t *pre, size_t pre_len,
                       const uint8_t *post, size_t post_len) {
    uint32_t max_nz = 0, max_ctx = 0;
    if (!validate_anchor_args(elem_size, pre, pre_len, post, post_len, &max_nz, &max_ctx))
        return 0;
    if (!addr || addr > UINTPTR_MAX || pre_len > addr) return 0;
    uint64_t win_start = addr - pre_len;
    size_t total_len = pre_len + (size_t)elem_size + post_len;
    if (total_len - 1 > UINTPTR_MAX - win_start) return 0;
    if (!scan_access(win_start, total_len, 0)) return 0;

    uint8_t buf[SCAN_ANCHOR_MAX_CTX * 2 + 8];
    if (!ce2_vm_read(win_start, buf, total_len)) return 0;

    uint32_t nz = 0, ctx = 0;
    for (size_t i = 0; i < pre_len; i++) {
        if (buf[i] == pre[i]) {
            if (pre[i] != 0) { nz += 4; ctx += 4; }
            else { ctx += 1; }
        }
    }
    const uint8_t *p_post = buf + pre_len + (size_t)elem_size;
    for (size_t i = 0; i < post_len; i++) {
        if (p_post[i] == post[i]) {
            if (post[i] != 0) { nz += 4; ctx += 4; }
            else { ctx += 1; }
        }
    }
    if (max_nz > 0) {
        return (nz * 4u >= max_nz * 3u) && (ctx * 4u >= max_ctx * 3u);
    }
    return ctx == max_ctx;
}

static int find_scannable_region_for(uint64_t addr, uint64_t *start_out, uint64_t *end_out) {
    if (!addr || addr > UINTPTR_MAX) return 0;
    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) return 0;
    char *line = NULL;
    size_t lcap = 0;
    ce2apk_region r;
    int found = 0;
    while (getline(&line, &lcap, maps) >= 0) {
        if (ce2apk_parse_maps_line(line, &r) || r.end <= addr) continue;
        if (r.start > addr) break;
        if (r.scannable && r.start < r.end && r.end - 1 <= UINTPTR_MAX) {
            *start_out = r.start;
            *end_out = r.end;
            found = 1;
        }
        break;
    }
    free(line);
    fclose(maps);
    return found;
}

uint64_t scan_relocate_anchor(uint64_t old_addr, int elem_size,
                              const uint8_t *pre, size_t pre_len,
                              const uint8_t *post, size_t post_len,
                              uint64_t expected_raw, int has_expected,
                              uint64_t search_start, uint64_t search_end) {
    uint32_t max_nz = 0, max_ctx = 0;
    if (!validate_anchor_args(elem_size, pre, pre_len, post, post_len, &max_nz, &max_ctx))
        return 0;
    /* 全零模板必须启用 expected_raw 才允许命中，防止整片零内存误匹配。 */
    if (max_nz == 0 && !has_expected) return 0;

    uint64_t s_start = search_start, s_end = search_end;
    if (s_start == 0 && s_end == 0) {
        uint64_t r_start = 0, r_end = 0;
        if (!find_scannable_region_for(old_addr, &r_start, &r_end)) return 0;
        const uint64_t MAX_WIN  = UINT64_C(4) * 1024 * 1024;
        const uint64_t HALF_WIN = UINT64_C(2) * 1024 * 1024;
        if (r_end - r_start <= MAX_WIN) {
            s_start = r_start;
            s_end = r_end;
        } else {
            uint64_t lo = (old_addr > HALF_WIN) ? (old_addr - HALF_WIN) : 0;
            uint64_t hi = (UINTPTR_MAX - old_addr >= HALF_WIN) ? (old_addr + HALF_WIN) : UINTPTR_MAX;
            s_start = lo > r_start ? lo : r_start;
            s_end = hi < r_end ? hi : r_end;
        }
    } else {
        if (s_start >= s_end || s_end - 1 > UINTPTR_MAX) return 0;
    }

    const size_t win_len = pre_len + (size_t)elem_size + post_len;
    if (s_end - s_start < (uint64_t)win_len) return 0;

    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) return 0;

    const uint64_t CHUNK = 256u * 1024;
    const uint64_t overlap = (uint64_t)(win_len - 1);
    uint8_t *snap = malloc((size_t)(CHUNK + overlap));
    if (!snap) return 0;

    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) {
        free(snap);
        return 0;
    }

    const uint32_t min_nz  = (max_nz * 3u + 3u) / 4u;
    const uint32_t min_ctx = (max_nz > 0) ? ((max_ctx * 3u + 3u) / 4u) : max_ctx;
    const uint32_t max_miss_nz  = max_nz - min_nz;
    const uint32_t max_miss_ctx = max_ctx - min_ctx;
    const uint64_t val_mask = elem_size_mask(elem_size);
    const uint64_t exp_masked = expected_raw & val_mask;
    const int big_endian = scan_is_big_endian();
    const int want_align = (elem_size > 1 && (old_addr % (uint64_t)elem_size) == 0);

    int has_best = 0;
    uint64_t best_addr = 0;
    int best_score = INT_MIN;
    int best_aligned = 0;
    uint64_t best_dist = UINT64_MAX;

    ce2apk_region r;
    while (region(maps, &r, SCAN_SCOPE_RANGE, s_start, s_end)) {
        if (r.end - r.start < (uint64_t)win_len) continue;
        for (uint64_t base = r.start; r.end - base >= (uint64_t)win_len; ) {
            uint64_t rem = r.end - base;
            uint64_t len = (rem > CHUNK + overlap) ? (CHUNK + overlap) : rem;
            int retry = !ce2_vm_read(base, snap, (size_t)len);
            uint64_t pos = 0;
            while (pos < len) {
                uint64_t sp_start = pos, sp_end = pos;
                if (!retry) sp_end = pos = len;
                while (pos < len) {
                    uint64_t pchunk = (uint64_t)page_size - (base + pos) % (uint64_t)page_size;
                    if (pchunk > len - pos) pchunk = len - pos;
                    int readable = ce2_vm_read(base + pos, snap + pos, (size_t)pchunk);
                    pos += pchunk;
                    if (!readable) break;
                    sp_end = pos;
                }
                if (sp_end - sp_start < (uint64_t)win_len) continue;
                uint64_t last_off = sp_end - (uint64_t)win_len;
                for (uint64_t off = sp_start; off <= last_off; off++) {
                    const uint8_t *p = snap + off;
                    uint64_t cur_raw = 0;
                    int val_match = 0;
                    if (has_expected) {
                        cur_raw = load_raw_bytes(p + pre_len, elem_size, big_endian);
                        val_match = (cur_raw == exp_masked);
                        if (max_nz == 0 && !val_match) continue;
                    }

                    uint32_t miss_nz = 0, miss_ctx = 0;
                    int fail_ctx = 0;
                    for (size_t i = 0; i < pre_len; i++) {
                        if (p[i] != pre[i]) {
                            if (pre[i] != 0) { miss_nz += 4; miss_ctx += 4; }
                            else { miss_ctx += 1; }
                            if (miss_nz > max_miss_nz || miss_ctx > max_miss_ctx) {
                                fail_ctx = 1;
                                break;
                            }
                        }
                    }
                    if (fail_ctx) continue;

                    const uint8_t *p_post = p + pre_len + (size_t)elem_size;
                    for (size_t i = 0; i < post_len; i++) {
                        if (p_post[i] != post[i]) {
                            if (post[i] != 0) { miss_nz += 4; miss_ctx += 4; }
                            else { miss_ctx += 1; }
                            if (miss_nz > max_miss_nz || miss_ctx > max_miss_ctx) {
                                fail_ctx = 1;
                                break;
                            }
                        }
                    }
                    if (fail_ctx) continue;

                    uint64_t cand = base + off + (uint64_t)pre_len;
                    int cand_aligned = (!want_align || (cand % (uint64_t)elem_size) == 0);
                    uint32_t ctx = max_ctx - miss_ctx;
                    int score = (int)ctx + (val_match ? 24 : 0) - ((want_align && !cand_aligned) ? 4 : 0);
                    uint64_t dist = (cand >= old_addr) ? (cand - old_addr) : (old_addr - cand);

                    int better = 0;
                    if (!has_best || score > best_score) {
                        better = 1;
                    } else if (score == best_score) {
                        if (cand_aligned && !best_aligned) better = 1;
                        else if (cand_aligned == best_aligned && dist < best_dist) better = 1;
                    }
                    if (better) {
                        has_best = 1;
                        best_addr = cand;
                        best_score = score;
                        best_aligned = cand_aligned;
                        best_dist = dist;
                    }
                }
            }
            if (rem <= CHUNK) break;
            base += CHUNK;
        }
    }

    fclose(maps);
    free(snap);
    return has_best ? best_addr : 0;
}

static int is_so_data_region(const ce2apk_region *r) {
    return r && r->scannable && r->name[0] != '\0' && strstr(r->name, ".so") != NULL;
}

size_t scan_pointers_to(uint64_t target_addr, uint64_t max_offset,
                        uint64_t *out_pairs, size_t max_results) {
    if (!target_addr || target_addr > UINTPTR_MAX || !out_pairs || max_results == 0)
        return 0;
    if (max_offset > SCAN_PTR_MAX_OFFSET) max_offset = SCAN_PTR_MAX_OFFSET;
    if (max_results > SCAN_PTR_MAX_RESULTS) max_results = SCAN_PTR_MAX_RESULTS;

    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) return 0;

    const uint64_t ptr_size = (uint64_t)sizeof(uintptr_t);
    const uint64_t CHUNK = 256u * 1024;
    uint8_t *snap = malloc((size_t)CHUNK);
    if (!snap) return 0;

    FILE *maps = fopen("/proc/self/maps", "r");
    if (!maps) {
        free(snap);
        return 0;
    }

    size_t found = 0;
    ce2apk_region r;
    /* Pass 0: 优先扫描 .so 静态可写数据段（libil2cpp.so / libunity.so 等静态基址指针）
     * Pass 1: 再扫描匿名/堆/共享内存（is_anon_heap，排除 WebView/Dalvik） */
    for (int pass = 0; pass < 2 && found < max_results; pass++) {
        if (pass == 1 && (ferror(maps) || fseek(maps, 0, SEEK_SET))) break;
        while (found < max_results && region(maps, &r, SCAN_SCOPE_ALL, 0, 0)) {
            if (pass == 0) {
                if (!is_so_data_region(&r)) continue;
            } else {
                if (!r.is_anon_heap || is_so_data_region(&r)) continue;
            }
            uint64_t rem_al = r.start % ptr_size;
            if (rem_al != 0) {
                uint64_t add = ptr_size - rem_al;
                if (r.end - r.start <= add) continue;
                r.start += add;
            }
            for (uint64_t base = r.start; found < max_results && r.end - base >= ptr_size; ) {
                uint64_t rem = r.end - base;
                uint64_t len = (rem > CHUNK) ? CHUNK : rem;
                int retry = !ce2_vm_read(base, snap, (size_t)len);
                uint64_t pos = 0;
                while (found < max_results && pos < len) {
                    uint64_t sp_start = pos, sp_end = pos;
                    if (!retry) sp_end = pos = len;
                    while (pos < len) {
                        uint64_t pchunk = (uint64_t)page_size - (base + pos) % (uint64_t)page_size;
                        if (pchunk > len - pos) pchunk = len - pos;
                        int readable = ce2_vm_read(base + pos, snap + pos, (size_t)pchunk);
                        pos += pchunk;
                        if (!readable) break;
                        sp_end = pos;
                    }
                    uint64_t a_rem = (base + sp_start) % ptr_size;
                    if (a_rem != 0) {
                        uint64_t add = ptr_size - a_rem;
                        if (sp_end - sp_start <= add) continue;
                        sp_start += add;
                    }
                    for (uint64_t off = sp_start; found < max_results && sp_end - off >= ptr_size; off += ptr_size) {
                        /* 进程内指针始终按宿主小端序读取，不受模拟客机 big_endian 开关影响。 */
                        uint64_t ptr_val = load_raw_bytes(snap + off, (int)ptr_size, 0);
                        if (ptr_val != 0 && ptr_val <= target_addr &&
                            (target_addr - ptr_val) <= max_offset) {
                            out_pairs[found * 2] = base + off;
                            out_pairs[found * 2 + 1] = target_addr - ptr_val;
                            found++;
                        }
                    }
                }
                if (rem <= CHUNK) break;
                base += CHUNK;
            }
        }
    }

    fclose(maps);
    free(snap);
    return found;
}
