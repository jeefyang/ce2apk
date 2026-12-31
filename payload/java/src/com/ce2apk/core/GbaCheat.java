package com.ce2apk.core;

import java.util.ArrayList;
import java.util.List;

/**
 * GBA 常用金手指明文写码解析（CodeBreaker / GameShark / 简写地址码，纯 Java，minSdk=24 兼容）：
 * - "82025A00 0063" / "83005000 03E7" (CodeBreaker 16-bit 写：8 = 16位，3 = 8位)
 * - "32025A00 0063" (CodeBreaker 8-bit 写)
 * - "02025A00:0063" / "02025A00:000F423F" / "02025A00 0063" (直写地址码，按值位数自动判 8/16/32 位)
 * 自动换算为相对 GBA RAM 基址偏移：
 * - EWRAM (0x02000000..0x0203FFFF): offset = guestAddr - 0x02000000, region = REGION_EWRAM (0)
 * - IWRAM (0x03000000..0x03007FFF): offset = guestAddr - 0x03000000, region = REGION_IWRAM (1)
 *   （若宿主为 288KB 连续 GBA RAM 块，可用 combinedOffset = (region == 0 ? offset : 0x40000 + offset)）
 */
public final class GbaCheat {
    private GbaCheat() {}

    public static final int REGION_EWRAM = 0;
    public static final int REGION_IWRAM = 1;

    private static final long EWRAM_BASE = 0x02000000L;
    private static final long EWRAM_SIZE = 0x00040000L; // 256 KB
    private static final long IWRAM_BASE = 0x03000000L;
    private static final long IWRAM_SIZE = 0x00008000L; // 32 KB

    public static final class Entry {
        public final long guestAddr;
        public final int region;
        public final long offset;
        public final long combinedOffset; // 288KB 连续块内偏移
        public final int widthBytes;      // 1 / 2 / 4
        public final int nativeType;      // Native.T_I8 / T_I16 / T_I32
        public final long rawValue;       // 无符号值
        public final long signedValue;    // 已按宽度符号扩展，可直接传 Native.writeLong
        public final String rawLine;

        public Entry(long guestAddr, int region, long offset, long combinedOffset,
                     int widthBytes, int nativeType, long rawValue, long signedValue, String rawLine) {
            this.guestAddr = guestAddr;
            this.region = region;
            this.offset = offset;
            this.combinedOffset = combinedOffset;
            this.widthBytes = widthBytes;
            this.nativeType = nativeType;
            this.rawValue = rawValue;
            this.signedValue = signedValue;
            this.rawLine = rawLine;
        }
    }

    /** 解析多行金手指文本，忽略空行与 // # 注释；返回有效条目列表（不抛异常）。 */
    public static List<Entry> parse(String text) {
        List<Entry> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int n = text.length();
        int lineStart = 0;
        for (int i = 0; i <= n; i++) {
            if (i == n || text.charAt(i) == '\n' || text.charAt(i) == '\r') {
                if (i > lineStart) {
                    Entry e = parseLine(text.substring(lineStart, i));
                    if (e != null) out.add(e);
                }
                lineStart = i + 1;
            }
        }
        return out;
    }

