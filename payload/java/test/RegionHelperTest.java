package com.ce2apk.core;

import java.util.List;
import java.util.Random;

public final class RegionHelperTest {
    private static int passed = 0;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static long minOf(int type) {
        switch (type) {
            case Native.T_I8:  return Byte.MIN_VALUE;
            case Native.T_I16: return Short.MIN_VALUE;
            case Native.T_I32: return Integer.MIN_VALUE;
            default:           return Long.MIN_VALUE;
        }
    }

    private static long maxOf(int type) {
        switch (type) {
            case Native.T_I8:  return Byte.MAX_VALUE;
            case Native.T_I16: return Short.MAX_VALUE;
            case Native.T_I32: return Integer.MAX_VALUE;
            default:           return Long.MAX_VALUE;
        }
    }

    private static void testXorProperties() {
        check(RegionHelper.typeMask(Native.T_I8) == 0xFFL, "mask i8");
        check(RegionHelper.typeMask(Native.T_I16) == 0xFFFFL, "mask i16");
        check(RegionHelper.typeMask(Native.T_I32) == 0xFFFFFFFFL, "mask i32");
        check(RegionHelper.typeMask(Native.T_I64) == -1L, "mask i64");

        int[] types = {Native.T_I8, Native.T_I16, Native.T_I32, Native.T_I64};
        Random rng = new Random(0xC32A_0850L);

        for (int type : types) {
            long min = minOf(type);
            long max = maxOf(type);
            long mask = RegionHelper.typeMask(type);
            long[] boundaryPlains = {min, min + 1, -1L, 0L, 1L, max - 1, max};
            long[] boundaryKeys = {0L, 1L, -1L, mask, mask ^ 0x55L, 0x8000000000000000L, 0x123456789ABCDEF0L};

            for (long p : boundaryPlains) {
                for (long k : boundaryKeys) {
                    long enc = RegionHelper.xorEncode(p, k, type);
                    check(enc >= min && enc <= max,
                            "xorEncode range type=" + type + " p=" + p + " k=" + k + " enc=" + enc);
                    check(RegionHelper.xorDecodeSigned(enc, k, type) == p,
                            "xor roundtrip signed type=" + type + " p=" + p + " k=" + k);
                    check(RegionHelper.xorDecodeSigned(enc & mask, k, type) == p,
                            "xor roundtrip unsigned-raw type=" + type + " p=" + p + " k=" + k);
                    // 反推密钥不变量：(raw ^ plain) & mask == (k & mask)
                    long rawUnsigned = enc & mask;
                    long recoveredKey = (rawUnsigned ^ p) & mask;
                    check(recoveredKey == (k & mask),
                            "xor key recovery type=" + type);
                }
            }

            // 随机化属性测试：每类型 500 组随机明文序列与随机密钥
            for (int r = 0; r < 500; r++) {
                long k = rng.nextLong();
                long p1 = drawPlain(rng, type);
                long p2 = drawPlain(rng, type);
                long enc1 = RegionHelper.xorEncode(p1, k, type);
                long enc2 = RegionHelper.xorEncode(p2, k, type);

                check(enc1 >= min && enc1 <= max, "rand enc1 in range");
                check(enc2 >= min && enc2 <= max, "rand enc2 in range");
                check(RegionHelper.xorDecodeSigned(enc1, k, type) == p1, "rand decode1");
                check(RegionHelper.xorDecodeSigned(enc2, k, type) == p2, "rand decode2");
                check(RegionHelper.xorDecodeSigned(enc1 & mask, k, type) == p1, "rand decode1 raw");
                check(RegionHelper.xorDecodeSigned(enc2 & mask, k, type) == p2, "rand decode2 raw");
                // 密文差值 == 明文差值（与密钥无关）
                check((((enc2 ^ enc1) & mask) == ((p2 ^ p1) & mask)), "xor delta invariant");
            }
        }
    }

    private static long drawPlain(Random rng, int type) {
        switch (type) {
            case Native.T_I8:  return (byte) rng.nextInt();
            case Native.T_I16: return (short) rng.nextInt();
            case Native.T_I32: return rng.nextInt();
            default:           return rng.nextLong();
        }
    }

