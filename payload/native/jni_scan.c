#include <jni.h>
#include <math.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "scan_session.h"
#include "maps.h"
#include "ce2apk_core.h"
#include "probe.h"
#include "lifecycle.h"

#define JNI(ret, name) JNIEXPORT ret JNICALL Java_com_ce2apk_core_Native_##name
#define MAX_BYTES (1024 * 1024)

static void clear_exception(JNIEnv *env) {
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

JNI(jlong, scanFirst)(JNIEnv *env, jclass cls, jint type, jint align, jint mode, jdouble v, jdouble high) {
    (void)env; (void)cls;
    return scan_first(type, align, mode, v, high);
}

JNI(jint, setScanScope)(JNIEnv *env, jclass cls, jint scope, jlong rangeStart, jlong rangeEnd) {
    (void)env; (void)cls;
    return scan_set_scope(scope, (uint64_t)rangeStart, (uint64_t)rangeEnd);
}

JNI(jint, lastScanError)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_last_error();
}

JNI(jstring, regionForAddr)(JNIEnv *env, jclass cls, jlong addr) {
    (void)cls;
    char buf[CE2APK_NAME_LEN * 4 + 96];
    if (!scan_region_for_addr((uint64_t)addr, buf, sizeof buf)) buf[0] = '\0';
    jstring s = (*env)->NewStringUTF(env, buf);
    if (!s || (*env)->ExceptionCheck(env)) {
        if (s) (*env)->DeleteLocalRef(env, s);
        clear_exception(env);
        return NULL;
    }
    return s;
}

JNI(jboolean, scanXorActive)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_xor_active() ? JNI_TRUE : JNI_FALSE;
}

JNI(jlong, scanXorPlain)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return (jlong)scan_xor_plain();
}

JNI(jint, scanXorRound)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return (jint)scan_xor_round();
}

JNI(jlong, scanXorKeyAt)(JNIEnv *env, jclass cls, jint index) {
    (void)env; (void)cls;
    if (index < 0) return 0;
    return (jlong)scan_xor_key_at((size_t)index);
}

JNI(jlong, scanXorKeyForAddr)(JNIEnv *env, jclass cls, jlong addr) {
    (void)env; (void)cls;
    return (jlong)scan_xor_key_for_addr((uint64_t)addr);
}

JNI(jlong, scanNext)(JNIEnv *env, jclass cls, jint mode, jdouble v) {
    (void)env; (void)cls;
    return scan_next(mode, v);
}

JNI(jlong, scanNextBetween)(JNIEnv *env, jclass cls, jdouble low, jdouble high) {
    (void)env; (void)cls;
    return scan_next_between(low, high);
}

JNI(jint, resultTypeAt)(JNIEnv *env, jclass cls, jint index) {
    (void)env; (void)cls;
    if (index < 0) return -1;
    return (jint)scan_result_type_at((size_t)index);
}

JNI(jintArray, resultTypes)(JNIEnv *env, jclass cls, jint from, jint count) {
    (void)cls;
    uint8_t *types = NULL;
    int64_t total = scan_copy_types(from, count, &types);
    if (total < 0) return NULL;
    jint n = (jint)total;
    jintArray result = (*env)->NewIntArray(env, n);
    if (!result || (*env)->ExceptionCheck(env)) {
        if (result) (*env)->DeleteLocalRef(env, result);
        clear_exception(env);
        free(types);
        return NULL;
    }
    for (jint i = 0; i < n; ) {
        jint buf[256];
        jint len = n - i > 256 ? 256 : n - i;
        for (jint j = 0; j < len; j++) buf[j] = (jint)types[i + j];
        (*env)->SetIntArrayRegion(env, result, i, len, buf);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, result);
            clear_exception(env);
            free(types);
            return NULL;
        }
        i += len;
    }
    free(types);
    return result;
}

JNI(jlong, scanFirstLong)(JNIEnv *env, jclass cls, jint type, jint align, jint mode, jlong v, jlong high) {
    (void)env; (void)cls;
    return scan_first_long(type, align, mode, v, high);
}

JNI(jlong, scanNextLong)(JNIEnv *env, jclass cls, jint mode, jlong v) {
    (void)env; (void)cls;
    return scan_next_long(mode, v);
}

JNI(jint, writeLong)(JNIEnv *env, jclass cls, jlong addr, jint type, jlong value) {
    (void)env; (void)cls;
    return scan_write_long((uint64_t)addr, type, value);
}