    private static Entry parseLine(String rawLine) {
        String s = stripComment(rawLine).trim();
        if (s.isEmpty()) return null;

        // 切分为恰好两个 token（支持 ':' 或空白分隔，如 "02025A00:0063" / "82025A00 0063"）
        String addrTok = null;
        String valTok = null;
        int colon = s.indexOf(':');
        if (colon >= 0) {
            if (s.indexOf(':', colon + 1) >= 0) return null;
            addrTok = s.substring(0, colon).trim();
            valTok = s.substring(colon + 1).trim();
            if (containsSpace(addrTok) || containsSpace(valTok)) return null;
        } else {
            int len = s.length();
            int p = 0;
            while (p < len && !isSpace(s.charAt(p))) p++;
            addrTok = s.substring(0, p);
            while (p < len && isSpace(s.charAt(p))) p++;
            int vStart = p;
            while (p < len && !isSpace(s.charAt(p))) p++;
            if (p != len) return null; // 多余 token
            valTok = s.substring(vStart, p);
        }
        if (addrTok.isEmpty() || valTok.isEmpty()) return null;

        addrTok = stripHexPrefix(addrTok);
        valTok = stripHexPrefix(valTok);
        if (addrTok.length() != 8 || !isHexDigits(addrTok) || !isHexDigits(valTok)) return null;

        Long addrObj = ValueFormat.parseUnsignedHexLong(addrTok);
        Long valObj = ValueFormat.parseUnsignedHexLong(valTok);
        if (addrObj == null || valObj == null) return null;

        long code = addrObj.longValue();
        long val = valObj.longValue();
        int op = (int) ((code >>> 28) & 0xFL);
        int bank = (int) ((code >>> 24) & 0xFL);
        if (bank != 2 && bank != 3) return null;

        long guestAddr;
        int widthBytes;
        int nativeType;
        if (op == 0x8) {
            // CodeBreaker 16-bit write: 82xxxxxx yyyy / 83xxxxxx yyyy
            if (valTok.length() > 4 || val > 0xFFFFL) return null;
            guestAddr = (bank == 2 ? EWRAM_BASE : IWRAM_BASE) | (code & 0x00FFFFFFL);
            widthBytes = 2;
            nativeType = Native.T_I16;
        } else if (op == 0x3) {
            // CodeBreaker 8-bit write: 32xxxxxx 00yy / 33xxxxxx 00yy
            if (valTok.length() > 4 || val > 0xFFL) return null;
            guestAddr = (bank == 2 ? EWRAM_BASE : IWRAM_BASE) | (code & 0x00FFFFFFL);
            widthBytes = 1;
            nativeType = Native.T_I8;
        } else if (op == 0x0) {
            // Direct write: 02xxxxxx:yy / 02xxxxxx:yyyy / 02xxxxxx:yyyyyyyy / 03xxxxxx yy
            guestAddr = code;
            int vlen = valTok.length();
            if (vlen <= 2) {
                widthBytes = 1;
                nativeType = Native.T_I8;
            } else if (vlen <= 4) {
                widthBytes = 2;
                nativeType = Native.T_I16;
            } else if (vlen <= 8) {
                widthBytes = 4;
                nativeType = Native.T_I32;
            } else {
                return null;
            }
        } else {
            return null;
        }

        int region;
        long offset;
        long combinedOffset;
        if (guestAddr >= EWRAM_BASE && guestAddr + widthBytes <= EWRAM_BASE + EWRAM_SIZE) {
            region = REGION_EWRAM;
            offset = guestAddr - EWRAM_BASE;
            combinedOffset = offset;
        } else if (guestAddr >= IWRAM_BASE && guestAddr + widthBytes <= IWRAM_BASE + IWRAM_SIZE) {
            region = REGION_IWRAM;
            offset = guestAddr - IWRAM_BASE;
            combinedOffset = EWRAM_SIZE + offset;
        } else {
            return null;
        }

        long rawValue;
        long signedValue;
        if (widthBytes == 1) {
            rawValue = val & 0xFFL;
            signedValue = (byte) rawValue;
        } else if (widthBytes == 2) {
            rawValue = val & 0xFFFFL;
            signedValue = (short) rawValue;
        } else {
            rawValue = val & 0xFFFFFFFFL;
            signedValue = (int) rawValue;
        }

        return new Entry(guestAddr, region, offset, combinedOffset,
                widthBytes, nativeType, rawValue, signedValue, rawLine);
    }

    private static String stripComment(String line) {
        int cut = line.length();
        int idx1 = line.indexOf("//");
        if (idx1 >= 0 && idx1 < cut) cut = idx1;
        int idx2 = line.indexOf('#');
        if (idx2 >= 0 && idx2 < cut) cut = idx2;
        return line.substring(0, cut);
    }

    private static String stripHexPrefix(String s) {
        if (s.startsWith("0x") || s.startsWith("0X")) return s.substring(2);
        return s;
    }

    private static boolean isSpace(char c) {
        return c == ' ' || c == '\t';
    }

    private static boolean containsSpace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (isSpace(s.charAt(i))) return true;
        }
        return false;
    }

    private static boolean isHexDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return false;
        }
        return true;
    }
}