    private static void testParseAndRegions() {
        // 合法 4 位与 3 位 perms + 尾空格 + 高 64 位地址
        RegionHelper.RegionInfo r1 = RegionHelper.parseLine("7742340000-7742380000 rw-p ");
        check(r1 != null, "parse anon 256KB");
        check(r1.start == 0x7742340000L && r1.end == 0x7742380000L, "start/end");
        check(r1.size == 256L * 1024L, "size 256KB");
        check("rw-p".equals(r1.perms), "perms rw-p");
        check("".equals(r1.name), "empty name");
        check(r1.isAnon, "anon isAnon");
        check("GBA EWRAM (256KB)".equals(r1.emuHint), "GBA EWRAM hint");

        RegionHelper.RegionInfo rLegacy = RegionHelper.parseLine("12000000-12200000 rw- [heap]");
        check(rLegacy != null && "rw-".equals(rLegacy.perms) && "[heap]".equals(rLegacy.name)
                && rLegacy.isAnon && "PS1 RAM (2MB)".equals(rLegacy.emuHint), "legacy 3-char perms");

        RegionHelper.RegionInfo rHigh = RegionHelper.parseLine("f000000000000000-f000000000400000 rw-s /dev/ashmem/nds_ram (deleted)");
        check(rHigh != null && rHigh.size == 4L * 1024L * 1024L && rHigh.isAnon
                && "NDS/N64 RAM (4MB)".equals(rHigh.emuHint), "high unsigned 64-bit addr + NDS/N64 4MB");

        // API 24 兼容：前导零、跨 2^63 符号位地址排序、超 16 位十六进制拒绝
        RegionHelper.RegionInfo rLead = RegionHelper.parseLine("0000000000001000-0000000000005000 rw-p ");
        check(rLead != null && rLead.start == 0x1000L && rLead.end == 0x5000L, "leading zeros");
        check(RegionHelper.parseLine("10000000000000000-10000000000001000 rw-p ") == null, "reject >16 hex digits");
        List<RegionHelper.RegionInfo> signCross = RegionHelper.parseAll(new String[]{
            "ffffffffffff0000-ffffffffffff4000 rw-p ",
            "7fffffff00000000-7fffffff00004000 rw-p ",
            "8000000000000000-8000000000004000 rw-p "
        });
        check(signCross.size() == 3
                && signCross.get(0).start == 0x7fffffff00000000L
                && signCross.get(1).start == 0x8000000000000000L
                && signCross.get(2).start == 0xffffffffffff0000L,
                "unsigned 64-bit sort across 2^63 boundary");

        // 非法行
        String[] badLines = {
            null, "", "   ", "garbage",
            "1000-1000 rw-p ",          // start == end
            "2000-1000 rw-p ",          // start > end
            "1000-2000 rwxpx ",         // perms 过长
            "1000-2000 abcd ",          // perms 非法字符
            "zzzz-2000 rw-p ",          // 非法十六进制
            "1000-2000-3000 rw-p ",     // 多余连字符
            "1000-2000"                 // 缺 perms
        };
        for (String bad : badLines) {
            check(RegionHelper.parseLine(bad) == null, "reject bad line: " + bad);
        }

        // 综合测试：排序、匿名堆过滤、模拟器 RAM 推荐与排除
        String[] lines = {
            "90000000-92000000 rw-p [anon:dalvik-main space]",                  // 32MB dalvik -> 必须排除
            "80000000-84000000 rw-s /dev/ashmem/psp64 (deleted)",               // 64MB ashmem -> 推荐 PSP 64MB
            "70000000-70048000 rw-p ",                                          // 288KB anon -> 推荐 GBA 288KB
            "60000000-62000000 rw-p [anon:scudo:primary]",                      // 32MB scudo -> isAnon & PSP 32MB (tier 1)
            "50000000-50200000 rw-p /data/app/com.game/lib/arm64/libfoo.so",    // 2MB .so -> 排除
            "40000000-40400000 rw-p [anon:PartitionAlloc]",                     // 4MB PartitionAlloc -> 排除
            "30000000-30040000 rw-s /dev/ashmem/dalvik-alloc (deleted)",        // 256KB ashmem+dalvik -> 排除
            "20000000-20040000 rw-s /memfd:gba_ewram (deleted)",                // 256KB memfd -> 推荐 GBA 256KB (tier 0)
            "18000000-18010000 rw-p [anon:libc_malloc]",                        // 64KB libc_malloc -> isAnon, no emuHint
            "16000000-16010000 rw-p [anon:bionic_alloc_small]",                 // 64KB bionic -> isAnon
            "14000000-14010000 rw-p [anon:jemalloc_data]",                      // 64KB jemalloc -> isAnon
            "12000000-12010000 rw-p [anon:stack_and_tls:42]",                   // stack -> 排除
            "11000000-11010000 rw-p /dev/kgsl-3d0",                             // GPU -> 排除
            "10800000-10810000 rw-p /dmabuf:gfx",                               // dmabuf -> 排除
            "10400000-10410000 rw-p [anon:WebView_cache]",                      // WebView -> 排除
            "10200000-10210000 rw-p /system/framework/boot.oat",                // .oat -> 排除
            "10100000-10110000 rw-p /data/app/base.apk",                        // .apk -> 排除
            "10000000-10010000 rw-p [stack]",                                   // [stack] -> 排除
            "bad-line"
        };

        List<RegionHelper.RegionInfo> all = RegionHelper.parseAll(lines);
        check(all.size() == 18, "parseAll valid count=" + all.size());
        for (int i = 1; i < all.size(); i++) {
            check(ValueFormat.compareUnsignedLong(all.get(i - 1).start, all.get(i).start) <= 0, "parseAll sorted");
        }

        List<RegionHelper.RegionInfo> anon = RegionHelper.filterAnonHeap(lines);
        check(anon.size() == 7, "filterAnonHeap count=" + anon.size());
        for (RegionHelper.RegionInfo r : anon) {
            check(r.isAnon, "anon flag true");
            String lower = r.name.toLowerCase(java.util.Locale.US);
            check(!lower.contains("dalvik") && !lower.contains("webview") && !lower.contains("partitionalloc")
                    && !lower.contains(".so") && !lower.contains(".apk") && !lower.contains("stack")
                    && !lower.contains("kgsl") && !lower.contains("dmabuf"),
                    "excluded leaked into filterAnonHeap: " + r.name);
        }

        List<RegionHelper.RegionInfo> rec = RegionHelper.recommendEmulatorRegions(lines);
        check(rec.size() == 7, "recommendEmulatorRegions count=" + rec.size());
        // tier 0 (memfd/anon/ashmem) 在 tier 1 (scudo/libc/bionic/jemalloc) 之前
        check("GBA EWRAM (256KB)".equals(rec.get(0).emuHint), "rec[0]=" + rec.get(0).emuHint);
        check("GBA RAM (288KB)".equals(rec.get(1).emuHint), "rec[1]=" + rec.get(1).emuHint);
        check("PSP/Wii/3DS RAM (64MB)".equals(rec.get(2).emuHint), "rec[2]=" + rec.get(2).emuHint);
        check("PSP/PS2 RAM (32MB)".equals(rec.get(3).emuHint), "rec[3]=" + rec.get(3).emuHint);

        // null / empty 安全
        check(RegionHelper.parseAll(null).isEmpty(), "parseAll null");
        check(RegionHelper.filterAnonHeap(null).isEmpty(), "filterAnonHeap null");
        check(RegionHelper.filterByScope(null, Native.SCOPE_EMU_SMALL).isEmpty(), "filterByScope null");
        check(RegionHelper.recommendEmulatorRegions(null).isEmpty(), "recommend null");
    }

