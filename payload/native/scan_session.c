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

// Avoid reproducing the search value in later heap regions.
#define RAW_MASK UINT64_C(0xa596c37d59b43f81)
typedef struct { uint64_t addr, masked; } Hit;
typedef struct { Hit *hits; size_t n, cap; int type, align, incomplete; } Session;
static Session current, undo;
#define HIT_LIMIT (8u * 1024 * 1024)

/* ------------------------------------------------------------------ *
 * 会话状态：扫描忙碌状态、代号、进度、取消打包在同一把锁下。
 * 扫描线程只在开始/批次进度/提交/收尾时短暂持锁，绝不跨整个扫描持锁，
 * 所以 UI 的 clear / undo / resultCount / scanCancel 不会被扫描卡住。
 * ------------------------------------------------------------------ */
static pthread_mutex_t state_lock = PTHREAD_MUTEX_INITIALIZER;
typedef struct {
    int busy;
    uint64_t generation;
    int cancelled;
    int progress;          /* -1 = 空闲/取消 */
} ScanState;
static ScanState state = { .progress = -1 };

/* 写入类操作（普通写、writeBytes、冻结写回、探针写哨兵/回滚）共用一把锁。
 * 同一把锁保护「正在探测区间」占位表，避免探针与冻结/普通写互相踩值。 */
static pthread_mutex_t write_lock = PTHREAD_MUTEX_INITIALIZER;
#define PROBE_SLOTS 8
typedef struct { uint64_t addr; size_t len; int active; } ProbeSlot;
static ProbeSlot probe_slots[PROBE_SLOTS];

static int valid(int type) { return type >= CE2_TYPE_I8 && type <= CE2_TYPE_F64; }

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
    if (!state.busy && undo.n) {
        free(current.hits);
        current = undo;
        undo = (Session){0};
        ok = 1;
    }
    pthread_mutex_unlock(&state_lock);
    return ok;
}

void scan_clear(void) {
    pthread_mutex_lock(&state_lock);
    /* 扫描进行中忽略 clear（忙语义），既不等待也不破坏扫描正在用的 current。 */
    if (!state.busy) {
        free(current.hits);
        free(undo.hits);
        current = undo = (Session){0};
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
        free(current.hits);
        free(undo.hits);
        current = undo = (Session){0};
    }
    pthread_mutex_unlock(&state_lock);
}

