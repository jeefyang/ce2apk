package com.ce2apk.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 内存区域解析、过滤、模拟器 RAM 推荐与 XOR 编解码辅助（纯 Java，无 Android 依赖）。
 */
public final class RegionHelper {
    private RegionHelper() {}

    public static final class RegionInfo {
        public final long start;
        public final long end;
        public final long size;
        public final String perms;      // 如 "rw-p" / "rw-s" / "rw-"
        public final String name;       // 去尾空格，匿名则 ""
        public final boolean isAnon;    // 匿名 / ashmem / memfd / [heap] / scudo / libc_malloc（非 dalvik/so/webview）
        public final String emuHint;    // 模拟器 RAM 特征提示，非特征为空串 ""
        public final String rawLine;

        public RegionInfo(long start, long end, String perms, String name,
                          boolean isAnon, String emuHint, String rawLine) {
            this.start = start;
            this.end = end;
            this.size = end - start;
            this.perms = perms;
            this.name = name;
            this.isAnon = isAnon;
            this.emuHint = emuHint;
            this.rawLine = rawLine;
        }
    }

    private static final long SIZE_32K  = 32L * 1024L;
    private static final long SIZE_64K  = 64L * 1024L;
    private static final long SIZE_128K = 128L * 1024L;
    private static final long SIZE_256K = 256L * 1024L;
    private static final long SIZE_288K = 288L * 1024L;
    private static final long SIZE_512K = 512L * 1024L;
    private static final long SIZE_1M   = 1L * 1024L * 1024L;
    private static final long SIZE_2M   = 2L * 1024L * 1024L;
    private static final long SIZE_4M   = 4L * 1024L * 1024L;
    private static final long SIZE_8M   = 8L * 1024L * 1024L;
    private static final long SIZE_16M  = 16L * 1024L * 1024L;
    private static final long SIZE_24M  = 24L * 1024L * 1024L;
    private static final long SIZE_32M  = 32L * 1024L * 1024L;
    private static final long SIZE_64M  = 64L * 1024L * 1024L;
    private static final long SIZE_128M = 128L * 1024L * 1024L;

    private static final String[] EXCLUDED_KEYWORDS = {
        "[anon:dalvik",
        "dalvik",
        "jit-cache",
        "jit-code-cache",
        "jit-zygote-cache",
        "[stack",
        "[anon:stack_and_tls",
        "[vvar]",
        "[vdso]",
        "/dev/kgsl",
        "/dev/mali",
        "/dev/binder",
        "dmabuf",
        "webview",
        "chrome",
        "chromium",
        "partitionalloc",
        ".so",
        ".dex",
        ".odex",
        ".vdex",
        ".oat",
        ".art",
        ".apk",
        ".jar",
        ".ttf",
        ".otf"
    };

