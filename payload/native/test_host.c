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
static int denied, error_code, cancel_read, change_after_write, extra_maps, split_maps, emu_maps, reloc_maps;
static unsigned char *reloc_buf;
static size_t reloc_len;
static unsigned char *dalvik_buf;
static size_t dalvik_len;
static unsigned char *so_buf;
static size_t so_len;
static uintptr_t hole;
static uintptr_t worker_stack;
static int64_t search_arg;
#define BASE ((uintptr_t)arena)

typedef struct { uint64_t start, size; const char *perms; const char *name; } EmuRegion;
static const EmuRegion emu_layout[] = {
    { UINT64_C(0x10000000),  28u * 1024, "rw-p", "" },                                 /* <32KB: none */
    { UINT64_C(0x11000000),  32u * 1024, "rw-p", "" },                                 /* 32KB: SMALL */
    { UINT64_C(0x12000000), 256u * 1024, "rw-s", "/memfd:jit-cache (deleted)" },       /* jit-cache: excluded */
    { UINT64_C(0x13000000), 256u * 1024, "rw-s", "/memfd:jit-zygote-cache (deleted)" },/* jit-zygote-cache: excluded */
    { UINT64_C(0x14000000), 256u * 1024, "rw-p", "[anon:jit-code-cache]" },            /* jit-code-cache: excluded */
    { UINT64_C(0x15000000), 512u * 1024, "rw-s", "/dev/ashmem/gba_ram (deleted)" },    /* 512KB: SMALL */
    { UINT64_C(0x16000000), 516u * 1024, "rw-p", "" },                                 /* 516KB: none */
    { UINT64_C(0x18000000),   1u * 1024 * 1024, "rw-p", "" },                          /* 1MB: MED */
    { UINT64_C(0x19000000),   8u * 1024 * 1024, "rw-s", "/dev/ashmem/n64_ram" },       /* 8MB: MED */
    { UINT64_C(0x1a000000),   8u * 1024 * 1024 + 4096, "rw-p", "" },                   /* 8MB+4K: none */
    { UINT64_C(0x20000000),  16u * 1024 * 1024, "rw-p", "" },                          /* 16MB: LARGE */
    { UINT64_C(0x24000000),  64u * 1024 * 1024, "rw-s", "/memfd:psp_ram (deleted)" },  /* 64MB: LARGE */
    { UINT64_C(0x2c000000),  64u * 1024 * 1024 + 4096, "rw-p", "" }                    /* 64MB+4K: none */
};
static const int32_t EMU_MARKER = 0x55AA1357;

static FILE *fixture(const char *path, const char *mode) {
    assert(!strcmp(path,"/proc/self/maps") && !strcmp(mode,"r"));
    FILE *f = tmpfile();
    assert(f);
    for (int i=0; i<extra_maps; i++)
        fprintf(f,"%x-%x r--p 0 00:00 0\n",2*i+1,2*i+2);
    if (reloc_maps) {
        struct { uintptr_t b; size_t l; const char *name; } segs[3] = {
            {(uintptr_t)dalvik_buf, dalvik_len, "[anon:dalvik-main space]"},
            {(uintptr_t)reloc_buf,  reloc_len,  ""},
            {(uintptr_t)so_buf,     so_len,     "/data/app/com.game/lib/arm64/libil2cpp.so"}
        };
        for (int a = 0; a < 3; a++) {
            for (int b = a + 1; b < 3; b++) {
                if (segs[b].b < segs[a].b) {
                    uintptr_t tb = segs[a].b; size_t tl = segs[a].l; const char *tn = segs[a].name;
                    segs[a].b = segs[b].b; segs[a].l = segs[b].l; segs[a].name = segs[b].name;
                    segs[b].b = tb; segs[b].l = tl; segs[b].name = tn;
                }
            }
        }
        for (int a = 0; a < 3; a++) {
            if (segs[a].name[0])
                fprintf(f,"%lx-%lx rw-p 0 00:00 0 %s\n",
                        (unsigned long)segs[a].b,(unsigned long)(segs[a].b+segs[a].l),segs[a].name);
            else
                fprintf(f,"%lx-%lx rw-p 0 00:00 0\n",
                        (unsigned long)segs[a].b,(unsigned long)(segs[a].b+segs[a].l));
        }
    } else if (emu_maps) {
        for (size_t i = 0; i < sizeof(emu_layout) / sizeof(emu_layout[0]); i++) {
            const EmuRegion *er = &emu_layout[i];
            if (er->name[0])
                fprintf(f,"%llx-%llx %s 0 00:00 0 %s\n",
                        (unsigned long long)er->start, (unsigned long long)(er->start + er->size),
                        er->perms, er->name);
            else
                fprintf(f,"%llx-%llx %s 0 00:00 0\n",
                        (unsigned long long)er->start, (unsigned long long)(er->start + er->size),
                        er->perms);
        }
    } else if (split_maps) {
        fprintf(f,"%lx-%lx rw-p 0 00:00 0 [anon:dalvik-main space]\n",
                (unsigned long)(BASE+0*page),(unsigned long)(BASE+1*page));
        fprintf(f,"%lx-%lx rw-s 0 00:00 0 /dev/ashmem/gba_ewram (deleted)\n",
                (unsigned long)(BASE+1*page),(unsigned long)(BASE+2*page));
        fprintf(f,"%lx-%lx rw-p 0 00:00 0 /data/app/com.game/lib/arm64/libgame.so\n",
                (unsigned long)(BASE+2*page),(unsigned long)(BASE+3*page));
        fprintf(f,"%lx-%lx rw-p 0 00:00 0\n",
                (unsigned long)(BASE+3*page),(unsigned long)(BASE+4*page));
        fprintf(f,"%lx-%lx r--p 0 00:00 0 /system/lib64/libc.so\n",
                (unsigned long)(BASE+4*page),(unsigned long)(BASE+5*page));
    } else {
        fprintf(f,"%lx-%lx rw-p 0 00:00 0 [heap]\n",(unsigned long)BASE,(unsigned long)(BASE+length));
    }
    if (worker_stack)
        fprintf(f,"%lx-%lx rw-p 0 00:00 0 [anon:stack_and_tls:42]\n",
                (unsigned long)worker_stack,(unsigned long)(worker_stack+16*page));
    rewind(f);
    return f;
}

