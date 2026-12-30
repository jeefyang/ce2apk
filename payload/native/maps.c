#include "maps.h"
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

/* 一行形如：
 * 7b2c1a0000-7b2c1a2000 rw-p 00000000 00:00 0     [anon:dalvik-main space]
 * 12c00000-12c40000 rw-p 00000000 00:00 0
 * 7f1c000000-7f1c004000 r--p 00000000 fc:01 1234   /system/lib64/libc.so
 */
int ce2apk_parse_maps_line(const char *line, ce2apk_region *out) {
    if (!line || !out) return -1;
    memset(out, 0, sizeof(*out));
    unsigned long long s = 0, e = 0;
    char perms[8] = {0};
    /* %n 找到 perms 之后的位置，便于取名字（名字里可能有空格？一般没有，直接从列位置截） */
    int consumed = 0;
    if (sscanf(line, "%llx-%llx %7s %*s %*s %*s%n", &s, &e, perms, &consumed) < 3) return -1;
    out->start = (uint64_t) s;
    out->end   = (uint64_t) e;
    out->readable   = perms[0] == 'r';
    out->writable   = perms[1] == 'w';
    out->executable = perms[2] == 'x';
    out->shared     = perms[3] == 's';

    const char *p = line + consumed;
    while (*p == ' ' || *p == '\t') p++;
    size_t n = strlen(p);
    while (n > 0 && (p[n-1] == '\n' || p[n-1] == '\r' || p[n-1] == ' ')) n--;
    if (n >= CE2APK_NAME_LEN) n = CE2APK_NAME_LEN - 1;
    memcpy(out->name, p, n);
    out->name[n] = 0;

    out->scannable = out->readable && out->writable && !out->executable
                     ? 1 : (out->readable && out->writable && out->shared ? 1 : 0);
    /* 只扫 rw-p 和 rw-s；rwx 属于危险区域，不碰 */
    if (out->executable) out->scannable = 0;

    out->is_heap_like = 0;
    if (out->name[0] == '[' || out->name[0] == '/') {
        if (strstr(out->name, "anon:scudo") || strstr(out->name, "anon:dalvik") ||
            strstr(out->name, "anon:libc_malloc") || strstr(out->name, "/dev/ashmem") ||
            strstr(out->name, "memfd:") || strstr(out->name, "[heap]"))
            out->is_heap_like = 1;
    }
    return 0;
}

int ce2apk_read_maps(ce2apk_region *out, int cap) {
    FILE *f = fopen("/proc/self/maps", "r");
    if (!f) return -1;
    int n = 0;
    char buf[1024];
    while (fgets(buf, sizeof(buf), f) && n < cap) {
        if (ce2apk_parse_maps_line(buf, &out[n]) == 0) n++;
    }
    if (ferror(f)) n = -1;
    fclose(f);
    return n;
}