JNI(jlong, resultCount)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return (jlong)scan_count();
}

JNI(jlongArray, resultAddrs)(JNIEnv *env, jclass cls, jint from, jint count) {
    (void)cls;
    uint64_t *addrs = NULL;
    int64_t total = scan_copy_addrs(from, count, &addrs);
    if (total < 0) return NULL;
    jint n = (jint)total;
    jlongArray result = (*env)->NewLongArray(env, n);
    if (!result || (*env)->ExceptionCheck(env)) {
        if (result) (*env)->DeleteLocalRef(env, result);
        clear_exception(env);
        free(addrs);
        return NULL;
    }
    for (jint i = 0; i < n; ) {
        jlong buf[256];
        jint len = n - i > 256 ? 256 : n - i;
        for (jint j = 0; j < len; j++) buf[j] = (jlong)addrs[i + j];
        (*env)->SetLongArrayRegion(env, result, i, len, buf);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, result);
            clear_exception(env);
            free(addrs);
            return NULL;
        }
        i += len;
    }
    free(addrs);
    return result;
}

JNI(jlong, readRaw)(JNIEnv *env, jclass cls, jlong addr, jint type) {
    (void)env; (void)cls;
    return (jlong)scan_read((uint64_t)addr, type);
}

JNI(jint, write)(JNIEnv *env, jclass cls, jlong addr, jint type, jdouble v) {
    (void)env; (void)cls;
    return scan_write((uint64_t)addr, type, v);
}

JNI(void, clear)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    scan_clear();
}

JNI(jboolean, isMapped)(JNIEnv *env, jclass cls, jlong addr) {
    (void)env; (void)cls;
    return scan_access((uint64_t)addr, 1, 0);
}

JNI(jbyteArray, readBytes)(JNIEnv *env, jclass cls, jlong addr, jint len) {
    (void)cls;
    if (len <= 0 || len > MAX_BYTES) return NULL;
    jbyte *buf = malloc((size_t)len);
    if (!buf) return NULL;
    jbyteArray result = NULL;
    if (scan_read_bytes((uint64_t)addr, buf, (size_t)len)) {
        result = (*env)->NewByteArray(env, len);
        if (!result || (*env)->ExceptionCheck(env)) {
            if (result) (*env)->DeleteLocalRef(env, result);
            clear_exception(env);
            result = NULL;
        } else {
            (*env)->SetByteArrayRegion(env, result, 0, len, buf);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->DeleteLocalRef(env, result);
                clear_exception(env);
                result = NULL;
            }
        }
    }
    free(buf);
    return result;
}

JNI(jint, writeBytes)(JNIEnv *env, jclass cls, jlong addr, jbyteArray data) {
    (void)cls;
    if (!data) return 0;
    jsize len = (*env)->GetArrayLength(env, data);
    if ((*env)->ExceptionCheck(env)) {
        clear_exception(env);
        return 0;
    }
    if (len <= 0 || len > MAX_BYTES) return 0;
    jbyte *buf = malloc((size_t)len);
    if (!buf) return 0;
    (*env)->GetByteArrayRegion(env, data, 0, len, buf);
    int ok = 0;
    if (!(*env)->ExceptionCheck(env))
        ok = scan_write_bytes((uint64_t)addr, buf, (size_t)len);
    else
        clear_exception(env);
    free(buf);
    return ok;
}

#define FREEZE_EQ  0
#define FREEZE_GTE 1
#define FREEZE_LTE 2

typedef struct {
    uint64_t addr;
    int type;
    int mode;
    int xor_active;
    uint64_t xor_key;
    int64_t target_i64;
    double target_f64;
    uint64_t bits;
    uint64_t failures;
} Freeze;

static pthread_mutex_t freeze_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t ready = PTHREAD_COND_INITIALIZER;
static Freeze *entries;
static size_t count, capacity;
static int started, stopping;
static pthread_t freeze_thread;

// Process lifetime keeps the probe target valid even if the smoke thread times out.
static int32_t scratch[2] = {123, 456};
static _Thread_local int smoke_thread;

JNIEXPORT jlong JNICALL Java_com_ce2apk_Boot_smokeAddress(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    smoke_thread = 1;
    return (jlong)(uintptr_t)scratch;
}

