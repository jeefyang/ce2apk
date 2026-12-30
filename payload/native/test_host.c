#include <assert.h>
#include <signal.h>
#include <sys/mman.h>
#include <sys/wait.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>
#include <stdio.h>
#include <errno.h>
#include <string.h>
#include "probe.h"
#include "scan_session.h"

// Test-only adapters: a private maps stream per open and deterministic syscall results.
static unsigned char *arena;
static size_t page, length, prefix;
static int denied, error_code, cancel_read, change_after_write, extra_maps;
static uintptr_t hole;
#define BASE ((uintptr_t)arena)

static FILE *fixture(const char *path, const char *mode) {
    assert(!strcmp(path,"/proc/self/maps") && !strcmp(mode,"r"));
    FILE *f = tmpfile();
    assert(f);
    for (int i=0; i<extra_maps; i++)
        fprintf(f,"%x-%x r--p 0 00:00 0\n",2*i+1,2*i+2);
    fprintf(f,"%lx-%lx rw-p 0 00:00 0 [heap]\n",(unsigned long)BASE,(unsigned long)(BASE+length));
    rewind(f);
    return f;
}

static long transfer_stub(long nr, long pid, struct iovec *local, long n,
                          struct iovec *remote, long m, long flags) {
    int write_op = nr == SYS_process_vm_writev;
    assert((write_op || nr == SYS_process_vm_readv) && pid == getpid() && n==1 && m==1 && !flags);
    uintptr_t addr = (uintptr_t)remote->iov_base;
    size_t len = remote->iov_len;
    assert(addr>=BASE && addr+len<=BASE+length && local->iov_len==len);
    if (denied == (write_op ? 2 : 1)) { errno=error_code; return -1; }
    if (write_op) {
        if (len>prefix) len=prefix;
        memcpy(remote->iov_base,local->iov_base,len);
        if (change_after_write) memset(remote->iov_base,0x55,len);
    } else {
        if (cancel_read) { cancel_read=0; assert(scan_cancel()); }
        if (hole && addr<hole+page && addr+len>hole) { errno=EFAULT; return -1; }
        memcpy(local->iov_base,remote->iov_base,len);
    }
    return (long)len;
}

#define syscall transfer_stub
#include "mem_io.c"
#undef syscall
#define fopen fixture
#include "maps.c"
#include "scan_session.c"
#undef fopen

// round9: observe live allocations through reentrant JNI calls.
static ce2apk_region *outer;
static int nested;
static int observe_maps(ce2apk_region *regs, int cap) {
    assert(regs && regs!=outer);
    if (!outer) outer=regs;
    else nested++;
    return ce2apk_read_maps(regs,cap);
}
#define ce2apk_read_maps observe_maps
#include "jni_core.c"
#undef ce2apk_read_maps

static jclass reenter(JNIEnv *env, const char *name) {
    assert(!strcmp(name,"java/lang/String"));
    if (!nested) Java_com_ce2apk_core_Native_scannableMaps(env,NULL);
    return NULL;
}
static jboolean no_exception(JNIEnv *env) { (void)env; return 0; }

static void maps_properties(void) {
    struct JNINativeInterface_ api = {.FindClass=reenter,.ExceptionCheck=no_exception};
    JNIEnv env=&api;
    Java_com_ce2apk_core_Native_scannableMaps(&env,NULL);
    assert(nested==1);
    // round9: no truncated escapes or invalid UTF-8 reach NewStringUTF.
    for (int i=1; i<256; i++) for (size_t cap=1; cap<=6; cap++) {
        char in[]={(char)i,0}, out[7], want[6];
        if (i>=32 && i<127) snprintf(want,sizeof want,"%c",i);
        else snprintf(want,sizeof want,"\\x%02X",i);
        if (strlen(want)>=cap) want[0]=0;
        assert(escape_name(in,out,cap)==strlen(want) && !strcmp(out,want));
    }
    // round11: truncated freeze cache falls back to the full stream.
    ce2apk_region *regs=calloc(CE2APK_MAX_REGIONS,sizeof *regs);
    assert(regs);
    for (extra_maps=4095; extra_maps<=4097; extra_maps++) {
        int n=ce2apk_read_maps(regs,CE2APK_MAX_REGIONS);
        assert(n==4096);
        ScanMapsView view={regs,n,0};
        assert(scan_write_cached(BASE,3,42,&view)==(extra_maps<4096));
        view.truncated=1;
        assert(scan_write_cached(BASE,3,43,&view) && arena[0]==43);
    }
    extra_maps=0;
    free(regs);
}

// round9/11: failed chunks split into pages, no stale bytes, undo survives empty scans.
static void snapshots(void) {
    memset(arena,7,length);
    for (size_t i=0; i<length; i+=page) {
        hole=BASE+i;
        assert(scan_first(0,1,CE2_EXACT,7,0)==(int64_t)(length-page));
        assert(scan_incomplete());
        for (size_t j=0; j<scan_count(); j++) assert(scan_addr(j)==BASE+j+(j>=i?page:0));
        hole=0;
        assert(scan_next(CE2_CHANGED,0)==0 && scan_incomplete());
        assert(scan_next(CE2_SAME,0)==0 && scan_undo() && !scan_undo());
        assert(scan_count()==length-page);
        cancel_read=1;
        assert(scan_first(0,1,CE2_UNKNOWN,0,0)==-1 && scan_count()==length-page);
        assert(scan_progress()==-1);
        scan_clear();
    }
    // round9: late progress/finish from a cancelled generation cannot finish its successor.
    for (int i=1; i<100; i++) {
        uint64_t old=begin_scan();
        assert(scan_cancel() && !begin_scan());
        finish_locked(old);
        uint64_t fresh=begin_scan();
        set_progress(fresh,i);
        set_progress(old,0);
        finish_locked(old);
        assert(scan_progress()==i && !begin_scan());
        finish_locked(fresh);
    }
}

