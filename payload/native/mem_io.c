#include "mem_io.h"

#include <errno.h>
#include <stdatomic.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#define MEM_LOG_WARN(fmt, ...) \
    __android_log_print(ANDROID_LOG_WARN, "CE2APK", fmt, ##__VA_ARGS__)
#else
#include <stdio.h>
#define MEM_LOG_WARN(fmt, ...) \
    fprintf(stderr, fmt "\n", ##__VA_ARGS__)
#endif

static atomic_int disabled;
enum { READ_DISABLED = 1, WRITE_DISABLED = 2 };

int ce2_vm_read_disabled(void) { return atomic_load(&disabled) & READ_DISABLED; }
int ce2_vm_degraded(void) { return atomic_load(&disabled) != 0; }


static size_t transfer(uint64_t addr, void *buf, size_t len, int direction) {
    if (!addr || !buf || !len || addr > UINTPTR_MAX || len - 1 > UINTPTR_MAX - addr ||
        (atomic_load(&disabled) & direction)) return 0;
    struct iovec local = { buf, len };
    struct iovec remote = { (void *)(uintptr_t)addr, len };
    long nr = direction == READ_DISABLED ? SYS_process_vm_readv : SYS_process_vm_writev;
    ssize_t n = syscall(nr, (long)getpid(), &local, 1L, &remote, 1L, 0L);
    if (n >= 0) return (size_t)n;
    int err = errno;
    if ((err == EPERM || err == ENOSYS) && !(atomic_fetch_or(&disabled, direction) & direction))
        MEM_LOG_WARN("[mem] process_vm_%sv disabled (errno=%d)",
                     direction == READ_DISABLED ? "read" : "write", err);
    return 0;
}

int ce2_vm_read(uint64_t addr, void *buf, size_t len) {
    if (!len || addr > UINTPTR_MAX) return 0;
    if (transfer(addr, buf, len, READ_DISABLED) == len) return 1;
    return ce2_vm_read_disabled() &&
           ce2_guarded_read(buf, (const void *)(uintptr_t)addr, len);
}

size_t ce2_vm_write(uint64_t addr, const void *buf, size_t len) {
    return transfer(addr, (void *)buf, len, WRITE_DISABLED);
}