static size_t find_entry(uint64_t addr) {
    size_t i = 0;
    while (i < count && entries[i].addr != addr) i++;
    return i;
}

static int freeze_apply(const Freeze *f, const ScanMapsView *view, int initial) {
    if (f->mode == FREEZE_EQ) {
        return scan_write_cached(f->addr, f->type, f->bits, view);
    }
    uint64_t cur_raw = 0;
    if (!scan_read_cached(f->addr, f->type, &cur_raw, view)) return 0;
    int violated = 0;
    if (ce2_type_is_float(f->type)) {
        double cur_val = ce2_type_as_double(cur_raw, f->type);
        if (f->mode == FREEZE_GTE) violated = (isnan(cur_val) || cur_val < f->target_f64);
        else if (f->mode == FREEZE_LTE) violated = (isnan(cur_val) || cur_val > f->target_f64);
    } else {
        uint64_t eff_raw = f->xor_active
            ? ((cur_raw ^ f->xor_key) & ce2_type_mask(f->type))
            : cur_raw;
        int64_t cur_val = ce2_type_signed(eff_raw, f->type);
        if (f->mode == FREEZE_GTE) violated = (cur_val < f->target_i64);
        else if (f->mode == FREEZE_LTE) violated = (cur_val > f->target_i64);
    }
    if (!violated) {
        return initial ? scan_can_write(f->addr, f->type) : 1;
    }
    return scan_write_cached(f->addr, f->type, f->bits, view);
}

static void *restore(void *unused) {
    (void)unused;
    ce2apk_region *regs = malloc(CE2APK_MAX_REGIONS * sizeof *regs);
    for (;;) {
        pthread_mutex_lock(&freeze_lock);
        while (!count && !stopping) pthread_cond_wait(&ready, &freeze_lock);
        if (stopping) {
            pthread_mutex_unlock(&freeze_lock);
            break;
        }
        // 每轮只解析一次 maps，避免每个冻结条目都 fopen 一遍。
        int nregs = regs ? ce2apk_read_maps(regs, CE2APK_MAX_REGIONS) : -1;
        ScanMapsView view = { regs, nregs > 0 ? nregs : 0, nregs == CE2APK_MAX_REGIONS };
        // Keep the lock through writes so unfreeze waits for pending writes.
        for (size_t i = 0; i < count; i++) {
            Freeze *f = &entries[i];
            int ok = freeze_apply(f, nregs > 0 ? &view : NULL, 0);
            if (!ok) f->failures++;
        }
        pthread_mutex_unlock(&freeze_lock);
        usleep(10000);
    }
    free(regs);
    return NULL;
}

static jint freeze_entry(const Freeze *spec) {
    pthread_mutex_lock(&freeze_lock);
    int ok = 0;
    if (!stopping) {
        size_t i = find_entry(spec->addr);
        if (i == capacity) {
            if (capacity > SIZE_MAX / sizeof(Freeze) / 2) goto done;
            size_t cap = capacity ? capacity * 2 : 16;
            Freeze *p = realloc(entries, cap * sizeof *p);
            if (!p) goto done;
            entries = p;
            capacity = cap;
        }
        if (!started) {
            if (pthread_create(&freeze_thread, NULL, restore, NULL)) goto done;
            started = 1;
        }
        if (!freeze_apply(spec, NULL, 1)) goto done;
        entries[i] = *spec;
        entries[i].failures = 0;
        if (i == count) count++;
        pthread_cond_signal(&ready);
        ok = 1;
    }
done:
    pthread_mutex_unlock(&freeze_lock);
    return ok;
}

JNI(jint, freezeExDouble)(JNIEnv *env, jclass cls, jlong addr, jint type, jdouble value, jint mode) {
    (void)env; (void)cls;
    if (mode < FREEZE_EQ || mode > FREEZE_LTE) return 0;
    if (type < CE2_TYPE_I8 || type > CE2_TYPE_F64) return 0;
    uint64_t bits = 0;
    Ce2Mem m;
    ce2_mem_view(&m, 0, (uint8_t *)&bits, sizeof bits);
    if (!ce2_engine_write(&m, 0, type, value)) return 0;
    Freeze spec = {0};
    spec.addr = (uint64_t)addr;
    spec.type = type;
    spec.mode = mode;
    spec.xor_active = 0;
    spec.xor_key = 0;
    spec.target_i64 = ce2_type_is_float(type) ? 0 : ce2_jlong(value);
    spec.target_f64 = ce2_type_is_float(type) ? ce2_type_round_for(value, type) : 0.0;
    spec.bits = bits;
    return freeze_entry(&spec);
}