static long transfer_stub(long nr, long pid, struct iovec *local, long n,
                          struct iovec *remote, long m, long flags) {
    int write_op = nr == SYS_process_vm_writev;
    assert((write_op || nr == SYS_process_vm_readv) && pid == getpid() && n==1 && m==1 && !flags);
    uintptr_t addr = (uintptr_t)remote->iov_base;
    size_t len = remote->iov_len;
    if (reloc_maps) {
        uintptr_t rbase = (uintptr_t)reloc_buf;
        uintptr_t dbase = (uintptr_t)dalvik_buf;
        uintptr_t sbase = (uintptr_t)so_buf;
        int in_reloc = (addr >= rbase && addr + len <= rbase + reloc_len);
        int in_dalvik = (addr >= dbase && addr + len <= dbase + dalvik_len);
        int in_so = (addr >= sbase && addr + len <= sbase + so_len);
        assert((in_reloc || in_dalvik || in_so) && local->iov_len == len);
        if (write_op) memcpy(remote->iov_base, local->iov_base, len);
        else memcpy(local->iov_base, remote->iov_base, len);
        return (long)len;
    }
    if (emu_maps && !write_op) {
        memset(local->iov_base, 0, len);
        for (size_t i = 0; i < sizeof(emu_layout) / sizeof(emu_layout[0]); i++) {
            uint64_t pos = emu_layout[i].start + 64;
            if (pos >= addr && pos + 4 <= addr + len) {
                memcpy((unsigned char *)local->iov_base + (pos - addr), &EMU_MARKER, 4);
            }
        }
        return (long)len;
    }
    // Model the scanner's argument spill without reading uninitialized stack bytes.
    if (worker_stack && addr>=worker_stack && addr<worker_stack+16*page) {
        assert(!write_op && addr==worker_stack && len>=sizeof search_arg);
        memset(local->iov_base,0,len);
        memcpy(local->iov_base,&search_arg,sizeof search_arg);
        return (long)len;
    }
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
static int observe_scannable_maps(ce2apk_region *regs, int cap) {
    assert(regs && regs!=outer);
    if (!outer) outer=regs;
    else nested++;
    return ce2apk_read_scannable_maps(regs,cap);
}
#define ce2apk_read_scannable_maps observe_scannable_maps
#include "jni_core.c"
#undef ce2apk_read_scannable_maps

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
    for (extra_maps=CE2APK_MAX_REGIONS-1; extra_maps<=CE2APK_MAX_REGIONS+1; extra_maps++) {
        int n=ce2apk_read_maps(regs,CE2APK_MAX_REGIONS);
        assert(n==CE2APK_MAX_REGIONS);
        ScanMapsView view={regs,n,0};
        assert(scan_write_cached(BASE,3,42,&view)==(extra_maps<CE2APK_MAX_REGIONS));
        view.truncated=1;
        assert(scan_write_cached(BASE,3,43,&view) && arena[0]==43);
    }
    // v0.8.5: >10000 read-only maps lines must NOT truncate trailing scannable regions.
    extra_maps = 10000;
    {
        int sn = ce2apk_read_scannable_maps(regs, CE2APK_MAX_REGIONS);
        assert(sn == 1 && regs[0].start == BASE && regs[0].end == BASE + length && regs[0].scannable == 1);
    }
    extra_maps=0;
    free(regs);

    // v0.8.5: HIT_LIMIT is 16M and exceeding it reports SCAN_ERR_HIT_LIMIT.
    _Static_assert(HIT_LIMIT == 16u * 1024 * 1024, "HIT_LIMIT must be 16M");
    {
        Session s = {.n = HIT_LIMIT - 2};
        Ce2Engine e = {.n = 3};
        Ce2Mem m = {0};
        int err = SCAN_ERR_NONE;
        assert(append(&s, &e, &m, &err) == 0 && err == SCAN_ERR_HIT_LIMIT);
    }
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

// The query itself must never survive as a hit when the game value is unchanged.
static void scan_stack_properties(void) {
    int marker;
    worker_stack=(uintptr_t)&marker/page*page-8*page;
    for (int t=CE2_TYPE_I8; t<=CE2_TYPE_I64; t++) {
        for (int align=1; align<=8; align*=2) {
            for (int n=10; n<=100; n+=30) {
                memset(arena,0,length);
                arena[align]=n;
                search_arg=n;
                assert(scan_first_long(t,align,CE2_EXACT,n,0)==1);
                assert(scan_addr(0)==BASE+align && !scan_incomplete());
                search_arg=n-1;
                assert(scan_next_long(CE2_EXACT,n-1)==0);
                assert(scan_undo());
                arena[align]=n-1;
                assert(scan_next_long(CE2_EXACT,n-1)==1 && scan_addr(0)==BASE+align);
                scan_clear();
            }
        }
    }
    worker_stack=0;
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
extern jint Java_com_ce2apk_core_Native_freezeExLong(JNIEnv*,jclass,jlong,jint,jlong,jint,jboolean,jlong);
extern jint Java_com_ce2apk_core_Native_freezeExDouble(JNIEnv*,jclass,jlong,jint,jdouble,jint);
extern void Java_com_ce2apk_core_Native_unfreezeAll(JNIEnv*,jclass);
extern jint Java_com_ce2apk_core_Native_frozenCount(JNIEnv*,jclass);
extern jint Java_com_ce2apk_core_Native_setScanScope(JNIEnv*,jclass,jint,jlong,jlong);
extern jint Java_com_ce2apk_core_Native_lastScanError(JNIEnv*,jclass);
extern jboolean Java_com_ce2apk_core_Native_scanXorActive(JNIEnv*,jclass);
extern jlong Java_com_ce2apk_core_Native_scanXorPlain(JNIEnv*,jclass);
extern jint Java_com_ce2apk_core_Native_scanXorRound(JNIEnv*,jclass);
extern jlong Java_com_ce2apk_core_Native_scanXorKeyAt(JNIEnv*,jclass,jint);
extern jlong Java_com_ce2apk_core_Native_scanXorKeyForAddr(JNIEnv*,jclass,jlong);

// v0.8.5: scope filtering (ALL / ANON_HEAP / RANGE), error diagnostics and regionForAddr.
static void scope_and_region_properties(void) {
    split_maps = 1;
    memset(arena, 0, length);

    // Place marker value 0x13572468 in every page at offset 64.
    const int32_t marker = 0x13572468;
    for (int p = 0; p < 5; p++) memcpy(arena + p * page + 64, &marker, 4);

    // 1) Invalid scope params rejected.
    assert(!scan_set_scope(-1, 0, 0));
    assert(!scan_set_scope(6, 0, 0));
    assert(!scan_set_scope(SCAN_SCOPE_RANGE, BASE + 100, BASE + 100));
    assert(!scan_set_scope(SCAN_SCOPE_RANGE, BASE + 200, BASE + 100));

    // 2) SCOPE_ALL hits pages 0, 1, 2, 3 (not read-only page 4).
    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == 4);
    assert(scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == BASE + 0 * page + 64);
    assert(scan_addr(1) == BASE + 1 * page + 64);
    assert(scan_addr(2) == BASE + 2 * page + 64);
    assert(scan_addr(3) == BASE + 3 * page + 64);
    scan_clear();

    // 3) SCOPE_ANON_HEAP hits ONLY ashmem (page 1) and anon (page 3), skipping dalvik (0) and .so (2).
    assert(scan_set_scope(SCAN_SCOPE_ANON_HEAP, 0, 0));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == 2);
    assert(scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == BASE + 1 * page + 64);
    assert(scan_addr(1) == BASE + 3 * page + 64);
    scan_clear();

    // 4) SCOPE_RANGE clips VMA boundaries precisely.
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE + 1 * page + 64, BASE + 1 * page + 68));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == 1);
    assert(scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == BASE + 1 * page + 64);
    // Changing scope after scanFirst must NOT affect scanNext (follows candidate addresses).
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE + 3 * page, BASE + 4 * page));
    assert(scan_next_long(CE2_EXACT, marker) == 1 && scan_addr(0) == BASE + 1 * page + 64);
    scan_clear();

    // Boundary just excluding marker (+65..+128) misses it -> 0 hits, ERR_NONE.
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE + 1 * page + 65, BASE + 1 * page + 128));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == 0);
    assert(scan_last_error() == SCAN_ERR_NONE);

    // P1-3 property: unaligned range_start with align in {2, 4, 8} must hit aligned targets inside range.
    const int aligns[] = {2, 4, 8};
    for (size_t ai = 0; ai < sizeof(aligns) / sizeof(aligns[0]); ai++) {
        int al = aligns[ai];
        int type = (al == 2) ? CE2_TYPE_I16 : (al == 4) ? CE2_TYPE_I32 : CE2_TYPE_I64;
        int64_t val = (al == 2) ? 0x2468 : (al == 4) ? 0x13572468 : INT64_C(0x1122334455667788);
        memset(arena + 1 * page, 0, page);
        assert(scan_write_long(BASE + 1 * page + 64, type, val));
        for (int off = 1; off < al; off++) {
            // Unaligned start before +64 (e.g. +32+off) MUST still hit aligned +64!
            assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE + 1 * page + 32 + (uint64_t)off, BASE + 1 * page + 128));
            assert(scan_first_long(type, al, CE2_EXACT, val, 0) == 1);
            assert(scan_last_error() == SCAN_ERR_NONE);
            assert(scan_addr(0) == BASE + 1 * page + 64);
            // Tiny unaligned range containing no aligned slot of width size -> 0 hits, no wrap/crash.
            assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE + 1 * page + 64 + (uint64_t)off,
                                  BASE + 1 * page + 64 + (uint64_t)al));
            assert(scan_first_long(type, al, CE2_EXACT, val, 0) == 0);
            assert(scan_last_error() == SCAN_ERR_NONE);
        }
    }
    memcpy(arena + 1 * page + 64, &marker, 4);

    // 5) SCOPE_RANGE with zero scannable intersection -> -1 + ERR_EMPTY_RANGE.
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE + 4 * page, BASE + 5 * page));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == -1);
    assert(scan_last_error() == SCAN_ERR_EMPTY_RANGE);

    // 5b) Emulator tiered scopes with zero matching regions (all pages are 4KB) -> -1 + ERR_EMPTY_RANGE.
    for (int sc = SCAN_SCOPE_EMU_SMALL; sc <= SCAN_SCOPE_EMU_LARGE; sc++) {
        assert(scan_set_scope(sc, 0, 0));
        assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == -1);
        assert(scan_last_error() == SCAN_ERR_EMPTY_RANGE);
    }

    // 6) Invalid scan args -> -1 + ERR_INVALID.
    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
    assert(scan_first(CE2_TYPE_F32, 4, CE2_XOR_EXACT, 10.0, 0) == -1);
    assert(scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_next_long(CE2_XOR_EXACT, 10) == -1);
    assert(scan_last_error() == SCAN_ERR_INVALID);

    // 7) Cancelled scan -> -1 + ERR_CANCELLED.
    cancel_read = 1;
    assert(scan_first(CE2_TYPE_I32, 4, CE2_UNKNOWN, 0, 0) == -1);
    assert(scan_last_error() == SCAN_ERR_CANCELLED);

    // 8) Busy scan -> -1 + ERR_BUSY.
    uint64_t g = begin_scan();
    assert(g != 0);
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, marker, 0) == -1);
    assert(scan_last_error() == SCAN_ERR_BUSY);
    finish_locked(g);

    // 9) regionForAddr: scannable rw-s / rw-p vs read-only / unmapped.
    char rbuf[512];
    assert(scan_region_for_addr(BASE + 1 * page + 16, rbuf, sizeof rbuf) == 1);
    assert(strstr(rbuf, " rw-s /dev/ashmem/gba_ewram (deleted)") != NULL);
    assert(scan_region_for_addr(BASE + 3 * page + 16, rbuf, sizeof rbuf) == 1);
    assert(strstr(rbuf, " rw-p ") != NULL);
    assert(scan_region_for_addr(BASE + 4 * page + 16, rbuf, sizeof rbuf) == 0 && rbuf[0] == '\0');
    assert(scan_region_for_addr(0x1000, rbuf, sizeof rbuf) == 0 && rbuf[0] == '\0');

    // Reset to default single-heap fixture and SCOPE_ALL.
    split_maps = 0;
    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
    scan_clear();

    // 10) Emulator tiered scope filtering (SMALL 32K..512K, MED 1M..8M, LARGE 16M..64M) + jit-cache exclusion.
    emu_maps = 1;
    assert(scan_set_scope(SCAN_SCOPE_EMU_SMALL, 0, 0));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, EMU_MARKER, 0) == 2);
    assert(scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == UINT64_C(0x11000000) + 64);
    assert(scan_addr(1) == UINT64_C(0x15000000) + 64);
    scan_clear();

    assert(scan_set_scope(SCAN_SCOPE_EMU_MED, 0, 0));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, EMU_MARKER, 0) == 2);
    assert(scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == UINT64_C(0x18000000) + 64);
    assert(scan_addr(1) == UINT64_C(0x19000000) + 64);
    scan_clear();

    assert(scan_set_scope(SCAN_SCOPE_EMU_LARGE, 0, 0));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, EMU_MARKER, 0) == 2);
    assert(scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == UINT64_C(0x20000000) + 64);
    assert(scan_addr(1) == UINT64_C(0x24000000) + 64);
    scan_clear();

    emu_maps = 0;
    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
}

