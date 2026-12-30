/* 主机侧（Windows/Linux 都行）测解析，不用设备 */
#include "maps.h"
#include <stdio.h>
#include <string.h>

static int fails = 0, total = 0;
#define CHECK(cond) do { total++; if (!(cond)) { fails++; printf("  FAIL %s:%d  %s\n", __FILE__, __LINE__, #cond); } } while (0)

int main(void) {
    ce2apk_region r;
    CHECK(ce2apk_parse_maps_line("7b2c1a0000-7b2c1a2000 rw-p 00000000 00:00 0                          [anon:dalvik-main space]\n", &r) == 0);
    CHECK(r.start == 0x7b2c1a0000ULL && r.end == 0x7b2c1a2000ULL);
    CHECK(r.writable && !r.executable && r.scannable && r.is_heap_like);
    CHECK(strcmp(r.name, "[anon:dalvik-main space]") == 0);

    CHECK(ce2apk_parse_maps_line("12c00000-12c40000 rw-p 00000000 00:00 0\n", &r) == 0);
    CHECK(r.name[0] == 0 && r.scannable && !r.is_heap_like);

    CHECK(ce2apk_parse_maps_line("7f1c000000-7f1c004000 r--p 00000000 fc:01 1234   /system/lib64/libc.so\n", &r) == 0);
    CHECK(!r.writable && !r.scannable);

    CHECK(ce2apk_parse_maps_line("7f1c004000-7f1c008000 rwxp 00000000 00:00 0\n", &r) == 0);
    CHECK(r.executable && !r.scannable);                     /* rwx 不扫 */

    CHECK(ce2apk_parse_maps_line("7f2c000000-7f2c004000 rw-s 00000000 00:0b 1234 /dev/ashmem/foo (deleted)\n", &r) == 0);
    CHECK(r.shared && r.scannable && r.is_heap_like);

    CHECK(ce2apk_parse_maps_line("garbage\n", &r) == -1);

    printf("maps 自测：%d 通过 / %d 失败\n", total - fails, fails);
    return fails ? 1 : 0;
}
