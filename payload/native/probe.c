#include "probe.h"
#include "scan_session.h"
#include "mem_io.h"
#include "lifecycle.h"
#include "ce2apk_core.h"
#include <float.h>
#include <inttypes.h>
#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

typedef struct {
    uint64_t addr;
    int type, size, duration;
} Job;

typedef struct {
    const char *verdict;
    int period, changes, samples, elapsed, restored;
    int conflict;
    WriteStatus initial, rollback;
    int64_t orig, sentinel;
} Result;

enum { RESTORE_FAIL = 0, RESTORE_OK = 1, RESTORE_CONFLICT = 2, RESTORE_SKIPPED = 3 };

static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
static atomic_int cancelled;
static atomic_int stopping;
static int running;
static int thread_valid;
static pthread_t worker_thread;
static Job job;
static Result last;

static int64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return ts.tv_sec * INT64_C(1000000000) + ts.tv_nsec;
}

// Android ABIs are little endian. Keep exact bits even for I64 beyond 2^53.
static int make_sentinel(Job j, Result *r) {
    if (j.type == CE2_TYPE_F32) {
        float v;
        memcpy(&v, &r->orig, sizeof v);
        if (!isfinite(v)) return 0;
        float s = v + 1.0f;
        if (s == v) s = v * 0.99f;
        if (!isfinite(s) || s == FLT_MAX || s == -FLT_MAX) return 0;
        memcpy(&r->sentinel, &s, sizeof s);
    } else if (j.type == CE2_TYPE_F64) {
        double v;
        memcpy(&v, &r->orig, sizeof v);
        if (!isfinite(v)) return 0;
        double s = v + 1.0;
        if (s == v) s = v * 0.99;
        if (!isfinite(s) || s == DBL_MAX || s == -DBL_MAX) return 0;
        memcpy(&r->sentinel, &s, sizeof s);
    } else {
        int64_t max = INT64_MAX >> (64 - j.size * 8);
        if (r->orig > max) r->orig |= ~max;
        r->sentinel = r->orig >= max - 1 ? r->orig - 1 : r->orig + 1;
    }
    return 1;
}

// The kernel checks the entire range on every sample, including after munmap.
static int sample(Job j, int64_t *out) {
    return ce2_vm_read(j.addr, out, (size_t)j.size);
}

static void *worker(void *unused) {
    (void)unused;
    pthread_mutex_lock(&mutex);
    Job j = job;
    pthread_mutex_unlock(&mutex);

    Result r = {.verdict = "INSUFFICIENT", .restored = RESTORE_SKIPPED};
    if (atomic_load(&cancelled) || !scan_access(j.addr, (size_t)j.size, 1) ||
        !sample(j, &r.orig) || !make_sentinel(j, &r)) goto finish;

    r.initial = scan_probe_write(j.addr, &r.orig, &r.sentinel, (size_t)j.size);
    if (r.initial == WRITE_NONE || r.initial == WRITE_CONFLICT) goto finish;
    if (r.initial == WRITE_PARTIAL) {
        r.verdict = "REFILL_OTHER";
        goto finish;
    }
    int valid = r.initial == WRITE_OK;
    int64_t start = now_ns(), end = start + j.duration * INT64_C(1000000);
    int64_t previous = r.sentinel, first = 0, recent = 0;
    int other = 0, min_gap = INT32_MAX, max_gap = 0;
    while (valid && !atomic_load(&cancelled) && now_ns() < end) {
        if (usleep(1000)) continue;
        int64_t value = 0;
        valid = sample(j, &value);
        if (!valid) break;
        r.samples++;
        if (!memcmp(&previous, &value, (size_t)j.size)) continue;
        int64_t t = now_ns() - start;
        if (!r.changes) first = t;
        else {
            int gap = (int)((t - recent + 500000) / 1000000);
            if (gap < min_gap) min_gap = gap;
            if (gap > max_gap) max_gap = gap;
        }
        recent = t;
        previous = value;
        r.changes++;
        if (memcmp(&value, &r.orig, (size_t)j.size) &&
            memcmp(&value, &r.sentinel, (size_t)j.size))
            other = 1;
    }
    r.elapsed = (int)((now_ns() - start) / 1000000);

    // P1-2：只在当前值仍是我们的哨兵时写回原值。
    //  当前值 == 原值（宿主已自行写回）→ 不写
    //  其它值 → 不写，判 REFILL_OTHER + restore=conflict
    int64_t cur = 0;
    if (!sample(j, &cur)) {
        r.restored = RESTORE_FAIL;
    } else if (!memcmp(&cur, &r.sentinel, (size_t)j.size)) {
        r.rollback = scan_probe_write(j.addr, &r.sentinel, &r.orig, (size_t)j.size);
        if (r.rollback == WRITE_CONFLICT) {
            r.restored = RESTORE_CONFLICT;
            r.conflict = 1;
            r.verdict = "REFILL_OTHER";
        } else r.restored = r.rollback == WRITE_OK ? RESTORE_OK : RESTORE_FAIL;
    } else if (!memcmp(&cur, &r.orig, (size_t)j.size)) {
        r.restored = RESTORE_OK;    /* 宿主自己写回去了，什么都不做 */
    } else {
        r.restored = RESTORE_CONFLICT;
        r.conflict = 1;
        r.verdict = "REFILL_OTHER";
    }

    if (r.restored == RESTORE_FAIL) r.verdict = "RESTORE_FAILED";
    else if (!r.conflict) {
        if (valid && r.samples >= 10) {
            if (!r.changes) r.verdict = "STABLE";
            else if (other) r.verdict = "REFILL_OTHER";
            else if (r.changes >= 2 && max_gap - min_gap <= 6) {
                int ms = (int)(((recent - first) / (r.changes - 1) + 500000) / 1000000);
                r.period = ms >= 14 && ms <= 20 ? 17 : ms >= 30 && ms <= 36 ? 33 : ms;
                r.verdict = "REFILL_PERIODIC";
            } else r.verdict = first < 20000000 ? "REFILL_PER_FRAME" : "REFILL_OTHER";
        }
    }

finish:
    scan_probe_end(j.addr, (size_t)j.size);
    pthread_mutex_lock(&mutex);
    last = r;
    running = 0;
    pthread_mutex_unlock(&mutex);
    return NULL;
}