// v0.8.5: session-level XOR scan -> rescan -> undo -> rescan -> key recovery -> write round-trip.
static uint64_t xor_rng = UINT64_C(0x9e3779b97f4a7c15);
static uint64_t next_u64(void) {
    xor_rng ^= xor_rng << 13;
    xor_rng ^= xor_rng >> 7;
    xor_rng ^= xor_rng << 17;
    return xor_rng;
}

static void xor_session_properties(void) {
    const int widths[] = {1, 2, 4, 8};
    for (int t = CE2_TYPE_I8; t <= CE2_TYPE_I64; t++) {
        int w = widths[t];
        uint64_t mask = ce2_type_mask(t);
        for (int iter = 0; iter < 8; iter++) {
            // Restrict to a 256-byte window so first scan is fast across all iterations.
            uint64_t win_start = BASE;
            uint64_t win_end = BASE + 256;
            assert(scan_set_scope(SCAN_SCOPE_RANGE, win_start, win_end));

            for (size_t i = 0; i < 256; i++) arena[i] = (unsigned char)next_u64();

            uint64_t key = next_u64();
            int64_t p1 = ce2_type_signed(next_u64(), t);
            int64_t p2 = ce2_type_signed(next_u64(), t);
            int64_t p3 = ce2_type_signed(next_u64(), t);
            if (((uint64_t)(p1 ^ p2) & mask) == 0) p2 = ce2_type_signed((uint64_t)p1 ^ 3ULL, t);
            if (((uint64_t)(p2 ^ p3) & mask) == 0) p3 = ce2_type_signed((uint64_t)p2 ^ 5ULL, t);

            size_t target_off = 32;
            size_t static_off = 64;
            size_t decoy_off  = 96;
            uint64_t enc1 = ((uint64_t)p1 ^ key) & mask;
            Ce2Mem mv;
            ce2_mem_view(&mv, BASE, arena, 256);
            ce2_mem_write_raw(&mv, (int64_t)target_off, w, enc1);
            ce2_mem_write_raw(&mv, (int64_t)static_off, w, enc1);
            ce2_mem_write_raw(&mv, (int64_t)decoy_off,  w, enc1);

            // Round 0: first XOR scan
            int64_t c0 = scan_first_long(t, w, CE2_XOR_EXACT, p1, 0);
            assert(c0 == 256 / w);
            assert(scan_last_error() == SCAN_ERR_NONE);
            assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_TRUE);
            assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == p1);
            assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 0);
            assert((uint64_t)Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + target_off)) == (key & mask));

            // Mutate: target -> p2^key, static unchanged, decoy -> wrong delta
            uint64_t enc2 = ((uint64_t)p2 ^ key) & mask;
            ce2_mem_write_raw(&mv, (int64_t)target_off, w, enc2);
            ce2_mem_write_raw(&mv, (int64_t)decoy_off,  w, (enc2 ^ 1ULL) & mask);

            // Round 1: next XOR scan
            int64_t c1 = scan_next_long(CE2_XOR_EXACT, p2);
            assert(c1 == 1 && scan_addr(0) == BASE + target_off);
            assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_TRUE);
            assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == p2);
            assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 1);
            assert((uint64_t)Java_com_ce2apk_core_Native_scanXorKeyAt(NULL, NULL, 0) == (key & mask));
            assert((uint64_t)Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + target_off)) == (key & mask));
            assert(Java_com_ce2apk_core_Native_scanXorKeyAt(NULL, NULL, 1) == 0);
            assert(Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + static_off)) == 0);

            // Undo restores round 0 state (plain == p1, round == 0, count == c0).
            assert(scan_undo() == 1);
            assert(scan_count() == (size_t)c0);
            assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_TRUE);
            assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == p1);
            assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 0);

            // Redo round 1, then advance to round 2 (p2 -> p3).
            assert(scan_next_long(CE2_XOR_EXACT, p2) == 1);
            uint64_t enc3 = ((uint64_t)p3 ^ key) & mask;
            ce2_mem_write_raw(&mv, (int64_t)target_off, w, enc3);
            assert(scan_next_long(CE2_XOR_EXACT, p3) == 1);
            assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 2);
            uint64_t recovered = (uint64_t)Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + target_off));
            assert(recovered == (key & mask));

            // Write new plain value using recovered key and signed-extended encoding.
            int64_t target_plain = ce2_type_signed(next_u64(), t);
            int64_t encoded_signed = ce2_type_signed(((uint64_t)target_plain ^ recovered) & mask, t);
            assert(scan_write_long(BASE + target_off, t, encoded_signed) == 1);
            uint64_t raw_now = scan_read(BASE + target_off, t);
            assert(ce2_type_signed((raw_now ^ key) & mask, t) == target_plain);

            // Clear resets XOR session state completely.
            scan_clear();
            assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_FALSE);
            assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == 0);
            assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 0);
            assert(Java_com_ce2apk_core_Native_scanXorKeyAt(NULL, NULL, 0) == 0);
        }
    }

    // P1-6 & XOR state transitions: out-of-range plain rejected; SAME keeps XOR; CHANGED clears XOR; undo restores XOR.
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE, BASE + 256));
    assert(scan_first_long(CE2_TYPE_I8, 1, CE2_XOR_EXACT, 128, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_first_long(CE2_TYPE_I8, 1, CE2_XOR_EXACT, -129, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_first_long(CE2_TYPE_I16, 2, CE2_XOR_EXACT, 32768, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_first_long(CE2_TYPE_I16, 2, CE2_XOR_EXACT, -32769, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_XOR_EXACT, (int64_t)INT32_MAX + 1, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_XOR_EXACT, (int64_t)INT32_MIN - 1, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);

    memset(arena, 0, 256);
    const uint64_t tk = 0x5A;
    arena[16] = (unsigned char)((42 ^ tk) & 0xFF);
    assert(scan_first_long(CE2_TYPE_I8, 1, CE2_XOR_EXACT, 42, 0) == 256);
    // Out-of-range plain on scan_next_long rejected with ERR_INVALID and keeps current session intact.
    assert(scan_next_long(CE2_XOR_EXACT, 200) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_next_long(CE2_XOR_EXACT, -200) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_TRUE && scan_count() == 256);

    arena[16] = (unsigned char)((55 ^ tk) & 0xFF);
    assert(scan_next_long(CE2_XOR_EXACT, 55) == 1 && scan_addr(0) == BASE + 16);
    assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 1);
    assert(Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + 16)) == (jlong)tk);

    // scan_next(CE2_SAME) preserves XOR active / plain / round / key.
    assert(scan_next(CE2_SAME, 0) == 1);
    assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_TRUE);
    assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == 55);
    assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 1);
    assert(Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + 16)) == (jlong)tk);

    // scan_next(CE2_CHANGED) clears XOR active state; scan_undo() restores it completely.
    arena[16] = (unsigned char)((77 ^ tk) & 0xFF);
    assert(scan_next(CE2_CHANGED, 0) == 1);
    assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_FALSE);
    assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == 0);
    assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 0);
    assert(scan_undo() == 1);
    assert(Java_com_ce2apk_core_Native_scanXorActive(NULL, NULL) == JNI_TRUE);
    assert(Java_com_ce2apk_core_Native_scanXorPlain(NULL, NULL) == 55);
    assert(Java_com_ce2apk_core_Native_scanXorRound(NULL, NULL) == 1);
    assert(Java_com_ce2apk_core_Native_scanXorKeyForAddr(NULL, NULL, (jlong)(BASE + 16)) == (jlong)tk);

    scan_clear();
    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
}