JNI(jint, freezeExLong)(JNIEnv *env, jclass cls, jlong addr, jint type, jlong plainValue,
                        jint mode, jboolean xorActive, jlong xorKey) {
    (void)env; (void)cls;
    if (mode < FREEZE_EQ || mode > FREEZE_LTE) return 0;
    if (type < CE2_TYPE_I8 || type > CE2_TYPE_F64) return 0;
    uint64_t bits = 0;
    Ce2Mem m;
    ce2_mem_view(&m, 0, (uint8_t *)&bits, sizeof bits);
    Freeze spec = {0};
    spec.addr = (uint64_t)addr;
    spec.type = type;
    spec.mode = mode;
    if (ce2_type_is_float(type)) {
        if (xorActive) return 0;
        double number = type == CE2_TYPE_F32 ? (double)(float)plainValue : (double)plainValue;
        if (!ce2_engine_write(&m, 0, type, number)) return 0;
        spec.target_f64 = number;
    } else {
        int64_t pv = (int64_t)plainValue;
        if (pv < ce2_type_min(type) || pv > ce2_type_max(type)) return 0;
        uint64_t mask = ce2_type_mask(type);
        uint64_t k = xorActive ? ((uint64_t)xorKey & mask) : 0;
        uint64_t encoded = xorActive ? (((uint64_t)pv ^ k) & mask) : ((uint64_t)pv & mask);
        ce2_mem_write_raw(&m, 0, ce2_type_size(type), encoded);
        spec.xor_active = xorActive ? 1 : 0;
        spec.xor_key = k;
        spec.target_i64 = pv;
    }
    spec.bits = bits;
    return freeze_entry(&spec);
}

JNI(jint, freeze)(JNIEnv *env, jclass cls, jlong addr, jint type, jdouble value) {
    return Java_com_ce2apk_core_Native_freezeExDouble(env, cls, addr, type, value, FREEZE_EQ);
}

JNI(jint, freezeLong)(JNIEnv *env, jclass cls, jlong addr, jint type, jlong value) {
    return Java_com_ce2apk_core_Native_freezeExLong(env, cls, addr, type, value, FREEZE_EQ, JNI_FALSE, 0);
}

JNI(jint, unfreeze)(JNIEnv *env, jclass cls, jlong addr) {
    (void)env; (void)cls;
    pthread_mutex_lock(&freeze_lock);
    size_t i = find_entry((uint64_t)addr);
    int found = i < count;
    if (found) entries[i] = entries[--count];
    pthread_mutex_unlock(&freeze_lock);
    return found;
}

JNI(void, unfreezeAll)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&freeze_lock);
    // A UI freeze may have arrived since the smoke thread checked frozenCount.
    if (!smoke_thread || (count == 2 &&
            find_entry((uintptr_t)&scratch[0]) < count &&
            find_entry((uintptr_t)&scratch[1]) < count)) count = 0;
    pthread_mutex_unlock(&freeze_lock);
}

JNI(jint, frozenCount)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    pthread_mutex_lock(&freeze_lock);
    jint n = (jint)count;
    pthread_mutex_unlock(&freeze_lock);
    return n;
}

void freeze_shutdown(void) {
    pthread_mutex_lock(&freeze_lock);
    stopping = 1;
    pthread_cond_broadcast(&ready);
    int had = started;
    pthread_t t = freeze_thread;
    pthread_mutex_unlock(&freeze_lock);
    if (had) pthread_join(t, NULL);
    pthread_mutex_lock(&freeze_lock);
    free(entries);
    entries = NULL;
    count = capacity = 0;
    started = 0;
    pthread_mutex_unlock(&freeze_lock);
}

JNI(jint, probeStart)(JNIEnv *env, jclass cls, jlong addr, jint type, jint duration) {
    (void)env; (void)cls;
    return probe_start((uint64_t)addr, type, duration);
}

JNI(jint, probeCancel)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return probe_cancel();
}

JNI(jboolean, probeRunning)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return probe_running();
}