int probe_start(uint64_t addr, int type, int duration) {
    if (type < CE2_TYPE_I8 || type > CE2_TYPE_F64 || duration <= 0) return 0;
    int size = ce2_type_size(type);
    long page = sysconf(_SC_PAGESIZE);
    if (page <= 0 || addr % (uint64_t)page + (uint64_t)size > (uint64_t)page) return 0;
    if (!scan_access(addr, (size_t)size, 1)) return 0;
    pthread_mutex_lock(&mutex);
    int ok = 0;
    if (atomic_load(&stopping) || running) goto done;
    // 上一轮已经发布结果（running==0）但线程还没 join，先回收。
    if (thread_valid) {
        pthread_join(worker_thread, NULL);
        thread_valid = 0;
    }
    if (!scan_probe_begin(addr, (size_t)size)) goto done;
    job = (Job){addr, type, size, duration};
    atomic_store(&cancelled, 0);
    if (!pthread_create(&worker_thread, NULL, worker, NULL)) {
        thread_valid = 1;
        running = ok = 1;
    } else {
        scan_probe_end(addr, (size_t)size);
    }
done:
    pthread_mutex_unlock(&mutex);
    return ok;
}

int probe_cancel(void) {
    pthread_mutex_lock(&mutex);
    int active = running;
    if (active) atomic_store(&cancelled, 1);
    pthread_mutex_unlock(&mutex);
    return active;
}

int probe_running(void) {
    pthread_mutex_lock(&mutex);
    int active = running;
    pthread_mutex_unlock(&mutex);
    return active;
}

int probe_result(char *buf, size_t capacity) {
    pthread_mutex_lock(&mutex);
    Result r = last;
    pthread_mutex_unlock(&mutex);
    if (!r.verdict) return 0;
    static const char *const status[] = {"none", "conflict", "partial", "unverified", "ok"};
    const char *restore = r.restored == RESTORE_SKIPPED ? "skipped" :
                          r.restored == RESTORE_OK ? "ok"
                        : r.restored == RESTORE_CONFLICT ? "conflict" : "fail";
    snprintf(buf, capacity, "verdict=%s;periodMs=%d;changes=%d;samples=%d;orig=%" PRId64
             ";sentinel=%" PRId64 ";elapsedMs=%d;restore=%s;initial=%s;rollback=%s;atomic=false", r.verdict, r.period,
             r.changes, r.samples, r.orig, r.sentinel, r.elapsed, restore,
             status[r.initial], status[r.rollback]);
    return 1;
}

void probe_shutdown(void) {
    pthread_mutex_lock(&mutex);
    atomic_store(&stopping, 1);
    atomic_store(&cancelled, 1);
    int had = thread_valid;
    pthread_t t = worker_thread;
    thread_valid = 0;
    pthread_mutex_unlock(&mutex);
    if (had) pthread_join(t, NULL);
    pthread_mutex_lock(&mutex);
    running = 0;
    pthread_mutex_unlock(&mutex);
}