// v0.8.5: enhanced freeze (EQ / GTE / LTE, int / float / XOR).
static void freeze_ex_properties(void) {
    memset(arena, 0, 256);

    // Reject invalid mode, invalid type, out-of-range int, float+XOR, NaN/Inf.
    assert(!Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)BASE, CE2_TYPE_I32, 100, -1, JNI_FALSE, 0));
    assert(!Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)BASE, CE2_TYPE_I32, 100, 3, JNI_FALSE, 0));
    assert(!Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)BASE, CE2_TYPE_I8, 200, 0, JNI_FALSE, 0));
    assert(!Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)BASE, CE2_TYPE_F32, 100, 0, JNI_TRUE, 0x1234));
    assert(!Java_com_ce2apk_core_Native_freezeExDouble(NULL, NULL, (jlong)BASE, CE2_TYPE_F32, NAN, 1));
    assert(!Java_com_ce2apk_core_Native_freezeExDouble(NULL, NULL, (jlong)BASE, CE2_TYPE_F64, INFINITY, 2));

    // 1) Integer FREEZE_GTE: must NOT overwrite already-higher value, MUST restore lower value.
    uint64_t a_gte = BASE + 16;
    assert(scan_write_long(a_gte, CE2_TYPE_I32, 500));
    assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_gte, CE2_TYPE_I32, 100, 1, JNI_FALSE, 0));
    usleep(35000);
    assert(ce2_type_signed(scan_read(a_gte, CE2_TYPE_I32), CE2_TYPE_I32) == 500);
    // Drop below 100 -> background freeze restores to 100.
    assert(scan_write_long(a_gte, CE2_TYPE_I32, 42));
    for (int i = 0; i < 30 && ce2_type_signed(scan_read(a_gte, CE2_TYPE_I32), CE2_TYPE_I32) != 100; i++) usleep(5000);
    assert(ce2_type_signed(scan_read(a_gte, CE2_TYPE_I32), CE2_TYPE_I32) == 100);
    // Raise to 250 -> stays 250.
    assert(scan_write_long(a_gte, CE2_TYPE_I32, 250));
    usleep(35000);
    assert(ce2_type_signed(scan_read(a_gte, CE2_TYPE_I32), CE2_TYPE_I32) == 250);

    // 2) Integer FREEZE_LTE: immediately clamps if > target; does NOT overwrite if <= target.
    uint64_t a_lte = BASE + 32;
    assert(scan_write_long(a_lte, CE2_TYPE_I32, 999));
    assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_lte, CE2_TYPE_I32, 50, 2, JNI_FALSE, 0));
    assert(ce2_type_signed(scan_read(a_lte, CE2_TYPE_I32), CE2_TYPE_I32) == 50);
    assert(scan_write_long(a_lte, CE2_TYPE_I32, 10));
    usleep(35000);
    assert(ce2_type_signed(scan_read(a_lte, CE2_TYPE_I32), CE2_TYPE_I32) == 10);
    assert(scan_write_long(a_lte, CE2_TYPE_I32, 80));
    for (int i = 0; i < 30 && ce2_type_signed(scan_read(a_lte, CE2_TYPE_I32), CE2_TYPE_I32) != 50; i++) usleep(5000);
    assert(ce2_type_signed(scan_read(a_lte, CE2_TYPE_I32), CE2_TYPE_I32) == 50);

    // 3) XOR + FREEZE_GTE & FREEZE_LTE (signed i16 with non-trivial key).
    uint64_t a_xor_gte = BASE + 48;
    const uint64_t k16 = 0xBEEF;
    const uint64_t m16 = ce2_type_mask(CE2_TYPE_I16);
    // Initial plain = 300 >= target 100 -> must NOT overwrite.
    assert(scan_write_long(a_xor_gte, CE2_TYPE_I16, ce2_type_signed(((uint64_t)300 ^ k16) & m16, CE2_TYPE_I16)));
    assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_xor_gte, CE2_TYPE_I16, 100, 1, JNI_TRUE, (jlong)k16));
    usleep(35000);
    assert(ce2_type_signed((scan_read(a_xor_gte, CE2_TYPE_I16) ^ k16) & m16, CE2_TYPE_I16) == 300);
    // Drop encrypted plain to -20 (< 100) -> restores to encrypted 100.
    assert(scan_write_long(a_xor_gte, CE2_TYPE_I16, ce2_type_signed(((uint64_t)(int64_t)-20 ^ k16) & m16, CE2_TYPE_I16)));
    for (int i = 0; i < 30 && ce2_type_signed((scan_read(a_xor_gte, CE2_TYPE_I16) ^ k16) & m16, CE2_TYPE_I16) != 100; i++) usleep(5000);
    assert(ce2_type_signed((scan_read(a_xor_gte, CE2_TYPE_I16) ^ k16) & m16, CE2_TYPE_I16) == 100);

    uint64_t a_xor_lte = BASE + 64;
    // Initial plain = 500 > target 200 -> immediately clamped to encrypted 200.
    assert(scan_write_long(a_xor_lte, CE2_TYPE_I16, ce2_type_signed(((uint64_t)500 ^ k16) & m16, CE2_TYPE_I16)));
    assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_xor_lte, CE2_TYPE_I16, 200, 2, JNI_TRUE, (jlong)k16));
    assert(ce2_type_signed((scan_read(a_xor_lte, CE2_TYPE_I16) ^ k16) & m16, CE2_TYPE_I16) == 200);
    // Lower to 50 -> preserved.
    assert(scan_write_long(a_xor_lte, CE2_TYPE_I16, ce2_type_signed(((uint64_t)50 ^ k16) & m16, CE2_TYPE_I16)));
    usleep(35000);
    assert(ce2_type_signed((scan_read(a_xor_lte, CE2_TYPE_I16) ^ k16) & m16, CE2_TYPE_I16) == 50);

    // 4) Float FREEZE_GTE (f32) and FREEZE_LTE (f64).
    uint64_t a_f32 = BASE + 80;
    assert(scan_write(a_f32, CE2_TYPE_F32, 99.5));
    assert(Java_com_ce2apk_core_Native_freezeExDouble(NULL, NULL, (jlong)a_f32, CE2_TYPE_F32, 50.0, 1));
    usleep(35000);
    assert(ce2_type_as_double(scan_read(a_f32, CE2_TYPE_F32), CE2_TYPE_F32) == 99.5);
    assert(scan_write(a_f32, CE2_TYPE_F32, 12.5));
    for (int i = 0; i < 30 && ce2_type_as_double(scan_read(a_f32, CE2_TYPE_F32), CE2_TYPE_F32) != 50.0; i++) usleep(5000);
    assert(ce2_type_as_double(scan_read(a_f32, CE2_TYPE_F32), CE2_TYPE_F32) == 50.0);

    uint64_t a_f64 = BASE + 96;
    assert(scan_write(a_f64, CE2_TYPE_F64, 10.25));
    assert(Java_com_ce2apk_core_Native_freezeExDouble(NULL, NULL, (jlong)a_f64, CE2_TYPE_F64, 25.5, 2));
    usleep(35000);
    assert(ce2_type_as_double(scan_read(a_f64, CE2_TYPE_F64), CE2_TYPE_F64) == 10.25);
    assert(scan_write(a_f64, CE2_TYPE_F64, 88.75));
    for (int i = 0; i < 30 && ce2_type_as_double(scan_read(a_f64, CE2_TYPE_F64), CE2_TYPE_F64) != 25.5; i++) usleep(5000);
    assert(ce2_type_as_double(scan_read(a_f64, CE2_TYPE_F64), CE2_TYPE_F64) == 25.5);

    Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);
    assert(Java_com_ce2apk_core_Native_frozenCount(NULL, NULL) == 0);

    // 5) Signed integer MIN/MAX boundary properties (i8/i16/i32/i64, plain + XOR, GTE/LTE).
    for (int t = CE2_TYPE_I8; t <= CE2_TYPE_I64; t++) {
        int64_t lo = ce2_type_min(t), hi = ce2_type_max(t);
        uint64_t mask = ce2_type_mask(t);
        uint64_t key = UINT64_C(0xA55A1234FEDCBA98) & mask;
        for (int use_xor = 0; use_xor <= 1; use_xor++) {
            uint64_t k = use_xor ? key : 0;
            uint64_t a = BASE + 112;
            // GTE(hi): initial lo violates -> immediately clamped to hi.
            int64_t enc_lo = ce2_type_signed(((uint64_t)lo ^ k) & mask, t);
            int64_t enc_hi = ce2_type_signed(((uint64_t)hi ^ k) & mask, t);
            assert(scan_write_long(a, t, enc_lo));
            assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a, t, hi, 1, use_xor ? JNI_TRUE : JNI_FALSE, (jlong)k));
            assert(ce2_type_signed((scan_read(a, t) ^ k) & mask, t) == hi);
            Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);

            // GTE(lo): initial hi satisfies -> NOT overwritten.
            assert(scan_write_long(a, t, enc_hi));
            assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a, t, lo, 1, use_xor ? JNI_TRUE : JNI_FALSE, (jlong)k));
            assert(ce2_type_signed((scan_read(a, t) ^ k) & mask, t) == hi);
            Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);

            // LTE(lo): initial hi violates -> immediately clamped to lo.
            assert(scan_write_long(a, t, enc_hi));
            assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a, t, lo, 2, use_xor ? JNI_TRUE : JNI_FALSE, (jlong)k));
            assert(ce2_type_signed((scan_read(a, t) ^ k) & mask, t) == lo);
            Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);

            // LTE(hi): initial lo satisfies -> NOT overwritten.
            assert(scan_write_long(a, t, enc_lo));
            assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a, t, hi, 2, use_xor ? JNI_TRUE : JNI_FALSE, (jlong)k));
            assert(ce2_type_signed((scan_read(a, t) ^ k) & mask, t) == lo);
            Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);
        }
    }

    // 6) P1-5 Float special values: NaN triggers writeback on both GTE/LTE; -0.0 / ±FLT_MAX handled accurately.
    {
        uint64_t a32 = BASE + 128;
        uint32_t nan32 = 0x7FC00000u;
        // NaN in memory on registration: GTE immediately restores to 10.0.
        assert(scan_write_bytes(a32, &nan32, 4));
        assert(Java_com_ce2apk_core_Native_freezeExDouble(NULL, NULL, (jlong)a32, CE2_TYPE_F32, 10.0, 1));
        assert(ce2_type_as_double(scan_read(a32, CE2_TYPE_F32), CE2_TYPE_F32) == 10.0);
        // NaN written later: background thread restores to 10.0.
        assert(scan_write_bytes(a32, &nan32, 4));
        for (int i = 0; i < 30 && ce2_type_as_double(scan_read(a32, CE2_TYPE_F32), CE2_TYPE_F32) != 10.0; i++) usleep(5000);
        assert(ce2_type_as_double(scan_read(a32, CE2_TYPE_F32), CE2_TYPE_F32) == 10.0);
        // -FLT_MAX violates GTE(10.0) -> restores to 10.0.
        assert(scan_write(a32, CE2_TYPE_F32, -(double)FLT_MAX));
        for (int i = 0; i < 30 && ce2_type_as_double(scan_read(a32, CE2_TYPE_F32), CE2_TYPE_F32) != 10.0; i++) usleep(5000);
        assert(ce2_type_as_double(scan_read(a32, CE2_TYPE_F32), CE2_TYPE_F32) == 10.0);
        // +FLT_MAX satisfies GTE(10.0) -> preserved.
        assert(scan_write(a32, CE2_TYPE_F32, (double)FLT_MAX));
        usleep(35000);
        assert(ce2_type_as_double(scan_read(a32, CE2_TYPE_F32), CE2_TYPE_F32) == (double)FLT_MAX);
        Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);

        // LTE(0.0): NaN and +FLT_MAX restore to 0.0; -0.0 satisfies LTE(0.0) without overwriting sign bit.
        uint64_t a64 = BASE + 144;
        uint64_t nan64 = UINT64_C(0x7FF8000000000000);
        assert(scan_write_bytes(a64, &nan64, 8));
        assert(Java_com_ce2apk_core_Native_freezeExDouble(NULL, NULL, (jlong)a64, CE2_TYPE_F64, 0.0, 2));
        assert(ce2_type_as_double(scan_read(a64, CE2_TYPE_F64), CE2_TYPE_F64) == 0.0);
        uint64_t neg_zero = UINT64_C(0x8000000000000000);
        assert(scan_write_bytes(a64, &neg_zero, 8));
        usleep(35000);
        assert(scan_read(a64, CE2_TYPE_F64) == neg_zero);
        assert(scan_write(a64, CE2_TYPE_F64, (double)FLT_MAX));
        for (int i = 0; i < 30 && ce2_type_as_double(scan_read(a64, CE2_TYPE_F64), CE2_TYPE_F64) != 0.0; i++) usleep(5000);
        assert(ce2_type_as_double(scan_read(a64, CE2_TYPE_F64), CE2_TYPE_F64) == 0.0);
        Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);
    }

    // 7) Probe reservation mutual exclusion with FREEZE_GTE / FREEZE_LTE (even when constraint already satisfied).
    {
        uint64_t a_prb = BASE + 160;
        assert(scan_write_long(a_prb, CE2_TYPE_I32, 500));
        assert(scan_probe_begin(a_prb, 4));
        assert(!Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_prb, CE2_TYPE_I32, 100, 1, JNI_FALSE, 0));
        assert(!Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_prb, CE2_TYPE_I32, 999, 2, JNI_FALSE, 0));
        scan_probe_end(a_prb, 4);
        assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)a_prb, CE2_TYPE_I32, 100, 1, JNI_FALSE, 0));
        assert(ce2_type_signed(scan_read(a_prb, CE2_TYPE_I32), CE2_TYPE_I32) == 500);
        Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);
    }

    assert(Java_com_ce2apk_core_Native_frozenCount(NULL, NULL) == 0);
}