JNI(jstring, probeResult)(JNIEnv *env, jclass cls) {
    (void)cls;
    char buf[384];
    if (!probe_result(buf, sizeof buf)) return NULL;
    jstring s = (*env)->NewStringUTF(env, buf);
    if (!s || (*env)->ExceptionCheck(env)) {
        if (s) (*env)->DeleteLocalRef(env, s);
        clear_exception(env);
        return NULL;
    }
    return s;
}

JNI(jlong, scanFirstBytes)(JNIEnv *env, jclass cls, jbyteArray pat, jbyteArray mask) {
    (void)cls;
    if (!pat || !mask) return -1;
    jsize len = (*env)->GetArrayLength(env, pat);
    if ((*env)->ExceptionCheck(env)) { clear_exception(env); return -1; }
    if (len < 1 || len > SCAN_PATTERN_MAX || len != (*env)->GetArrayLength(env, mask)) {
        if ((*env)->ExceptionCheck(env)) clear_exception(env);
        return -1;
    }
    uint8_t bytes[SCAN_PATTERN_MAX], flags[SCAN_PATTERN_MAX];
    (*env)->GetByteArrayRegion(env, pat, 0, len, (jbyte *)bytes);
    if ((*env)->ExceptionCheck(env)) { clear_exception(env); return -1; }
    (*env)->GetByteArrayRegion(env, mask, 0, len, (jbyte *)flags);
    if ((*env)->ExceptionCheck(env)) { clear_exception(env); return -1; }
    return scan_first_bytes(bytes, flags, len);
}

JNI(jint, scanUndo)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_undo();
}

JNI(jint, scanUndoDepth)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return (jint)scan_undo_depth();
}

JNI(void, setBigEndian)(JNIEnv *env, jclass cls, jboolean enabled) {
    (void)env; (void)cls;
    scan_set_big_endian(enabled ? 1 : 0);
}

JNI(jboolean, isBigEndian)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_is_big_endian() ? JNI_TRUE : JNI_FALSE;
}

static jlongArray copy_u64_to_jlong_array(JNIEnv *env, uint64_t *vals, int64_t total) {
    if (total < 0) return NULL;
    jint n = (jint)total;
    jlongArray result = (*env)->NewLongArray(env, n);
    if (!result || (*env)->ExceptionCheck(env)) {
        if (result) (*env)->DeleteLocalRef(env, result);
        clear_exception(env);
        free(vals);
        return NULL;
    }
    for (jint i = 0; i < n; ) {
        jlong buf[256];
        jint len = n - i > 256 ? 256 : n - i;
        for (jint j = 0; j < len; j++) buf[j] = (jlong)vals[i + j];
        (*env)->SetLongArrayRegion(env, result, i, len, buf);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, result);
            clear_exception(env);
            free(vals);
            return NULL;
        }
        i += len;
    }
    free(vals);
    return result;
}

JNI(jlongArray, resultPrevRaws)(JNIEnv *env, jclass cls, jint from, jint count) {
    (void)cls;
    uint64_t *vals = NULL;
    int64_t total = scan_copy_prev_raws(from, count, &vals);
    return copy_u64_to_jlong_array(env, vals, total);
}

JNI(jlongArray, resultFirstRaws)(JNIEnv *env, jclass cls, jint from, jint count) {
    (void)cls;
    uint64_t *vals = NULL;
    int64_t total = scan_copy_first_raws(from, count, &vals);
    return copy_u64_to_jlong_array(env, vals, total);
}

JNI(jint, scanCancel)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_cancel();
}

JNI(jint, scanProgress)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_progress();
}

#include <dlfcn.h>
#include <stdio.h>

JNI(jstring, il2cppProbe)(JNIEnv *env, jclass cls) {
    (void)cls;
    int found = dlsym(RTLD_DEFAULT, "il2cpp_domain_get") ||
                dlsym(RTLD_DEFAULT, "il2cpp_class_from_name") ||
                dlsym(RTLD_DEFAULT, "il2cpp_field_get_offset");
    return (*env)->NewStringUTF(env, found ? "il2cpp" : "");
}

static int il2cpp_lower(int c) {
    return (c >= 'A' && c <= 'Z') ? (c + ('a' - 'A')) : c;
}

