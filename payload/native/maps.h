#ifndef CE2APK_MAPS_H
#define CE2APK_MAPS_H
#include <stddef.h>
#include <stdint.h>

#define CE2APK_MAX_REGIONS 8192
#define CE2APK_NAME_LEN    256

typedef struct {
    uint64_t start;
    uint64_t end;
    int      readable;
    int      writable;
    int      executable;
    int      shared;
    char     name[CE2APK_NAME_LEN];   /* 原样名字，空串=匿名 */
    int      scannable;               /* rw-p / rw-s */
    int      is_heap_like;            /* [anon:scudo:*] / [anon:dalvik-*] / /dev/ashmem / memfd 等 */
    int      is_anon_heap;            /* 匿名/堆/共享内存（排除 dalvik / WebView / .so / .dex / GPU / dmabuf / stack） */
} ce2apk_region;

/* 解析 /proc/self/maps 的一行；成功返回 0，失败返回 -1 */
int ce2apk_parse_maps_line(const char *line, ce2apk_region *out);

/* 读整个 /proc/self/maps，填 out[]，返回条数（<0 出错） */
int ce2apk_read_maps(ce2apk_region *out, int cap);

/* 仅读取 /proc/self/maps 中 scannable==1 的区段填 out[]（避免被大量只读段截断），返回条数（<0 出错） */
int ce2apk_read_scannable_maps(ce2apk_region *out, int cap);

#endif