    private static void testEmuHintsAndScopeFilter() {
        // 全量 13 种模拟器 RAM 尺寸特征验证（仅 isAnon 区间命中）
        long[] sizes = {
            32L * 1024, 64L * 1024, 128L * 1024, 256L * 1024, 288L * 1024,
            2L * 1024 * 1024, 4L * 1024 * 1024, 8L * 1024 * 1024,
            16L * 1024 * 1024, 24L * 1024 * 1024, 32L * 1024 * 1024,
            64L * 1024 * 1024, 128L * 1024 * 1024
        };
        String[] expectedHints = {
            "GBA IWRAM (32KB)",
            "MD/GBC RAM (64KB)",
            "SFC/SNES RAM (128KB)",
            "GBA EWRAM (256KB)",
            "GBA RAM (288KB)",
            "PS1 RAM (2MB)",
            "NDS/N64 RAM (4MB)",
            "N64/DSi RAM (8MB)",
            "DC/DSi RAM (16MB)",
            "GC RAM (24MB)",
            "PSP/PS2 RAM (32MB)",
            "PSP/Wii/3DS RAM (64MB)",
            "3DS RAM (128MB)"
        };
        long base = 0x100000000L;
        for (int i = 0; i < sizes.length; i++) {
            String anonLine = Long.toHexString(base) + "-" + Long.toHexString(base + sizes[i]) + " rw-p ";
            RegionHelper.RegionInfo rAnon = RegionHelper.parseLine(anonLine);
            check(rAnon != null && rAnon.isAnon && expectedHints[i].equals(rAnon.emuHint),
                    "hint[" + i + "]=" + (rAnon == null ? "null" : rAnon.emuHint));

            // 同尺寸 jit-cache / jit-code-cache / jit-zygote-cache / .so 必须排除（isAnon=false, emuHint=""）
            String[] excludedNames = {
                "/memfd:jit-cache (deleted)",
                "/memfd:jit-zygote-cache (deleted)",
                "[anon:jit-code-cache]",
                "/data/app/libfoo.so"
            };
            for (String exName : excludedNames) {
                String exLine = Long.toHexString(base) + "-" + Long.toHexString(base + sizes[i]) + " rw-s " + exName;
                RegionHelper.RegionInfo rEx = RegionHelper.parseLine(exLine);
                check(rEx != null && !rEx.isAnon && "".equals(rEx.emuHint),
                        "excluded size=" + sizes[i] + " name=" + exName);
            }
            base += 0x10000000L;
        }

        // filterByScope 边界验证（SMALL: 32K..512K, MED: 1M..8M, LARGE: 16M..64M）
        String[] scopeLines = {
            "10000000-10007000 rw-p ",                             // 28KB (<32K)
            "11000000-11008000 rw-p ",                             // 32KB (SMALL)
            "12000000-12080000 rw-s /dev/ashmem/gba (deleted)",    // 512KB (SMALL)
            "13000000-13081000 rw-p ",                             // 516KB (none)
            "14000000-14040000 rw-s /memfd:jit-cache (deleted)",   // 256KB jit-cache (excluded)
            "15000000-15100000 rw-p ",                             // 1MB (MED)
            "16000000-16800000 rw-p [anon:n64]",                   // 8MB (MED)
            "17000000-17c00000 rw-p ",                             // 12MB (none)
            "18000000-19000000 rw-p ",                             // 16MB (LARGE)
            "20000000-24000000 rw-s /memfd:psp_ram (deleted)",     // 64MB (LARGE)
            "28000000-30000000 rw-p ",                             // 128MB (none for LARGE)
            "34000000-36000000 rw-p [anon:dalvik-main space]"      // 32MB dalvik (excluded)
        };
        check(RegionHelper.filterByScope(scopeLines, Native.SCOPE_ALL).size() == 12, "SCOPE_ALL=12");
        check(RegionHelper.filterByScope(scopeLines, Native.SCOPE_ANON_HEAP).size() == 10, "SCOPE_ANON_HEAP=10");
        List<RegionHelper.RegionInfo> small = RegionHelper.filterByScope(scopeLines, Native.SCOPE_EMU_SMALL);
        check(small.size() == 2 && small.get(0).size == 32L * 1024 && small.get(1).size == 512L * 1024, "SCOPE_EMU_SMALL");
        List<RegionHelper.RegionInfo> med = RegionHelper.filterByScope(scopeLines, Native.SCOPE_EMU_MED);
        check(med.size() == 2 && med.get(0).size == 1L * 1024 * 1024 && med.get(1).size == 8L * 1024 * 1024, "SCOPE_EMU_MED");
        List<RegionHelper.RegionInfo> large = RegionHelper.filterByScope(scopeLines, Native.SCOPE_EMU_LARGE);
        check(large.size() == 2 && large.get(0).size == 16L * 1024 * 1024 && large.get(1).size == 64L * 1024 * 1024, "SCOPE_EMU_LARGE");
        check(RegionHelper.filterByScope(scopeLines, Native.SCOPE_RANGE).isEmpty(), "SCOPE_RANGE empty");
    }

    private static void testFormatSize() {
        check("0 B".equals(RegionHelper.formatSize(-5)), "neg");
        check("0 B".equals(RegionHelper.formatSize(0)), "0 B");
        check("512 B".equals(RegionHelper.formatSize(512)), "512 B");
        check("1 KB".equals(RegionHelper.formatSize(1024)), "1 KB");
        check("256 KB".equals(RegionHelper.formatSize(256L * 1024L)), "256 KB");
        check("1.5 KB".equals(RegionHelper.formatSize(1536)), "1.5 KB");
        check("32.0 MB".equals(RegionHelper.formatSize(32L * 1024L * 1024L)), "32.0 MB");
        check("1.2 GB".equals(RegionHelper.formatSize((long) (1.2 * 1024L * 1024L * 1024L))), "1.2 GB");
    }

    public static void main(String[] args) {
        testXorProperties();
        testParseAndRegions();
        testEmuHintsAndScopeFilter();
        testFormatSize();
        System.out.println("RegionHelper 自测：" + passed + " 通过 / 0 失败");
    }
}