static int il2cpp_contains_ci(const char *hay, const char *needle) {
    if (!needle || !*needle) return 1;
    if (!hay) return 0;
    size_t nlen = strlen(needle);
    for (const char *p = hay; *p; p++) {
        size_t i = 0;
        while (i < nlen && p[i] &&
               il2cpp_lower((unsigned char)p[i]) == il2cpp_lower((unsigned char)needle[i])) {
            i++;
        }
        if (i == nlen) return 1;
    }
    return 0;
}

static size_t il2cpp_escape_ascii(const char *in, char *out, size_t cap) {
    size_t n = 0;
    if (!in) { if (cap) out[0] = 0; return 0; }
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

#define LOAD_SYM(var, name) do { \
    void *_sym = dlsym(RTLD_DEFAULT, name); \
    if (!_sym) goto empty_out; \
    memcpy(&(var), &_sym, sizeof(var)); \
} while (0)

#define LOAD_OPT_SYM(var, name) do { \
    void *_sym = dlsym(RTLD_DEFAULT, name); \
    if (_sym) memcpy(&(var), &_sym, sizeof(var)); \
} while (0)

JNI(jobjectArray, il2cppSearchClasses)(JNIEnv *env, jclass cls, jstring keyword, jint maxResults) {
    (void)cls;
    jclass strCls = (*env)->FindClass(env, "java/lang/String");
    if (!strCls || (*env)->ExceptionCheck(env)) {
        if (strCls) (*env)->DeleteLocalRef(env, strCls);
        clear_exception(env);
        return NULL;
    }

    const char *kw = NULL;
    jobjectArray empty_arr = NULL;
    char **items = NULL;
    size_t found = 0;
    void *attached_thread = NULL;
    void *(*fn_thread_current)(void) = NULL;
    void *(*fn_thread_attach)(void *) = NULL;
    void (*fn_thread_detach)(void *) = NULL;

    if (maxResults <= 0) goto empty_out;
    size_t limit = (size_t)maxResults > 64u ? 64u : (size_t)maxResults;

    void *(*fn_domain_get)(void);
    const void **(*fn_domain_get_assemblies)(const void *, size_t *);
    const void *(*fn_assembly_get_image)(const void *);
    size_t (*fn_image_get_class_count)(const void *);
    const void *(*fn_image_get_class)(const void *, size_t);
    const char *(*fn_class_get_name)(const void *);
    const char *(*fn_class_get_namespace)(const void *);
    const void *(*fn_class_get_fields)(const void *, void **);
    const char *(*fn_field_get_name)(const void *);
    size_t (*fn_field_get_offset)(const void *);

    LOAD_SYM(fn_domain_get, "il2cpp_domain_get");
    LOAD_SYM(fn_domain_get_assemblies, "il2cpp_domain_get_assemblies");
    LOAD_SYM(fn_assembly_get_image, "il2cpp_assembly_get_image");
    LOAD_SYM(fn_image_get_class_count, "il2cpp_image_get_class_count");
    LOAD_SYM(fn_image_get_class, "il2cpp_image_get_class");
    LOAD_SYM(fn_class_get_name, "il2cpp_class_get_name");
    LOAD_SYM(fn_class_get_namespace, "il2cpp_class_get_namespace");
    LOAD_SYM(fn_class_get_fields, "il2cpp_class_get_fields");
    LOAD_SYM(fn_field_get_name, "il2cpp_field_get_name");
    LOAD_SYM(fn_field_get_offset, "il2cpp_field_get_offset");
    LOAD_OPT_SYM(fn_thread_current, "il2cpp_thread_current");
    LOAD_OPT_SYM(fn_thread_attach, "il2cpp_thread_attach");
    LOAD_OPT_SYM(fn_thread_detach, "il2cpp_thread_detach");

    if (keyword) {
        kw = (*env)->GetStringUTFChars(env, keyword, NULL);
        if (!kw || (*env)->ExceptionCheck(env)) {
            clear_exception(env);
            kw = NULL;
            goto empty_out;
        }
    }

    void *domain = fn_domain_get();
    if (!domain) goto empty_out;

    if (fn_thread_attach && fn_thread_detach &&
        (!fn_thread_current || fn_thread_current() == NULL)) {
        attached_thread = fn_thread_attach(domain);
    }

    size_t asm_count = 0;
    const void **asms = fn_domain_get_assemblies(domain, &asm_count);
    if (!asms || asm_count == 0) goto empty_out;

    items = calloc(limit, sizeof *items);
    if (!items) goto empty_out;

    for (size_t ai = 0; ai < asm_count && found < limit; ai++) {
        if (!asms[ai]) continue;
        const void *img = fn_assembly_get_image(asms[ai]);
        if (!img) continue;
        size_t cls_count = fn_image_get_class_count(img);
        for (size_t ci = 0; ci < cls_count && found < limit; ci++) {
            const void *klass = fn_image_get_class(img, ci);
            if (!klass) continue;
            const char *cname = fn_class_get_name(klass);
            if (!cname || !*cname) continue;
            const char *ns = fn_class_get_namespace(klass);

            char full_raw[384];
            if (ns && *ns) snprintf(full_raw, sizeof full_raw, "%s.%s", ns, cname);
            else snprintf(full_raw, sizeof full_raw, "%s", cname);
            if (!il2cpp_contains_ci(full_raw, kw ? kw : "")) continue;

            char full_esc[512];
            il2cpp_escape_ascii(full_raw, full_esc, sizeof full_esc);

            char line[2048];
            size_t pos = (size_t)snprintf(line, sizeof line, "%s|", full_esc);
            if (pos >= sizeof line) pos = sizeof line - 1;

            void *iter = NULL;
            int fcnt = 0;
            while (fcnt < 32) {
                const void *field = fn_class_get_fields(klass, &iter);
                if (!field) break;
                const char *fname = fn_field_get_name(field);
                if (!fname || !*fname) continue;
                size_t foff = fn_field_get_offset(field);
                char fesc[256];
                il2cpp_escape_ascii(fname, fesc, sizeof fesc);
                int w = snprintf(line + pos, sizeof line - pos, "%s%s:+0x%zx",
                                 fcnt > 0 ? ";" : "", fesc, foff);
                if (w < 0 || (size_t)w >= sizeof line - pos) break;
                pos += (size_t)w;
                fcnt++;
            }

            items[found] = strdup(line);
            if (!items[found]) break;
            found++;
        }
    }

    if (attached_thread && fn_thread_detach) {
        fn_thread_detach(attached_thread);
        attached_thread = NULL;
    }

    jobjectArray arr = (*env)->NewObjectArray(env, (jsize)found, strCls, NULL);
    (*env)->DeleteLocalRef(env, strCls);
    if (kw) (*env)->ReleaseStringUTFChars(env, keyword, kw);
    if (!arr || (*env)->ExceptionCheck(env)) {
        if (arr) (*env)->DeleteLocalRef(env, arr);
        clear_exception(env);
        for (size_t i = 0; i < found; i++) free(items[i]);
        free(items);
        return NULL;
    }
    for (size_t i = 0; i < found; i++) {
        jstring js = (*env)->NewStringUTF(env, items[i]);
        free(items[i]);
        if (!js || (*env)->ExceptionCheck(env)) {
            if (js) (*env)->DeleteLocalRef(env, js);
            clear_exception(env);
            for (size_t j = i + 1; j < found; j++) free(items[j]);
            free(items);
            (*env)->DeleteLocalRef(env, arr);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, arr, (jsize)i, js);
        (*env)->DeleteLocalRef(env, js);
        if ((*env)->ExceptionCheck(env)) {
            clear_exception(env);
            for (size_t j = i + 1; j < found; j++) free(items[j]);
            free(items);
            (*env)->DeleteLocalRef(env, arr);
            return NULL;
        }
    }
    free(items);
    return arr;

empty_out:
    if (attached_thread && fn_thread_detach) {
        fn_thread_detach(attached_thread);
        attached_thread = NULL;
    }
    if (kw) (*env)->ReleaseStringUTFChars(env, keyword, kw);
    if (items) {
        for (size_t i = 0; i < found; i++) free(items[i]);
        free(items);
    }
    empty_arr = (*env)->NewObjectArray(env, 0, strCls, NULL);
    (*env)->DeleteLocalRef(env, strCls);
    if (!empty_arr || (*env)->ExceptionCheck(env)) {
        if (empty_arr) (*env)->DeleteLocalRef(env, empty_arr);
        clear_exception(env);
        return NULL;
    }
    return empty_arr;
}
#undef LOAD_SYM
#undef LOAD_OPT_SYM

