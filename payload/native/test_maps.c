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
    CHECK(r.writable && !r.executable && r.scannable && r.is_heap_like && !r.is_anon_heap);
    CHECK(strcmp(r.name, "[anon:dalvik-main space]") == 0);

    CHECK(ce2apk_parse_maps_line("12c00000-12c40000 rw-p 00000000 00:00 0\n", &r) == 0);
    CHECK(r.name[0] == 0 && r.scannable && !r.is_heap_like && r.is_anon_heap);

    CHECK(ce2apk_parse_maps_line("7f1c000000-7f1c004000 r--p 00000000 fc:01 1234   /system/lib64/libc.so\n", &r) == 0);
    CHECK(!r.writable && !r.scannable && !r.is_anon_heap);

    CHECK(ce2apk_parse_maps_line("7f1c004000-7f1c008000 rwxp 00000000 00:00 0\n", &r) == 0);
    CHECK(r.executable && !r.scannable && !r.is_anon_heap);  /* rwx 不扫 */

    CHECK(ce2apk_parse_maps_line("7f2c000000-7f2c004000 rw-s 00000000 00:0b 1234 /dev/ashmem/foo (deleted)\n", &r) == 0);
    CHECK(r.shared && r.scannable && r.is_heap_like && r.is_anon_heap);

    CHECK(ce2apk_parse_maps_line("garbage\n", &r) == -1);

    /* is_anon_heap 分类不变量（正例：游戏/模拟器常见可扫描数据区） */
    const char *anon_yes[] = {
        "70000000-70040000 rw-p 00000000 00:00 0\n",
        "70040000-70080000 rw-s 00000000 00:00 0\n",
        "70080000-700c0000 rw-p 00000000 00:00 0 [heap]\n",
        "700c0000-70100000 rw-p 00000000 00:00 0 [anon:scudo:primary]\n",
        "70100000-70140000 rw-p 00000000 00:00 0 [anon:libc_malloc]\n",
        "70140000-70180000 rw-p 00000000 00:00 0 [anon:bionic_alloc_small_objects]\n",
        "70180000-701c0000 rw-p 00000000 00:00 0 [anon:jemalloc_arena]\n",
        "701c0000-70200000 rw-p 00000000 00:00 0 [anon:gba_ewram]\n",
        "70200000-70240000 rw-s 00000000 00:0b 12 /dev/ashmem/ppsspp_ram (deleted)\n",
        "70240000-70280000 rw-s 00000000 00:0b 13 /memfd:emu_ram (deleted)\n",
        "70280000-702c0000 rw-s 00000000 00:0b 14 memfd:game_buf\n"
    };
    for (size_t i = 0; i < sizeof(anon_yes) / sizeof(anon_yes[0]); i++) {
        CHECK(ce2apk_parse_maps_line(anon_yes[i], &r) == 0 && r.scannable && r.is_anon_heap);
    }

    /* is_anon_heap 分类不变量（负例：系统/dalvik/stack/GPU/WebView/so/dex/apk 等必须排除） */
    const char *anon_no[] = {
        "71000000-71040000 rw-p 00000000 00:00 0 [anon:dalvik-main space]\n",
        "71040000-71080000 rw-s 00000000 00:0b 15 /dev/ashmem/dalvik-alloc (deleted)\n",
        "71048000-71088000 rw-s 00000000 00:0b 21 /memfd:jit-cache (deleted)\n",
        "71050000-71090000 rw-s 00000000 00:0b 22 /memfd:jit-zygote-cache (deleted)\n",
        "71058000-71098000 rw-p 00000000 00:00 0 [anon:jit-code-cache]\n",
        "71080000-710c0000 rw-p 00000000 00:00 0 [stack]\n",
        "710c0000-71100000 rw-p 00000000 00:00 0 [stack:1234]\n",
        "71100000-71140000 rw-p 00000000 00:00 0 [anon:stack_and_tls:42]\n",
        "71140000-71180000 rw-p 00000000 00:00 0 [vvar]\n",
        "71180000-711c0000 rw-p 00000000 00:00 0 [vdso]\n",
        "711c0000-71200000 rw-s 00000000 00:0b 16 /dev/kgsl-3d0\n",
        "71200000-71240000 rw-s 00000000 00:0b 17 /dev/mali0\n",
        "71240000-71280000 rw-s 00000000 00:0b 18 /dev/binder\n",
        "71280000-712c0000 rw-s 00000000 00:0b 19 /dmabuf:surface\n",
        "712c0000-71300000 rw-p 00000000 00:00 0 [anon:WebView_data]\n",
        "71300000-71340000 rw-p 00000000 00:00 0 [anon:webview_heap]\n",
        "71340000-71380000 rw-p 00000000 00:00 0 [anon:chrome_cache]\n",
        "71380000-713c0000 rw-p 00000000 00:00 0 [anon:chromium_buf]\n",
        "713c0000-71400000 rw-p 00000000 00:00 0 [anon:PartitionAlloc]\n",
        "71400000-71440000 rw-p 00000000 fc:01 1 /data/app/com.game/lib/arm64/libil2cpp.so\n",
        "71440000-71480000 rw-p 00000000 fc:01 2 /data/dalvik-cache/classes.dex\n",
        "71480000-714c0000 rw-p 00000000 fc:01 3 /data/app/oat/arm64/base.odex\n",
        "714c0000-71500000 rw-p 00000000 fc:01 4 /data/app/oat/arm64/base.vdex\n",
        "71500000-71540000 rw-p 00000000 fc:01 5 /system/framework/boot.oat\n",
        "71540000-71580000 rw-p 00000000 fc:01 6 /system/framework/boot.art\n",
        "71580000-715c0000 rw-p 00000000 fc:01 7 /data/app/base.apk\n",
        "715c0000-71600000 rw-p 00000000 fc:01 8 /system/framework/core.jar\n",
        "71600000-71640000 rw-p 00000000 fc:01 9 /system/fonts/Roboto.ttf\n",
        "71640000-71680000 rw-p 00000000 fc:01 10 /system/fonts/Noto.otf\n",
        "71680000-716c0000 r--p 00000000 00:00 0 [heap]\n"
    };
    for (size_t i = 0; i < sizeof(anon_no) / sizeof(anon_no[0]); i++) {
        CHECK(ce2apk_parse_maps_line(anon_no[i], &r) == 0 && !r.is_anon_heap);
    }

    /* ce2apk_read_scannable_maps 参数保护与 /proc/self/maps 实读不变量 */
    CHECK(CE2APK_MAX_REGIONS >= 8192);
    CHECK(ce2apk_read_scannable_maps(NULL, 16) == -1);
    CHECK(ce2apk_read_scannable_maps(&r, 0) == -1);
#if defined(__linux__)
    {
        static ce2apk_region live[CE2APK_MAX_REGIONS];
        int n = ce2apk_read_scannable_maps(live, CE2APK_MAX_REGIONS);
        CHECK(n > 0);
        int all_scannable = 1;
        for (int i = 0; i < n; i++) {
            if (!live[i].scannable || !live[i].readable || !live[i].writable || live[i].executable) {
                all_scannable = 0;
                break;
            }
        }
        CHECK(all_scannable);
    }
#endif

    printf("maps 自测：%d 通过 / %d 失败\n", total - fails, fails);
    return fails ? 1 : 0;
}
