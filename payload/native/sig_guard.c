#include "mem_io.h"
#include <jni.h>
#include <pthread.h>
#include <setjmp.h>
#include <signal.h>
#include <stdatomic.h>
#include <sys/mman.h>
#include <unistd.h>

// NDK API 24 emulated TLS can allocate or lock in a signal handler.
// Publish only fully initialized frames, indexed by Linux thread ID.
_Static_assert(ATOMIC_INT_LOCK_FREE == 2, "signal handler requires lock-free int");
typedef struct {
    atomic_int owner;
    atomic_int armed;
    uintptr_t start;
    size_t length;
    sigjmp_buf resume;
} Frame;
enum { SLOTS = 32, STACK_BYTES = 65536 };
static Frame frames[SLOTS];
static struct sigaction old_segv, old_bus;
static pthread_once_t once = PTHREAD_ONCE_INIT;
static int ready;

static void fault(int sig, siginfo_t *info, void *context) {
    if (info && info->si_code > 0) {
        int tid = gettid();
        for (int i = 0; i < SLOTS; ++i) {
            Frame *f = &frames[i];
            if (atomic_load(&f->owner) != tid || !atomic_load(&f->armed)) continue;
            if ((uintptr_t)info->si_addr - f->start < f->length) {
                atomic_store(&f->armed, 0);
                siglongjmp(f->resume, 1);
            }
        }
    }
    const struct sigaction *old = sig == SIGBUS ? &old_bus : &old_segv;
    if (old->sa_handler == SIG_IGN) return;
    if (old->sa_handler == SIG_DFL) {
        sigaction(sig, old, NULL);
        raise(sig);
        return;
    }
    if (old->sa_flags & SA_SIGINFO) old->sa_sigaction(sig, info, context);
    else old->sa_handler(sig);
}

static void install(void) {
    struct sigaction act = {0};
    act.sa_sigaction = fault;
    act.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESTART;
    sigemptyset(&act.sa_mask);
    if (sigaction(SIGSEGV, &act, &old_segv)) return;
    if (sigaction(SIGBUS, &act, &old_bus)) {
        sigaction(SIGSEGV, &old_segv, NULL);
        return;
    }
    ready = 1;
}

static int ensure_guard(void) {
    return pthread_once(&once, install) == 0 && ready;
}

static int copy_bytes(Frame *f, unsigned char *dst, const volatile unsigned char *src) {
    if (sigsetjmp(f->resume, 1)) return 0;
    atomic_store(&f->armed, 1);
    for (size_t i = 0; i < f->length; ++i) dst[i] = src[i];
    atomic_store(&f->armed, 0);
    return 1;
}

int ce2_guarded_read(void *dst, const void *src, size_t len) {
    if (!dst || !src || !len || len - 1 > UINTPTR_MAX - (uintptr_t)src ||
        !ensure_guard()) return 0;
    stack_t previous;
    if (sigaltstack(NULL, &previous) || (previous.ss_flags & SS_ONSTACK)) return 0;
    int tid = gettid();
    Frame *f = NULL;
    for (int i = 0; i < SLOTS; ++i) {
        int free_slot = 0;
        if (atomic_compare_exchange_strong(&frames[i].owner, &free_slot, tid)) {
            f = &frames[i];
            break;
        }
    }
    if (!f) return 0;
    int ok = 0;
    // Alternate stacks are per thread. Restore the runtime's stack on both exits.
    stack_t alt = { .ss_size = STACK_BYTES };
    if ((previous.ss_flags & SS_DISABLE) || previous.ss_size < STACK_BYTES) {
        alt.ss_sp = mmap(NULL, STACK_BYTES, PROT_READ | PROT_WRITE,
                         MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (alt.ss_sp == MAP_FAILED) goto done;
        if (sigaltstack(&alt, NULL)) {
            munmap(alt.ss_sp, STACK_BYTES);
            goto done;
        }
    }
    f->start = (uintptr_t)src;
    f->length = len;
    ok = copy_bytes(f, dst, src);
    if (alt.ss_sp) {
        if (sigaltstack(&previous, NULL)) ok = 0;
        else munmap(alt.ss_sp, STACK_BYTES);
    }
done:
    atomic_store(&f->owner, 0);
    return ok;
}

JNIEXPORT jboolean JNICALL Java_com_ce2apk_core_Native_sigGuard(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return ensure_guard();
}

#ifdef CE2_SMOKE
JNIEXPORT jboolean JNICALL Java_com_ce2apk_Boot_guardTest(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    unsigned char byte = 0;
    size_t n = (size_t)sysconf(_SC_PAGESIZE);
    unsigned char *p = mmap(NULL, n, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) return JNI_FALSE;
    int ok = !ce2_guarded_read(&byte, NULL, 1) && !ce2_guarded_read(&byte, p, 1)
             && !mprotect(p, n, PROT_READ | PROT_WRITE);
    if (ok) {
        *p = 73;
        ok = ce2_guarded_read(&byte, p, 1) && byte == 73;
    }
    munmap(p, n);
    return ok;
}
#endif