static jlong snapshot(JNIEnv *env, jstring path, int load) {
    if (!path) return -1;
    const char *name = (*env)->GetStringUTFChars(env, path, NULL);
    if (!name) {
        clear_exception(env);
        return -1;
    }
    jlong result = scan_snapshot(name, load);
    (*env)->ReleaseStringUTFChars(env, path, name);
    return result;
}

JNI(jlong, snapshotSave)(JNIEnv *env, jclass cls, jstring path) {
    (void)cls;
    return snapshot(env, path, 0);
}

JNI(jlong, snapshotLoad)(JNIEnv *env, jclass cls, jstring path) {
    (void)cls;
    return snapshot(env, path, 1);
}

static int copy_anchor_bytes(JNIEnv *env, jbyteArray arr, uint8_t *buf, size_t *len_out) {
    *len_out = 0;
    if (!arr) return 1;
    jsize len = (*env)->GetArrayLength(env, arr);
    if ((*env)->ExceptionCheck(env)) {
        clear_exception(env);
        return 0;
    }
    if (len < 0 || (size_t)len > SCAN_ANCHOR_MAX_CTX) return 0;
    if (len > 0) {
        (*env)->GetByteArrayRegion(env, arr, 0, len, (jbyte *)buf);
        if ((*env)->ExceptionCheck(env)) {
            clear_exception(env);
            return 0;
        }
    }
    *len_out = (size_t)len;
    return 1;
}