// v0.8.6 Wave 3: big-endian (i16/i32/i64/f32/f64 + T_ALL + XOR + freeze GTE/LTE) & 8-layer undo + first/prev raws.
static void big_endian_and_multi_undo_properties(void) {
    memset(arena, 0, length);
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE, BASE + 256));
    assert(scan_is_big_endian() == 0);

    // 1) Big-endian read / write / scan / rescan across i16, i32, i64, f32, f64 (including align=1!).
    scan_set_big_endian(1);
    assert(scan_is_big_endian() == 1);

    // i16: 0x1234 -> memory bytes [0x12, 0x34]
    assert(scan_write_long(BASE + 17, CE2_TYPE_I16, 0x1234));
    assert(arena[17] == 0x12 && arena[18] == 0x34);
    assert(scan_read(BASE + 17, CE2_TYPE_I16) == 0x1234);
    // align=1 unaligned big-endian scan must hit BASE + 17!
    assert(scan_first_long(CE2_TYPE_I16, 1, CE2_EXACT, 0x1234, 0) == 1 && scan_addr(0) == BASE + 17);
    assert(scan_write_long(BASE + 17, CE2_TYPE_I16, 0x1240));
    assert(scan_next_long(CE2_INC_BY, 12) == 1 && scan_addr(0) == BASE + 17);
    scan_clear();

    // i32: 0x11223344 -> memory bytes [0x11, 0x22, 0x33, 0x44]
    assert(scan_write_long(BASE + 32, CE2_TYPE_I32, 0x11223344));
    assert(arena[32] == 0x11 && arena[33] == 0x22 && arena[34] == 0x33 && arena[35] == 0x44);
    assert(scan_read(BASE + 32, CE2_TYPE_I32) == 0x11223344);
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, 0x11223344, 0) == 1 && scan_addr(0) == BASE + 32);
    // Bytes search must NOT be affected by big_endian (raw byte order 11 22 33 44).
    const uint8_t pat_be[4] = {0x11, 0x22, 0x33, 0x44};
    const uint8_t msk_be[4] = {1, 1, 1, 1};
    assert(scan_first_bytes(pat_be, msk_be, 4) == 1 && scan_addr(0) == BASE + 32);
    scan_clear();

    // i64: 0x0102030405060708 -> memory bytes [01..08]
    const int64_t v64 = INT64_C(0x0102030405060708);
    assert(scan_write_long(BASE + 48, CE2_TYPE_I64, v64));
    for (int i = 0; i < 8; i++) assert(arena[48 + i] == (unsigned char)(i + 1));
    assert(scan_read(BASE + 48, CE2_TYPE_I64) == (uint64_t)v64);
    assert(scan_first_long(CE2_TYPE_I64, 8, CE2_EXACT, v64, 0) == 1 && scan_addr(0) == BASE + 48);
    scan_clear();

    // f32 & f64 big-endian
    assert(scan_write(BASE + 64, CE2_TYPE_F32, 12.5));
    // IEEE 754 f32 12.5 = 0x41480000 -> BE [41 48 00 00]
    assert(arena[64] == 0x41 && arena[65] == 0x48 && arena[66] == 0x00 && arena[67] == 0x00);
    assert(scan_first(CE2_TYPE_F32, 4, CE2_EXACT, 12.5, 0) == 1 && scan_addr(0) == BASE + 64);
    assert(scan_write(BASE + 64, CE2_TYPE_F32, 12.31));
    assert(scan_next_between(12.25, 12.35) == 1 && scan_addr(0) == BASE + 64);
    scan_clear();

    assert(scan_write(BASE + 80, CE2_TYPE_F64, 1.5));
    // IEEE 754 f64 1.5 = 0x3FF8000000000000 -> BE [3F F8 00 ...]
    assert(arena[80] == 0x3F && arena[81] == 0xF8);
    assert(scan_first(CE2_TYPE_F64, 8, CE2_EXACT, 1.5, 0) == 1 && scan_addr(0) == BASE + 80);
    scan_clear();

    // T_ALL big-endian: hits i16 + i32 + f32 stored in big-endian!
    memset(arena, 0, 256);
    assert(scan_write_long(BASE + 16, CE2_TYPE_I16, 100));
    arena[18] = 0x55; // ensure high half non-zero so +16 is i16-only
    assert(scan_write_long(BASE + 32, CE2_TYPE_I32, 100));
    assert(scan_write(BASE + 48, CE2_TYPE_F32, 100.0));
    int64_t all_be = scan_first(CE2_TYPE_ALL, 4, CE2_EXACT, 100.0, 0);
    // +16(I16), +32(I32), +34(I16? align=4 skips +34!), +48(F32) => 3 hits!
    assert(all_be == 3);
    assert(scan_addr(0) == BASE + 16 && scan_result_type_at(0) == CE2_TYPE_I16);
    assert(scan_addr(1) == BASE + 32 && scan_result_type_at(1) == CE2_TYPE_I32);
    assert(scan_addr(2) == BASE + 48 && scan_result_type_at(2) == CE2_TYPE_F32);
    scan_clear();

    // XOR big-endian: encrypted i32 stored in big-endian!
    memset(arena, 0, 256);
    const uint32_t k_be = 0x55AA1234u;
    assert(scan_write_long(BASE + 64, CE2_TYPE_I32, (int32_t)(100u ^ k_be)));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_XOR_EXACT, 100, 0) == 64);
    assert(scan_write_long(BASE + 64, CE2_TYPE_I32, (int32_t)(88u ^ k_be)));
    assert(scan_next_long(CE2_XOR_EXACT, 88) == 1 && scan_addr(0) == BASE + 64);
    assert(scan_xor_key_for_addr(BASE + 64) == k_be);
    scan_clear();

    // Big-endian freeze (GTE & LTE): memory bytes stay big-endian!
    memset(arena, 0, 256);
    assert(scan_write_long(BASE + 96, CE2_TYPE_I32, 500));
    assert(Java_com_ce2apk_core_Native_freezeExLong(NULL, NULL, (jlong)(BASE + 96), CE2_TYPE_I32, 100, 1, JNI_FALSE, 0));
    usleep(30000);
    assert(ce2_type_signed(scan_read(BASE + 96, CE2_TYPE_I32), CE2_TYPE_I32) == 500);
    assert(scan_write_long(BASE + 96, CE2_TYPE_I32, 40));
    for (int i = 0; i < 30 && ce2_type_signed(scan_read(BASE + 96, CE2_TYPE_I32), CE2_TYPE_I32) != 100; i++) usleep(5000);
    assert(ce2_type_signed(scan_read(BASE + 96, CE2_TYPE_I32), CE2_TYPE_I32) == 100);
    // Verify raw memory bytes are big-endian 00 00 00 64!
    assert(arena[96] == 0x00 && arena[97] == 0x00 && arena[98] == 0x00 && arena[99] == 0x64);
    Java_com_ce2apk_core_Native_unfreezeAll(NULL, NULL);

    scan_set_big_endian(0);
    assert(scan_is_big_endian() == 0);

    // 2) 8-layer multi-level undo stack + oldest eviction on 9th push + first/prev raws round-trip.
    memset(arena, 0, 256);
    assert(scan_write_long(BASE + 16, CE2_TYPE_I32, 100));
    assert(scan_first_long(CE2_TYPE_I32, 4, CE2_EXACT, 100, 0) == 1);
    assert(scan_undo_depth() == 0);

    // Perform 9 rescans: values 101..109 -> stack saturates at depth 8 (layer 100 evicted on 9th push!).
    for (int step = 1; step <= 9; step++) {
        assert(scan_write_long(BASE + 16, CE2_TYPE_I32, 100 + step));
        assert(scan_next_long(CE2_UP, 0) == 1);
        int expected_depth = step < 8 ? step : 8;
        assert(scan_undo_depth() == expected_depth);

        uint64_t *prevs = NULL, *firsts = NULL;
        assert(scan_copy_prev_raws(0, 4, &prevs) == 1 && prevs[0] == (uint64_t)(100 + step));
        assert(scan_copy_first_raws(0, 4, &firsts) == 1 && firsts[0] == 100ULL);
        free(prevs);
        free(firsts);
    }

    // Pop all 8 layers: values step backwards 108, 107, ..., 101 (100 was evicted!).
    for (int expect = 108; expect >= 101; expect--) {
        assert(scan_undo() == 1);
        assert(scan_undo_depth() == expect - 101);
        uint64_t *prevs = NULL, *firsts = NULL;
        assert(scan_copy_prev_raws(0, 4, &prevs) == 1 && prevs[0] == (uint64_t)expect);
        assert(scan_copy_first_raws(0, 4, &firsts) == 1 && firsts[0] == 100ULL);
        free(prevs);
        free(firsts);
    }
    assert(scan_undo() == 0 && scan_undo_depth() == 0);

    scan_clear();
    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
}