static int region(FILE *maps, ce2apk_region *r) {
    char line[1024];
    while (fgets(line, sizeof line, maps)) {
        if (!ce2apk_parse_maps_line(line, r) && r->scannable &&
            r->start && r->start < r->end && r->end - 1 <= UINTPTR_MAX) return 1;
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
    return scan_write_bytes(addr, bytes, (size_t)ce2_type_size(type));
}

int scan_write_long(uint64_t addr, int type, int64_t value) {
    uint8_t bytes[8];
    Ce2Mem expected;
    ce2_mem_view(&expected, 0, bytes, 8);
    if (!ce2_engine_write_long(&expected, 0, type, value)) return 0;
    return scan_write_bytes(addr, bytes, (size_t)ce2_type_size(type));
}

int scan_write_cached(uint64_t addr, int type, uint64_t bits, const ScanMapsView *maps) {
    if (!valid(type)) return 0;
    pthread_mutex_lock(&write_lock);
    int ok = write_bytes_impl(addr, &bits, (size_t)ce2_type_size(type), maps, NULL) == WRITE_OK;
    pthread_mutex_unlock(&write_lock);
    return ok;
}

static int append(Session *s, Ce2Engine *e, Ce2Mem *m) {
    // Bound candidate storage before Android's low-memory killer intervenes.
    if (e->n > HIT_LIMIT - s->n) return 0;
    if (s->n + e->n > s->cap) {
        size_t cap = s->cap ? s->cap : 256;
        while (cap < s->n + e->n) cap *= 2;
        Hit *p = realloc(s->hits, cap * sizeof *p);
        if (!p) return 0;
        s->hits = p;
        s->cap = cap;
    }
    for (size_t i = 0; i < e->n; i++)
        s->hits[s->n++] = (Hit){ce2_engine_abs_at(e, m, i), e->raws[i] ^ RAW_MASK};
    return 1;
}

static int filter(Ce2Engine *e, Ce2Mem *m, size_t *cursor, int mode, double v, const int64_t *args) {
    size_t i = *cursor;
    while (i < current.n && current.hits[i].addr < m->base) i++;
    size_t begin = i;
    while (i < current.n && current.hits[i].addr <= m->base + m->len - e->size) i++;
    *cursor = i;
    if (begin == i) return 1;
    e->cap = e->n = i - begin;
    e->offs = malloc(e->n * sizeof *e->offs);
    e->raws = malloc(e->n * sizeof *e->raws);
    if (!e->offs || !e->raws) return 0;
    for (size_t j = 0; j < e->n; j++) {
        Hit h = current.hits[begin + j];
        e->offs[j] = h.addr - m->base;
        e->raws[j] = h.masked ^ RAW_MASK;
    }
    if (args) return ce2_engine_next_long(e, m, mode, args[0]) >= 0;
    return ce2_engine_next(e, m, mode, v) >= 0;
}

static int64_t run(int next, int type, int align, int mode, double v, double high,
                   const int64_t *args, const uint8_t *pat, const uint8_t *mask, int width) {
    uint64_t gen = begin_scan();
    if (!gen) return -1;

    int eff_type = type;
    pthread_mutex_lock(&state_lock);
    if (next) {
        if (!current.n) {
            finish_locked(gen);
            pthread_mutex_unlock(&state_lock);
            return 0;
        }
        eff_type = current.type;
    }
    pthread_mutex_unlock(&state_lock);

    Session out = {.type = eff_type, .align = next ? current.align : align};
    if (next) out.incomplete = current.incomplete;
    FILE *maps = NULL;
    uint8_t *snap = NULL;
    ce2apk_region r;
    size_t cursor = 0;
    int size = pat ? width : ce2_type_size(eff_type);
    int last = 0;
    uint64_t total = 0, done = 0;

    long page_size = sysconf(_SC_PAGESIZE);
    if (page_size <= 0) goto fail;
    if (args && ce2_type_is_float(eff_type)) goto fail;
    maps = fopen("/proc/self/maps", "r");
    if (!maps) goto fail;
    while (region(maps, &r)) {
        if (is_cancelled(gen)) goto fail;
        total += r.end - r.start;
    }
    if (ferror(maps) || fseek(maps, 0, SEEK_SET)) goto fail;

    // Keep batches aligned relative to the VMA and overlap only trailing bytes.
    // Bound worst-case comparisons for long wildcard prefixes.
    const uint64_t batch = size > 32 ? (8u * 1024 * 1024) / (uint64_t)size
                                     : 256 * 1024;
    uint64_t step = align > (int)batch ? (uint64_t)align : batch / (uint64_t)align * (uint64_t)align;
    size_t snap_cap = (size_t)(batch + (uint64_t)size + 1);
    snap = malloc(snap_cap);
    if (!snap) goto fail;

    while ((!next || cursor < current.n) && region(maps, &r)) {
        for (uint64_t base = r.start; base + (uint64_t)size <= r.end; base += step) {
            if (is_cancelled(gen)) goto fail;
            int pct = total && done < total ? (int)(100.0 * (double)done / (double)total) : 100;
            if (pct != last) {
                set_progress(gen, pct);
                last = pct;
            }
            done += step < r.end - base ? step : r.end - base;
            uint64_t len = step > batch ? (uint64_t)size : step + (uint64_t)size - 1;
            if (len > r.end - base) len = r.end - base;
            if (next && (cursor == current.n || current.hits[cursor].addr >= base + len))
                continue;
            // Retry a failed snapshot page by page. Scan each contiguous readable
            // span once, preserving VMA-relative alignment and cross-page matches.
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
                        break;
                    }
                    end = pos;
                }
                start += (align - start % align) % align;
                if (start + (uint64_t)size > end) continue;
                Ce2Mem m;
                Ce2Engine e;
                ce2_mem_view(&m, base + start, snap + start, (int64_t)(end - start));
                ce2_engine_init(&e, eff_type, align);
                int ok;
                if (next && cursor < current.n && current.hits[cursor].addr < m.base)
                    out.incomplete = 1;
                if (next) ok = filter(&e, &m, &cursor, mode, v, args);
                else if (pat) {
                    ok = ce2_engine_first_bytes(&e, &m, pat, mask, size) >= 0;
                    // Core byte hits carry zero. Keep the leading byte for scanNext.
                    if (ok)
                        for (size_t j = 0; j < e.n; j++) e.raws[j] = m.data[e.offs[j]];
                } else if (args) {
                    ok = ce2_engine_first_long(&e, &m, mode, args[0], args[1]) >= 0;
                } else ok = ce2_engine_first(&e, &m, mode, v, high) >= 0;
                if (ok) ok = append(&out, &e, &m);
                if (e.raws) {
                    volatile uint64_t *p = e.raws;
                    for (size_t j = 0; j < e.n; j++) p[j] = 0;
                }
                ce2_engine_dispose(&e);
                if (!ok) goto fail;
            }
        }
    }
    if (ferror(maps)) goto fail;
    fclose(maps);
    maps = NULL;
    free(snap);
    snap = NULL;

    int64_t result = -1;
    pthread_mutex_lock(&state_lock);
    if (state.generation == gen && state.cancelled) {
        finish_locked(gen);
        pthread_mutex_unlock(&state_lock);
        free(out.hits);
        return -1;
    }
    // Transfer ownership without a third copy. Budget retained tables together.
    // 空结果（或旧 current 为空）不把有效 undo 冲掉。
    if (current.n) {
        free(undo.hits);
        undo = current;
    } else {
        free(current.hits);
        current = (Session){0};
    }
    if (undo.cap > HIT_LIMIT - out.cap) {
        free(undo.hits);
        undo = (Session){0};
    }
    if (next && cursor < current.n) out.incomplete = 1;
    current = out;
    result = (int64_t)out.n;
    finish_locked(gen);
    pthread_mutex_unlock(&state_lock);
    if (out.incomplete) {
#ifdef __ANDROID__
        __android_log_print(ANDROID_LOG_WARN, "CE2APK", "[scan] incomplete results: inaccessible ranges");
#else
        fprintf(stderr, "[scan] incomplete results: inaccessible ranges\n");
#endif
    }
    return result;