JNI(jlong, relocateByAnchor)(JNIEnv *env, jclass cls,
                             jlong oldAddr, jint elemSize,
                             jbyteArray pre, jbyteArray post,
                             jlong expectedRaw, jboolean hasExpected,
                             jlong searchStart, jlong searchEnd) {
    (void)cls;
    uint8_t pre_buf[SCAN_ANCHOR_MAX_CTX], post_buf[SCAN_ANCHOR_MAX_CTX];
    size_t pre_len = 0, post_len = 0;
    if (!copy_anchor_bytes(env, pre, pre_buf, &pre_len) ||
        !copy_anchor_bytes(env, post, post_buf, &post_len)) {
        return 0;
    }
    return (jlong)scan_relocate_anchor(
        (uint64_t)oldAddr, (int)elemSize,
        pre_len ? pre_buf : NULL, pre_len,
        post_len ? post_buf : NULL, post_len,
        (uint64_t)expectedRaw, hasExpected ? 1 : 0,
        (uint64_t)searchStart, (uint64_t)searchEnd);
}

JNI(jboolean, verifyAnchor)(JNIEnv *env, jclass cls,
                            jlong oldAddr, jint elemSize,
                            jbyteArray pre, jbyteArray post) {
    (void)cls;
    uint8_t pre_buf[SCAN_ANCHOR_MAX_CTX], post_buf[SCAN_ANCHOR_MAX_CTX];
    size_t pre_len = 0, post_len = 0;
    if (!copy_anchor_bytes(env, pre, pre_buf, &pre_len) ||
        !copy_anchor_bytes(env, post, post_buf, &post_len)) {
        return JNI_FALSE;
    }
    return scan_verify_anchor(
        (uint64_t)oldAddr, (int)elemSize,
        pre_len ? pre_buf : NULL, pre_len,
        post_len ? post_buf : NULL, post_len) ? JNI_TRUE : JNI_FALSE;
}

JNI(jlongArray, scanPointersTo)(JNIEnv *env, jclass cls,
                                jlong targetAddr, jint maxOffset, jint maxResults) {
    (void)cls;
    size_t n = 0;
    uint64_t pairs[SCAN_PTR_MAX_RESULTS * 2];
    if (targetAddr != 0 && maxOffset >= 0 && maxResults > 0) {
        n = scan_pointers_to((uint64_t)targetAddr, (uint64_t)maxOffset, pairs, (size_t)maxResults);
    }
    jsize out_len = (jsize)(n * 2);
    jlongArray arr = (*env)->NewLongArray(env, out_len);
    if (!arr || (*env)->ExceptionCheck(env)) {
        if (arr) (*env)->DeleteLocalRef(env, arr);
        clear_exception(env);
        return NULL;
    }
    if (n > 0) {
        jlong buf[SCAN_PTR_MAX_RESULTS * 2];
        for (size_t i = 0; i < n * 2; i++) buf[i] = (jlong)pairs[i];
        (*env)->SetLongArrayRegion(env, arr, 0, out_len, buf);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, arr);
            clear_exception(env);
            return NULL;
        }
    }
    return arr;
}
