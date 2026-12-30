#include <jni.h>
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

JNI(jlong, scanNext)(JNIEnv *env, jclass cls, jint mode, jdouble v) {
    (void)env; (void)cls;
    return scan_next(mode, v);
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

typedef struct {
    uint64_t addr;
    int type;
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
            int ok = scan_write_cached(f->addr, f->type, f->bits, nregs > 0 ? &view : NULL);
            if (!ok) f->failures++;
        }
        pthread_mutex_unlock(&freeze_lock);
        usleep(10000);
    }
    free(regs);
    return NULL;
}

static jint freeze_bits(uint64_t addr, int type, uint64_t bits) {
    pthread_mutex_lock(&freeze_lock);
    int ok = 0;
    if (!stopping) {
        size_t i = find_entry((uint64_t)addr);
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
        if (!scan_write_cached(addr, type, bits, NULL)) goto done;
        entries[i] = (Freeze){(uint64_t)addr, type, bits, 0};
        if (i == count) count++;
        pthread_cond_signal(&ready);
        ok = 1;
    }
done:
    pthread_mutex_unlock(&freeze_lock);
    return ok;
}

JNI(jint, freeze)(JNIEnv *env, jclass cls, jlong addr, jint type, jdouble value) {
    (void)env; (void)cls;
    uint64_t bits = 0;
    Ce2Mem m;
    ce2_mem_view(&m, 0, (uint8_t *)&bits, sizeof bits);
    if (type < CE2_TYPE_I8 || type > CE2_TYPE_F64 ||
        !ce2_engine_write(&m, 0, type, value)) return 0;
    return freeze_bits(addr, type, bits);
}

JNI(jint, freezeLong)(JNIEnv *env, jclass cls, jlong addr, jint type, jlong value) {
    (void)env; (void)cls;
    uint64_t bits = 0;
    Ce2Mem m;
    ce2_mem_view(&m, 0, (uint8_t *)&bits, sizeof bits);
    if (type == CE2_TYPE_F32 || type == CE2_TYPE_F64) {
        double number = type == CE2_TYPE_F32 ? (double)(float)value : (double)value;
        if (!ce2_engine_write(&m, 0, type, number)) return 0;
    } else if (!ce2_engine_write_long(&m, 0, type, value)) return 0;
    return freeze_bits(addr, type, bits);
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

JNI(jint, scanCancel)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_cancel();
}

JNI(jint, scanProgress)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return scan_progress();
}

#include <dlfcn.h>

JNI(jstring, il2cppProbe)(JNIEnv *env, jclass cls) {
    (void)cls;
    int found = dlsym(RTLD_DEFAULT, "il2cpp_domain_get") ||
                dlsym(RTLD_DEFAULT, "il2cpp_class_from_name") ||
                dlsym(RTLD_DEFAULT, "il2cpp_field_get_offset");
    return (*env)->NewStringUTF(env, found ? "il2cpp" : "");
}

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