fail:
    if (maps) fclose(maps);
    free(snap);
    free(out.hits);
    pthread_mutex_lock(&state_lock);
    finish_locked(gen);
    pthread_mutex_unlock(&state_lock);
    return -1;
}

int64_t scan_first(int type, int align, int mode, double v, double high) {
    if (!valid(type) || mode < CE2_EXACT || mode > CE2_UNKNOWN) return -1;
    return run(0, type, align < 1 ? 1 : align, mode, v, high, NULL, NULL, NULL, 0);
}

int64_t scan_next(int mode, double v) {
    if (mode != CE2_EXACT && (mode < CE2_CHANGED || mode > CE2_DEC_BY)) return -1;
    return run(1, 0, 1, mode, v, 0, NULL, NULL, NULL, 0);
}

int64_t scan_first_bytes(const uint8_t *pat, const uint8_t *mask, int len) {
    if (!pat || !mask || len < 1 || len > SCAN_PATTERN_MAX) return -1;
    for (int i = 0; i < len; i++)
        if (mask[i]) return run(0, CE2_TYPE_I8, 1, 0, 0, 0, NULL, pat, mask, len);
    return -1;
}

int64_t scan_first_long(int type, int align, int mode, int64_t v, int64_t high) {
    if (!valid(type) || mode < CE2_EXACT || mode > CE2_UNKNOWN) return -1;
    return run(0, type, align < 1 ? 1 : align, mode, 0, 0, (int64_t[]){v, high}, NULL, NULL, 0);
}

int64_t scan_next_long(int mode, int64_t v) {
    if (mode != CE2_EXACT && (mode < CE2_CHANGED || mode > CE2_DEC_BY)) return -1;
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
    if (!current.align || snprintf(tmp, sizeof tmp, "%s.XXXXXX", path) >= (int)sizeof tmp)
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
    if (!path || !*path) return -1;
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
        free(current.hits);
        free(undo.hits);
        undo = (Session){0};
        current = out;
    } else if (load) {
        free(out.hits);
        ok = 0;
    }
    int64_t result = ok ? (int64_t)current.n : -1;
    finish_locked(gen);
    pthread_mutex_unlock(&state_lock);
    return result;
}