// round9/11: interval exclusion, pre-write compare, exact partial lengths and rollback.
static void probes(void) {
    uint64_t zero=0, value=UINT64_MAX;
    for (size_t w=1; w<=8; w*=2) {
        assert(scan_probe_begin(BASE+8,w));
        for (size_t j=1; j<8+w; j++) {
            assert(!scan_probe_begin(BASE+j,8));
            assert(!scan_write_bytes(BASE+j,&zero,8));
        }
        scan_probe_end(BASE+8,w);
        for (int j=0; j<8; j++) assert(scan_probe_begin(BASE+j*w,w));
        assert(!scan_probe_begin(BASE+8*w,w));
        for (int j=0; j<8; j++) scan_probe_end(BASE+j*w,w);
        assert(scan_probe_begin(BASE,w));
        for (prefix=0; prefix<=w; prefix++) {
            memset(arena,0,w);
            assert(ce2_vm_write(BASE,&value,w)==prefix);
            memset(arena,0,w);
            assert(scan_probe_write(BASE,&value,&zero,w)==WRITE_CONFLICT);
            WriteStatus status=scan_probe_write(BASE,&zero,&value,w);
            assert(status==(!prefix ? WRITE_NONE : prefix<w ? WRITE_PARTIAL : WRITE_OK));
            for (size_t j=0; j<w; j++) assert(arena[j]==(j<prefix ? 255 : 0));
        }
        scan_probe_end(BASE,w);
    }
    prefix=SIZE_MAX;
    change_after_write=1;
    for (int t=0; t<4; t++) {
        memset(arena,0,8);
        assert(probe_start(BASE,t,2));
        while (probe_running()) usleep(1000);
        char result[512];
        assert(probe_result(result,sizeof result) && strstr(result,"restore=conflict"));
        assert(arena[0]==0x55);
    }
    probe_shutdown();
    change_after_write=0;
}

static volatile sig_atomic_t seen;
static void handler(int sig) { seen=sig; }
static void detailed(int sig,siginfo_t *info,void *ctx) {
    if (info && ctx) seen=sig;
}

// round13: isolate real default termination from the runner.
static void signals(void) {
    int sigs[]={SIGBUS,SIGSEGV};
    for (int i=0; i<2; i++) for (int kind=0; kind<4; kind++) {
        int sig=sigs[i], status;
        pid_t child=fork();
        assert(child>=0);
        if (!child) {
            struct sigaction old={0};
            old.sa_handler=kind==0 ? SIG_DFL : kind==1 ? SIG_IGN : handler;
            if (kind==3) { old.sa_flags=SA_SIGINFO; old.sa_sigaction=detailed; }
            assert(!sigaction(sig,&old,NULL));
            unsigned char b[8];
            assert(!mprotect(arena+page,page,PROT_NONE));
            for (int j=0; j<8; j++) {
                assert(!ce2_guarded_read(b,arena+page-j,8));
                assert(ce2_guarded_read(b,arena,8) && !memcmp(b,arena,8));
            }
            raise(sig);
            _exit(seen==(kind>=2 ? sig : 0) ? 0 : 1);
        }
        assert(waitpid(child,&status,0)==child);
        if (!kind) assert(WIFSIGNALED(status) && WTERMSIG(status)==sig);
        else assert(WIFEXITED(status) && !WEXITSTATUS(status));
    }
}

extern jint Java_com_ce2apk_core_Native_freezeLong(JNIEnv*,jclass,jlong,jint,jlong);
// round9/11: independent read/write degradation; freezeLong must fail closed.
static void directions(void) {
    int errors[]={EPERM,ENOSYS,EFAULT};
    for (int i=0; i<3; i++) for (denied=1; denied<=2; denied++) {
        atomic_store(&disabled,0);
        error_code=errors[i];
        unsigned char b=9;
        arena[0]=3;
        assert(ce2_vm_read(BASE,&b,1)==(denied!=1 || i!=2));
        assert(ce2_vm_write(BASE,&b,1)==(size_t)(denied!=2));
        assert(atomic_load(&disabled)==(i==2 ? 0 : denied));
        assert(!Java_com_ce2apk_core_Native_freezeLong(NULL,NULL,BASE,3,INT64_MAX));
    }
    denied=0;
    atomic_store(&disabled,0);
    assert(Java_com_ce2apk_core_Native_freezeLong(NULL,NULL,BASE,3,INT64_MAX));
    freeze_shutdown();
    assert(scan_read(BASE,3)==INT64_MAX);
}

int main(void) {
    page=sysconf(_SC_PAGESIZE);
    length=page*5;
    arena=mmap(NULL,length,PROT_READ|PROT_WRITE,MAP_PRIVATE|MAP_ANONYMOUS,-1,0);
    assert(arena!=MAP_FAILED);
    prefix=SIZE_MAX;
    signals();
    maps_properties();
    snapshots();
    probes();
    directions();
    munmap(arena,length);
    puts("native properties: signals maps snapshots probes directions PASS");
}