// v0.8.6 Wave 2: T_ALL (i16/i32/f32) unified scan + rescan + undo + resultTypes + scan_next_between.
static void all_type_and_between_next_properties(void) {
    memset(arena, 0, length);
    assert(scan_set_scope(SCAN_SCOPE_RANGE, BASE, BASE + 256));

    // Reject unsupported modes for T_ALL.
    assert(scan_first(CE2_TYPE_ALL, 4, CE2_UNKNOWN, 0, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_first_long(CE2_TYPE_ALL, 4, CE2_XOR_EXACT, 100, 0) == -1 && scan_last_error() == SCAN_ERR_INVALID);

    // Plant 100 as: i16 at +16 (with non-zero high 16 bits so ONLY i16 matches),
    // i32 at +32 (both i16 and i32 match at +32 because high 16 bits are 0!),
    // f32 100.0f at +48, and noise at +64.
    uint16_t u16_100 = 100, u16_hi = 0x1234;
    int32_t i32_100 = 100;
    float f32_100 = 100.0f;
    float f32_near = 100.00005f; // within 1e-4 tolerance of 100.0f
    memcpy(arena + 16, &u16_100, 2);
    memcpy(arena + 18, &u16_hi, 2);
    memcpy(arena + 32, &i32_100, 4);
    memcpy(arena + 48, &f32_100, 4);
    memcpy(arena + 64, &f32_near, 4);

    // 1) T_ALL EXACT 100 hits: (+16, I16), (+32, I16), (+32, I32), (+48, F32), (+64, F32) = 5 hits!
    int64_t n0 = scan_first(CE2_TYPE_ALL, 4, CE2_EXACT, 100.0, 0);
    assert(n0 == 5 && scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == BASE + 16 && scan_result_type_at(0) == CE2_TYPE_I16);
    assert(scan_addr(1) == BASE + 32 && scan_result_type_at(1) == CE2_TYPE_I16);
    assert(scan_addr(2) == BASE + 32 && scan_result_type_at(2) == CE2_TYPE_I32);
    assert(scan_addr(3) == BASE + 48 && scan_result_type_at(3) == CE2_TYPE_F32);
    assert(scan_addr(4) == BASE + 64 && scan_result_type_at(4) == CE2_TYPE_F32);
    assert(scan_result_type_at(5) == -1);

    uint8_t *types = NULL;
    assert(scan_copy_types(0, 10, &types) == 5 && types != NULL);
    assert(types[0] == CE2_TYPE_I16 && types[1] == CE2_TYPE_I16 &&
           types[2] == CE2_TYPE_I32 && types[3] == CE2_TYPE_F32 && types[4] == CE2_TYPE_F32);
    free(types);

    // 2) Mutate: +16 -> 85 (i16), +32 -> 85 (i32, so i16 & i32 both 85), +48 -> 85.0f, +64 -> 99.0f.
    uint16_t u16_85 = 85;
    int32_t i32_85 = 85;
    float f32_85 = 85.0f, f32_99 = 99.0f;
    memcpy(arena + 16, &u16_85, 2);
    memcpy(arena + 32, &i32_85, 4);
    memcpy(arena + 48, &f32_85, 4);
    memcpy(arena + 64, &f32_99, 4);

    // Rescan DEC_BY 15 keeps +16(I16), +32(I16), +32(I32), +48(F32) = 4 hits, eliminates +64(99.0f).
    int64_t n1 = scan_next(CE2_DEC_BY, 15.0);
    assert(n1 == 4 && scan_last_error() == SCAN_ERR_NONE);
    assert(scan_addr(0) == BASE + 16 && scan_result_type_at(0) == CE2_TYPE_I16);
    assert(scan_addr(3) == BASE + 48 && scan_result_type_at(3) == CE2_TYPE_F32);

    // Mutate +48 to 85.25f, rescan EXACT 85.25 converges strictly to (+48, F32)!
    float f32_85_25 = 85.25f;
    memcpy(arena + 48, &f32_85_25, 4);
    assert(scan_next(CE2_EXACT, 85.25) == 1);
    assert(scan_addr(0) == BASE + 48 && scan_result_type_at(0) == CE2_TYPE_F32);

    // Undo restores all 4 hits with their exact types[] array intact!
    assert(scan_undo() == 1 && scan_count() == 4);
    assert(scan_addr(0) == BASE + 16 && scan_result_type_at(0) == CE2_TYPE_I16);
    assert(scan_addr(1) == BASE + 32 && scan_result_type_at(1) == CE2_TYPE_I16);
    assert(scan_addr(2) == BASE + 32 && scan_result_type_at(2) == CE2_TYPE_I32);
    assert(scan_addr(3) == BASE + 48 && scan_result_type_at(3) == CE2_TYPE_F32);

    // scan_next_between on T_ALL: [85.2, 85.3] keeps ONLY (+48, F32) = 85.25f (no integer inside [85.2, 85.3]).
    assert(scan_next_between(85.2, 85.3) == 1);
    assert(scan_addr(0) == BASE + 48 && scan_result_type_at(0) == CE2_TYPE_F32);
    scan_clear();

    // 3) T_ALL unsigned 16-bit exact match (50000 > INT16_MAX).
    memset(arena, 0, 256);
    uint16_t u16_50k = 50000, u16_tag = 0x7777;
    memcpy(arena + 20, &u16_50k, 2);
    memcpy(arena + 22, &u16_tag, 2);
    assert(scan_first_long(CE2_TYPE_ALL, 4, CE2_EXACT, 50000, 0) == 1);
    assert(scan_addr(0) == BASE + 20 && scan_result_type_at(0) == CE2_TYPE_I16);
    scan_clear();

    // 4) Single-type F32 float-approx rescan via scan_next_between.
    memset(arena, 0, 256);
    float fa = 12.28f, fb = 12.34f, fc = 12.80f;
    memcpy(arena + 16, &fa, 4);
    memcpy(arena + 20, &fb, 4);
    memcpy(arena + 24, &fc, 4);
    assert(scan_first(CE2_TYPE_F32, 4, CE2_BETWEEN, 12.0, 13.0) == 3);
    assert(scan_result_type_at(0) == CE2_TYPE_F32 && scan_result_type_at(2) == CE2_TYPE_F32);
    assert(scan_next_between(NAN, 13.0) == -1 && scan_last_error() == SCAN_ERR_INVALID);
    assert(scan_next_between(12.25, 12.35) == 2);
    assert(scan_addr(0) == BASE + 16 && scan_addr(1) == BASE + 20);
    // Change +20 to 9.12f, rescan [9.05, 9.15] -> converges to +20.
    float fb2 = 9.12f;
    memcpy(arena + 20, &fb2, 4);
    assert(scan_next_between(9.05, 9.15) == 1 && scan_addr(0) == BASE + 20);
    scan_clear();

    assert(scan_set_scope(SCAN_SCOPE_ALL, 0, 0));
}

// v0.8.6: anchor verify/relocate (GBA SaveBlock1 ASLR simulation + cross-256KB seam) & 1-level pointer scan.
static void anchor_relocate_and_pointer_properties(void) {
    reloc_len = 288u * 1024u;
    dalvik_len = page;
    so_len = page;
    reloc_buf = mmap(NULL, reloc_len, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    dalvik_buf = mmap(NULL, dalvik_len, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    so_buf = mmap(NULL, so_len, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    assert(reloc_buf != MAP_FAILED && dalvik_buf != MAP_FAILED && so_buf != MAP_FAILED);
    reloc_maps = 1;

    const uint64_t rbase = (uint64_t)(uintptr_t)reloc_buf;
    const uint64_t dbase = (uint64_t)(uintptr_t)dalvik_buf;
    const uint64_t sbase = (uint64_t)(uintptr_t)so_buf;

    // 1) Invalid parameter guards.
    uint8_t dummy[16] = {1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16};
    assert(scan_verify_anchor(rbase + 64, 3, dummy, 16, dummy, 16) == 0);
    assert(scan_verify_anchor(rbase + 64, 2, dummy, 2, dummy, 1) == 0);
    assert(scan_verify_anchor(rbase + 64, 2, NULL, 8, dummy, 8) == 0);
    assert(scan_relocate_anchor(rbase + 64, 3, dummy, 16, dummy, 16, 0, 0, 0, 0) == 0);
    assert(scan_relocate_anchor(rbase + 64, 2, dummy, 2, dummy, 1, 0, 0, 0, 0) == 0);
    assert(scan_relocate_anchor(0, 2, dummy, 16, dummy, 16, 0, 0, 0, 0) == 0);
    assert(scan_relocate_anchor(rbase + 64, 2, dummy, 16, dummy, 16, 0, 0, rbase + 200, rbase + 100) == 0);

    // 2) All-zero template requires has_expected==1 + 100% zero context.
    memset(reloc_buf, 0, reloc_len);
    uint8_t zctx[16] = {0};
    assert(scan_relocate_anchor(rbase + 64, 4, zctx, 16, zctx, 16, 0x12345678u, 0, 0, 0) == 0);
    uint32_t uniq_val = 0xCAFEBABEu;
    memcpy(reloc_buf + 0x2400, &uniq_val, 4);
    assert(scan_relocate_anchor(rbase + 64, 4, zctx, 16, zctx, 16, uniq_val, 1, 0, 0) == rbase + 0x2400);

    // 3) 100-round randomized GBA SaveBlock1 relocation property test (with XOR value + 1~2 dynamic neighbor mutations).
    const int sizes[] = {1, 2, 4, 8};
    for (int round = 0; round < 100; round++) {
        int elem_size = sizes[round % 4];
        memset(reloc_buf, 0, reloc_len);

        // Fill deterministic background noise in parts of buffer, leaving large zero regions as decoys.
        for (size_t i = 0; i < 4096; i++) reloc_buf[0x30000 + i] = (unsigned char)(next_u64() & 0xFF);

        uint8_t pre[16], post[16];
        for (int i = 0; i < 16; i++) {
            // Ensure rich non-zero structure (>=10 non-zero bytes per 16B) plus realistic zero bytes.
            pre[i] = (i % 5 == 0) ? 0 : (uint8_t)(1 + (next_u64() % 250));
            post[i] = (i % 6 == 0) ? 0 : (uint8_t)(1 + (next_u64() % 250));
        }

        uint64_t key = next_u64();
        uint64_t mask = (elem_size == 1) ? 0xFFULL : (elem_size == 2) ? 0xFFFFULL :
                        (elem_size == 4) ? 0xFFFFFFFFULL : UINT64_MAX;
        uint64_t raw_val = (88ULL ^ key) & mask;

        size_t old_off = (0x12000u + (size_t)(next_u64() % 0x8000u)) & ~(size_t)(elem_size - 1);
        memcpy(reloc_buf + old_off - 16, pre, 16);
        Ce2Mem mv;
        ce2_mem_view(&mv, rbase, reloc_buf, (int64_t)reloc_len);
        ce2_mem_write_raw(&mv, (int64_t)old_off, elem_size, raw_val);
        memcpy(reloc_buf + old_off + (size_t)elem_size, post, 16);

        uint64_t old_addr = rbase + old_off;
        assert(scan_verify_anchor(old_addr, elem_size, pre, 16, post, 16) == 1);
        // Unmoved: auto-region relocate returns old_addr.
        assert(scan_relocate_anchor(old_addr, elem_size, pre, 16, post, 16, raw_val, 1, 0, 0) == old_addr);

        // Relocate by ±(16KB..64KB) staying within [64, reloc_len - 64).
        size_t delta = (16u * 1024u + (size_t)(next_u64() % (48u * 1024u))) & ~(size_t)(elem_size - 1);
        size_t new_off;
        if ((round & 1) && old_off > delta + 64u) new_off = old_off - delta;
        else if (old_off + delta + 64u < reloc_len) new_off = old_off + delta;
        else new_off = old_off - delta;
        assert(new_off != old_off && (new_off % (size_t)elem_size) == 0);

        // Clear old location (simulating SaveBlock1 ASLR move).
        memset(reloc_buf + old_off - 16, 0, 32u + (size_t)elem_size);

        // Plant a weak decoy (only 6 of 16 pre bytes match, <75%).
        size_t decoy_off = 0x2000u;
        if (decoy_off == new_off) decoy_off = 0x2800u;
        memcpy(reloc_buf + decoy_off - 16, pre, 6);

        // Write relocated copy with 1~2 mutated neighbor bytes (simulating dynamic game state).
        memcpy(reloc_buf + new_off - 16, pre, 16);
        ce2_mem_write_raw(&mv, (int64_t)new_off, elem_size, raw_val);
        memcpy(reloc_buf + new_off + (size_t)elem_size, post, 16);
        reloc_buf[new_off - 16 + (size_t)(round % 16)] ^= 0x3Cu;
        if (round % 3 == 0) reloc_buf[new_off + (size_t)elem_size + (size_t)(round % 16)] ^= 0x5Au;

        uint64_t new_addr = rbase + new_off;
        assert(scan_verify_anchor(old_addr, elem_size, pre, 16, post, 16) == 0);
        assert(scan_verify_anchor(new_addr, elem_size, pre, 16, post, 16) == 1);
        assert(scan_relocate_anchor(old_addr, elem_size, pre, 16, post, 16, raw_val, 1, 0, 0) == new_addr);
        assert(scan_relocate_anchor(old_addr, elem_size, pre, 16, post, 16, 0, 0, rbase, rbase + reloc_len) == new_addr);
    }

    // 4) Cross-256KB chunk boundary relocation test.
    {
        uint8_t pre[16], post[16];
        for (int i = 0; i < 16; i++) { pre[i] = (uint8_t)(0x11 + i); post[i] = (uint8_t)(0xA1 + i); }
        const size_t seam = 256u * 1024u;
        const size_t seam_offs[] = { seam - 12, seam - 4, seam - 2, seam, seam + 4, seam + 12 };
        for (size_t k = 0; k < sizeof(seam_offs) / sizeof(seam_offs[0]); k++) {
            memset(reloc_buf, 0, reloc_len);
            size_t noff = seam_offs[k];
            uint16_t v = 0x4288u;
            memcpy(reloc_buf + noff - 16, pre, 16);
            memcpy(reloc_buf + noff, &v, 2);
            memcpy(reloc_buf + noff + 2, post, 16);
            uint64_t got = scan_relocate_anchor(rbase + 0x1000, 2, pre, 16, post, 16, v, 1, 0, 0);
            assert(got == rbase + noff);
        }
    }

    // 4b) P1-1: Big-endian relocateByAnchor with non-palindromic expected_raw (all-zero + weighted context).
    {
        scan_set_big_endian(1);
        memset(reloc_buf, 0, reloc_len);
        // Little-endian decoy at +0x1000: [78 56 34 12], Big-endian target at +0x5000: [12 34 56 78].
        const uint8_t le_decoy[4] = {0x78, 0x56, 0x34, 0x12};
        const uint8_t be_target[4] = {0x12, 0x34, 0x56, 0x78};
        memcpy(reloc_buf + 0x1000, le_decoy, 4);
        memcpy(reloc_buf + 0x5000, be_target, 4);
        assert(scan_relocate_anchor(rbase + 64, 4, zctx, 16, zctx, 16, 0x12345678ULL, 1, 0, 0) == rbase + 0x5000);

        // Two identical non-zero contexts; +0x9000 carries BE 0x12345678 (+24 bonus) while +0x2000 is closer with wrong value.
        uint8_t pre[16], post[16];
        for (int i = 0; i < 16; i++) { pre[i] = (uint8_t)(0x21 + i); post[i] = (uint8_t)(0xB1 + i); }
        memcpy(reloc_buf + 0x2000 - 16, pre, 16);
        memcpy(reloc_buf + 0x2000, le_decoy, 4);
        memcpy(reloc_buf + 0x2000 + 4, post, 16);
        memcpy(reloc_buf + 0x9000 - 16, pre, 16);
        memcpy(reloc_buf + 0x9000, be_target, 4);
        memcpy(reloc_buf + 0x9000 + 4, post, 16);
        assert(scan_relocate_anchor(rbase + 0x1800, 4, pre, 16, post, 16, 0x12345678ULL, 1, 0, 0) == rbase + 0x9000);
        scan_set_big_endian(0);
    }

    // 5) 1-level pointer scan properties (P0-2 sizeof(uintptr_t) host-endian + P1-7 .so static priority).
    {
        memset(reloc_buf, 0, reloc_len);
        memset(dalvik_buf, 0, dalvik_len);
        memset(so_buf, 0, so_len);
        uint64_t target = rbase + 0x20000u;

        // Enable guest big_endian=1 to prove host pointer scan is unaffected by guest endianness.
        scan_set_big_endian(1);

        uintptr_t p_so = (uintptr_t)(target - 0x40u);  // in .so data segment -> MUST rank FIRST!
        uintptr_t p0 = (uintptr_t)target;              // offset 0 (valid)
        uintptr_t p1 = (uintptr_t)(target - 0x28u);    // offset 0x28 (valid)
        uintptr_t p2 = (uintptr_t)(target - 4096u);    // offset 4096 (exact boundary, valid)
        uintptr_t p_far = (uintptr_t)(target - 4097u); // offset 4097 (> max_offset, rejected)
        uintptr_t p_neg = (uintptr_t)(target + 8u);    // p > target (rejected)
        uintptr_t p_unaligned = (uintptr_t)(target - 0x10u); // stored at +2 (misaligned, rejected)

        memcpy(so_buf + 0x80, &p_so, sizeof(uintptr_t));
        memcpy(reloc_buf + 0x100, &p0, sizeof(uintptr_t));
        memcpy(reloc_buf + 0x200, &p1, sizeof(uintptr_t));
        memcpy(reloc_buf + 0x300, &p2, sizeof(uintptr_t));
        memcpy(reloc_buf + 0x400, &p_far, sizeof(uintptr_t));
        memcpy(reloc_buf + 0x500, &p_neg, sizeof(uintptr_t));
        memcpy(reloc_buf + 0x602, &p_unaligned, sizeof(uintptr_t));
        // Valid-looking pointer inside dalvik (non-is_anon_heap, non-.so) MUST be skipped.
        memcpy(dalvik_buf + 0x100, &p1, sizeof(uintptr_t));
        (void)dbase;

        uint64_t pairs[64];
        size_t n = scan_pointers_to(target, 4096, pairs, 32);
        assert(n == 4);
        assert(pairs[0] == sbase + 0x80 && pairs[1] == 0x40);
        assert(pairs[2] == rbase + 0x100 && pairs[3] == 0);
        assert(pairs[4] == rbase + 0x200 && pairs[5] == 0x28);
        assert(pairs[6] == rbase + 0x300 && pairs[7] == 4096);

        // max_results cap respected (still prioritizes .so pointer first).
        assert(scan_pointers_to(target, 4096, pairs, 2) == 2 && pairs[0] == sbase + 0x80);
        // Zero target rejected.
        assert(scan_pointers_to(0, 4096, pairs, 32) == 0);
        scan_set_big_endian(0);
    }

    reloc_maps = 0;
    munmap(reloc_buf, reloc_len);
    munmap(dalvik_buf, dalvik_len);
    munmap(so_buf, so_len);
    reloc_buf = dalvik_buf = so_buf = NULL;
    reloc_len = dalvik_len = so_len = 0;
}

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
    scan_stack_properties();
    probes();
    scope_and_region_properties();
    xor_session_properties();
    freeze_ex_properties();
    all_type_and_between_next_properties();
    big_endian_and_multi_undo_properties();
    anchor_relocate_and_pointer_properties();
    directions();
    munmap(arena,length);
    puts("native properties: signals maps snapshots scan-stack probes scope-region xor-session freeze-ex all-between be-multi-undo anchor-relocate-ptr directions PASS");
}