    private static boolean isExcludedName(String name) {
        if (name == null || name.isEmpty()) return false;
        String lower = name.toLowerCase(Locale.US);
        for (String kw : EXCLUDED_KEYWORDS) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private static boolean isAnonHeapName(String name) {
        if (name == null || name.isEmpty()) return true;
        if (isExcludedName(name)) return false;
        return name.equals("[heap]")
                || name.startsWith("[anon:scudo:")
                || name.startsWith("[anon:libc_malloc")
                || name.startsWith("[anon:bionic")
                || name.startsWith("[anon:jemalloc")
                || name.startsWith("[anon:")
                || name.startsWith("/dev/ashmem")
                || name.contains("memfd:");
    }

    private static String detectEmuHint(long size, boolean isAnon) {
        if (!isAnon) return "";
        if (size == SIZE_32K)  return "GBA IWRAM (32KB)";
        if (size == SIZE_64K)  return "MD/GBC RAM (64KB)";
        if (size == SIZE_128K) return "SFC/SNES RAM (128KB)";
        if (size == SIZE_256K) return "GBA EWRAM (256KB)";
        if (size == SIZE_288K) return "GBA RAM (288KB)";
        if (size == SIZE_2M)   return "PS1 RAM (2MB)";
        if (size == SIZE_4M)   return "NDS/N64 RAM (4MB)";
        if (size == SIZE_8M)   return "N64/DSi RAM (8MB)";
        if (size == SIZE_16M)  return "DC/DSi RAM (16MB)";
        if (size == SIZE_24M)  return "GC RAM (24MB)";
        if (size == SIZE_32M)  return "PSP/PS2 RAM (32MB)";
        if (size == SIZE_64M)  return "PSP/Wii/3DS RAM (64MB)";
        if (size == SIZE_128M) return "3DS RAM (128MB)";
        return "";
    }

    private static boolean isValidPerms(String perms) {
        int len = perms.length();
        if (len != 3 && len != 4) return false;
        char c0 = perms.charAt(0), c1 = perms.charAt(1), c2 = perms.charAt(2);
        if ((c0 != 'r' && c0 != '-') || (c1 != 'w' && c1 != '-') || (c2 != 'x' && c2 != '-')) {
            return false;
        }
        if (len == 4) {
            char c3 = perms.charAt(3);
            return c3 == 'p' || c3 == 's' || c3 == '-';
        }
        return true;
    }

    /** 解析单行 scannableMaps() / regionForAddr() 输出；非法返回 null。 */
    public static RegionInfo parseLine(String line) {
        if (line == null) return null;
        int n = line.length();
        int i = 0;
        while (i < n && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        if (i >= n) return null;

        int rangeEnd = i;
        while (rangeEnd < n && line.charAt(rangeEnd) != ' ' && line.charAt(rangeEnd) != '\t') {
            rangeEnd++;
        }
        String rangePart = line.substring(i, rangeEnd);
        int dash = rangePart.indexOf('-');
        if (dash <= 0 || dash >= rangePart.length() - 1 || rangePart.indexOf('-', dash + 1) >= 0) {
            return null;
        }
        Long startObj = ValueFormat.parseUnsignedHexLong(rangePart.substring(0, dash));
        Long endObj = ValueFormat.parseUnsignedHexLong(rangePart.substring(dash + 1));
        if (startObj == null || endObj == null) return null;
        long start = startObj.longValue();
        long end = endObj.longValue();
        if (ValueFormat.compareUnsignedLong(start, end) >= 0) return null;
        long size = end - start;
        if (size <= 0) return null;

        i = rangeEnd;
        while (i < n && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        if (i >= n) return null;

        int permsEnd = i;
        while (permsEnd < n && line.charAt(permsEnd) != ' ' && line.charAt(permsEnd) != '\t') {
            permsEnd++;
        }
        String perms = line.substring(i, permsEnd);
        if (!isValidPerms(perms)) return null;

        String name = line.substring(permsEnd).trim();
        boolean isAnon = isAnonHeapName(name);
        String emuHint = detectEmuHint(size, isAnon);
        return new RegionInfo(start, end, perms, name, isAnon, emuHint, line);
    }

    private static final Comparator<RegionInfo> BY_ADDR = new Comparator<RegionInfo>() {
        @Override
        public int compare(RegionInfo a, RegionInfo b) {
            int c = ValueFormat.compareUnsignedLong(a.start, b.start);
            return c != 0 ? c : ValueFormat.compareUnsignedLong(a.end, b.end);
        }
    };

    /** 解析全部 maps 行并按地址排序返回。 */
    public static List<RegionInfo> parseAll(String[] lines) {
        List<RegionInfo> out = new ArrayList<>();
        if (lines == null) return out;
        for (String line : lines) {
            RegionInfo info = parseLine(line);
            if (info != null) out.add(info);
        }
        Collections.sort(out, BY_ADDR);
        return out;
    }

    private static int emuTier(RegionInfo r) {
        boolean isShared = r.perms.length() == 4 && r.perms.charAt(3) == 's';
        if (r.name.isEmpty() || isShared || r.name.startsWith("/dev/ashmem") || r.name.contains("memfd:")) {
            return 0;
        }
        return 1;
    }

    private static int emuSizeRank(long size) {
        if (size == SIZE_256K) return 0;
        if (size == SIZE_288K) return 1;
        if (size == SIZE_2M)   return 2;
        if (size == SIZE_4M)   return 3;
        if (size == SIZE_8M)   return 4;
        if (size == SIZE_16M)  return 5;
        if (size == SIZE_24M)  return 6;
        if (size == SIZE_32M)  return 7;
        if (size == SIZE_64M)  return 8;
        if (size == SIZE_128M) return 9;
        if (size == SIZE_128K) return 10;
        if (size == SIZE_64K)  return 11;
        if (size == SIZE_32K)  return 12;
        return 13;
    }

    /**
     * 返回推荐的模拟器 RAM 候选区（按匹配优先级排序：先 256KB/288KB/2MB/4MB/32MB/64MB 匿名或共享区，
     * 排除明确的系统/dalvik/so/apk/webview 映射）。
     */
    public static List<RegionInfo> recommendEmulatorRegions(String[] lines) {
        List<RegionInfo> all = parseAll(lines);
        List<RegionInfo> out = new ArrayList<>();
        for (RegionInfo r : all) {
            if (!r.emuHint.isEmpty()) out.add(r);
        }
        Collections.sort(out, new Comparator<RegionInfo>() {
            @Override
            public int compare(RegionInfo a, RegionInfo b) {
                int t = Integer.compare(emuTier(a), emuTier(b));
                if (t != 0) return t;
                int s = Integer.compare(emuSizeRank(a.size), emuSizeRank(b.size));
                if (s != 0) return s;
                return BY_ADDR.compare(a, b);
            }
        });
        return out;
    }

    /**
     * 返回“匿名与共享堆”过滤后的区间（用于展示统计：共 N 段 / X MB）。
     */
    public static List<RegionInfo> filterAnonHeap(String[] lines) {
        return filterByScope(lines, Native.SCOPE_ANON_HEAP);
    }

    /**
     * 按扫描范围档位返回匹配的 RegionInfo 列表（支持 SCOPE_ALL / SCOPE_ANON_HEAP /
     * SCOPE_EMU_SMALL / SCOPE_EMU_MED / SCOPE_EMU_LARGE）。
     */
    public static List<RegionInfo> filterByScope(String[] lines, int scope) {
        List<RegionInfo> all = parseAll(lines);
        if (scope == Native.SCOPE_ALL) return all;
        List<RegionInfo> out = new ArrayList<>();
        for (RegionInfo r : all) {
            if (!r.isAnon) continue;
            if (scope == Native.SCOPE_ANON_HEAP) {
                out.add(r);
            } else if (scope == Native.SCOPE_EMU_SMALL) {
                if (r.size >= SIZE_32K && r.size <= SIZE_512K) out.add(r);
            } else if (scope == Native.SCOPE_EMU_MED) {
                if (r.size >= SIZE_1M && r.size <= SIZE_8M) out.add(r);
            } else if (scope == Native.SCOPE_EMU_LARGE) {
                if (r.size >= SIZE_16M && r.size <= SIZE_64M) out.add(r);
            }
        }
        return out;
    }

    /** 格式化字节大小为紧凑人类可读串，如 "256 KB"、"32.0 MB"、"1.2 GB"。 */
    public static String formatSize(long bytes) {
        if (bytes < 0) bytes = 0;
        if (bytes < 1024L) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            if (bytes % 1024L == 0) {
                return (bytes / 1024L) + " KB";
            }
            return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        }
        if (bytes < 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    /** 按整数类型宽度计算位掩码。 */
    public static long typeMask(int type) {
        switch (type) {
            case Native.T_I8:  return 0xFFL;
            case Native.T_I16: return 0xFFFFL;
            case Native.T_I32:
            case Native.T_F32: return 0xFFFFFFFFL;
            default:           return -1L;
        }
    }

    private static long signExtend(long bits, int type) {
        switch (type) {
            case Native.T_I8:  return (byte) bits;
            case Native.T_I16: return (short) bits;
            case Native.T_I32: return (int) bits;
            default:           return bits;
        }
    }

    /**
     * XOR 编码：返回按类型宽度截断并做有符号补码扩展后的 long，
     * 保证落在 [min(type), max(type)] 内，可直接安全传给 Native.writeLong(addr, type, encoded)。
     */
    public static long xorEncode(long plain, long key, int type) {
        long bits = (plain ^ key) & typeMask(type);
        return signExtend(bits, type);
    }

    /** XOR 解码：返回有符号明文 long。 */
    public static long xorDecodeSigned(long raw, long key, int type) {
        long bits = (raw ^ key) & typeMask(type);
        return signExtend(bits, type);
    }
}
