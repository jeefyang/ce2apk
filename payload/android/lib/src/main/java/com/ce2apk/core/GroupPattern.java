package com.ce2apk.core;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * 组合搜索表达式与字符串编码转 BytesPattern 工具（纯 Java，minSdk=24 兼容）。
 */
public final class GroupPattern {
    private GroupPattern() {}

    public static final int CHARSET_UTF8 = 0;
    public static final int CHARSET_UTF16LE = 1;
    public static final int CHARSET_UTF16BE = 2;

    private static final int MAX_WILDCARD_SKIP = 256;

    /**
     * 解析组合搜索表达式为 BytesPattern（可直接送 Native.scanFirstBytes）：
     * 支持空白/分号分隔的 token：
     *   - 显式类型：i8:V / u8:V / i16:V / u16:V / i32:V / u32:V / i64:V / f32:V / f64:V（支持 0x 十六进制整数）
     *   - 简写（默认 i32）：纯数字 token（如 "100 50" -> 两个连续 i32）
     *   - 通配跳过：??（1 字节）或 ??N（N 字节，1<=N<=256，如 "u16:14 ??2 u16:13"）
     * 非法或总字节数超过 BytesPattern.MAX_BYTES 返回 null。
     */
    public static BytesPattern parseGroup(String expr, boolean bigEndian) {
        if (expr == null) return null;
        byte[] pat = new byte[64];
        byte[] mask = new byte[64];
        int count = 0;

        int n = expr.length();
        int i = 0;
        while (i < n) {
            while (i < n && isSep(expr.charAt(i))) i++;
            if (i >= n) break;
            int start = i;
            while (i < n && !isSep(expr.charAt(i))) i++;
            String tok = expr.substring(start, i);

            if (tok.startsWith("??")) {
                int skip;
                if (tok.length() == 2) {
                    skip = 1;
                } else {
                    String num = tok.substring(2);
                    if (!isAllDigits(num) || num.length() > 4) return null;
                    skip = Integer.parseInt(num);
                    if (skip < 1 || skip > MAX_WILDCARD_SKIP) return null;
                }
                if (count + skip > BytesPattern.MAX_BYTES) return null;
                if (count + skip > pat.length) {
                    int cap = growCap(pat.length, count + skip);
                    pat = Arrays.copyOf(pat, cap);
                    mask = Arrays.copyOf(mask, cap);
                }
                for (int k = 0; k < skip; k++) {
                    pat[count] = 0;
                    mask[count] = 0;
                    count++;
                }
                continue;
            }

            int colon = tok.indexOf(':');
            String kind;
            String val;
            if (colon >= 0) {
                kind = tok.substring(0, colon).toLowerCase(Locale.US);
                val = tok.substring(colon + 1);
                if (kind.isEmpty() || val.isEmpty()) return null;
            } else {
                kind = "i32";
                val = tok;
            }

            int width;
            long rawBits;
            if ("i8".equals(kind)) {
                Long v = ValueFormat.parseLong(val, Native.T_I8, false);
                if (v == null) return null;
                width = 1;
                rawBits = v.longValue() & 0xFFL;
            } else if ("u8".equals(kind)) {
                Long v = ValueFormat.parseUnsignedIntToSignedLong(val, Native.T_I8, false);
                if (v == null) return null;
                width = 1;
                rawBits = v.longValue() & 0xFFL;
            } else if ("i16".equals(kind)) {
                Long v = ValueFormat.parseLong(val, Native.T_I16, false);
                if (v == null) return null;
                width = 2;
                rawBits = v.longValue() & 0xFFFFL;
            } else if ("u16".equals(kind)) {
                Long v = ValueFormat.parseUnsignedIntToSignedLong(val, Native.T_I16, false);
                if (v == null) return null;
                width = 2;
                rawBits = v.longValue() & 0xFFFFL;
            } else if ("i32".equals(kind)) {
                Long v = ValueFormat.parseLong(val, Native.T_I32, false);
                if (v == null) return null;
                width = 4;
                rawBits = v.longValue() & 0xFFFFFFFFL;
            } else if ("u32".equals(kind)) {
                Long v = ValueFormat.parseUnsignedIntToSignedLong(val, Native.T_I32, false);
                if (v == null) return null;
                width = 4;
                rawBits = v.longValue() & 0xFFFFFFFFL;
            } else if ("i64".equals(kind)) {
                Long v = ValueFormat.parseLong(val, Native.T_I64, false);
                if (v == null) return null;
                width = 8;
                rawBits = v.longValue();
            } else if ("f32".equals(kind)) {
                Double d = ValueFormat.parse(val, Native.T_F32, false);
                if (d == null) return null;
                width = 4;
                rawBits = Float.floatToRawIntBits(d.floatValue()) & 0xFFFFFFFFL;
            } else if ("f64".equals(kind)) {
                Double d = ValueFormat.parse(val, Native.T_F64, false);
                if (d == null) return null;
                width = 8;
                rawBits = Double.doubleToRawLongBits(d.doubleValue());
            } else {
                return null;
            }

            if (count + width > BytesPattern.MAX_BYTES) return null;
            if (count + width > pat.length) {
                int cap = growCap(pat.length, count + width);
                pat = Arrays.copyOf(pat, cap);
                mask = Arrays.copyOf(mask, cap);
            }
            for (int b = 0; b < width; b++) {
                int shift = bigEndian ? ((width - 1 - b) * 8) : (b * 8);
                pat[count] = (byte) ((rawBits >>> shift) & 0xFFL);
                mask[count] = (byte) 0xFF;
                count++;
            }
        }

        if (count == 0) return null;
        return BytesPattern.parse(BytesPattern.format(Arrays.copyOf(pat, count), Arrays.copyOf(mask, count)));
    }

    /**
     * 将字符串编码为精确匹配的 BytesPattern（ASCII/UTF-8, UTF-16LE, UTF-16BE）。
     * 空串或超出 MAX_BYTES 返回 null。
     */
    public static BytesPattern fromString(String text, int charset) {
        if (text == null || text.isEmpty()) return null;
        byte[] raw;
        if (charset == CHARSET_UTF8) {
            raw = text.getBytes(StandardCharsets.UTF_8);
        } else if (charset == CHARSET_UTF16LE) {
            raw = text.getBytes(StandardCharsets.UTF_16LE);
        } else if (charset == CHARSET_UTF16BE) {
            raw = text.getBytes(StandardCharsets.UTF_16BE);
        } else {
            return null;
        }
        if (raw.length == 0 || raw.length > BytesPattern.MAX_BYTES) return null;
        byte[] mask = new byte[raw.length];
        Arrays.fill(mask, (byte) 0xFF);
        return BytesPattern.parse(BytesPattern.format(raw, mask));
    }

    private static boolean isSep(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ';';
    }

    private static boolean isAllDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    private static int growCap(int cur, int need) {
        int cap = cur;
        while (cap < need) cap = Math.min(BytesPattern.MAX_BYTES, cap * 2);
        return Math.max(cap, need);
    }
}
