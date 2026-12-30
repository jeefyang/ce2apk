package com.ce2apk.core;

import java.util.Arrays;

/**
 * 字节搜索模式的解析/格式化（M5 契约）。
 *   parse("A1 ?? FF")   → pat[] / mask[]（mask 0 = 通配，非 0 = 精确）
 *   format(pat, mask)   → "A1 ?? FF"
 * 允许的输入：两位十六进制（大小写均可）、"??"、空白分隔（空格/制表/换行都当分隔）。
 *
 * 解析规则（逐字节）：
 *   - 空白（空格 / 制表 / 换行 / 回车）只作分隔，可任意连写；
 *   - 一个 token（连续非空白）按 2 个字符一组切：要么 "??"（通配），要么两位十六进制；
 *   - token 长度不是 2 的倍数、出现非 hex 字符、单个 '?' 或以 '?' 打头又不是 "??" → null；
 *   - 空串 / 全空白 → null；字节数超过 {@link #MAX_BYTES}（4096）→ null。
 */
public final class BytesPattern {
    /** 单条模式允许的最大字节数（含通配位）。 */
    public static final int MAX_BYTES = 4096;

    public final byte[] pat;
    public final byte[] mask;

    private BytesPattern(byte[] pat, byte[] mask) { this.pat = pat; this.mask = mask; }

    /** 解析；非法返回 null（空串、奇数位、非法字符、非 ?? 的非 hex、超过 4096 字节） */
    public static BytesPattern parse(String text) {
        if (text == null) return null;

        final int n = text.length();
        byte[] pat = new byte[Math.min(64, MAX_BYTES)];
        byte[] mask = new byte[pat.length];
        int count = 0;

        int i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (isSep(c)) { i++; continue; }

            /* 一个连续非空白 token：按 2 字符一组逐字节解析（也允许 A1??FF 这样连写） */
            while (i < n && !isSep(text.charAt(i))) {
                if (count >= MAX_BYTES) return null;
                if (count == pat.length) {
                    int cap = Math.min(pat.length * 2, MAX_BYTES);
                    pat = Arrays.copyOf(pat, cap);
                    mask = Arrays.copyOf(mask, cap);
                }
                char c0 = text.charAt(i);
                if (c0 == '?') {
                    /* 通配必须是恰好两个 '?'；'?' 后面接别的（含单个 '?' / hex）都不合法 */
                    if (i + 1 >= n || text.charAt(i + 1) != '?') return null;
                    pat[count] = 0;
                    mask[count] = 0;
                    count++;
                    i += 2;
                } else {
                    int hi = hexVal(c0);
                    if (hi < 0) return null;
                    if (i + 1 >= n) return null;
                    int lo = hexVal(text.charAt(i + 1));
                    if (lo < 0) return null;
                    pat[count] = (byte) ((hi << 4) | lo);
                    mask[count] = (byte) 0xFF;
                    count++;
                    i += 2;
                }
            }
        }

        if (count == 0) return null;
        return new BytesPattern(Arrays.copyOf(pat, count), Arrays.copyOf(mask, count));
    }

    /** 反向格式化："A1 ?? FF"（大写两位 hex，通配位写 "??"，单空格分隔） */
    public String format() {
        return format(pat, mask);
    }

    /** 静态版本，便于外部按 pat/mask 直接格式化（mask[i]==0 视为通配）。 */
    public static String format(byte[] pat, byte[] mask) {
        if (pat == null) return "";
        int n = pat.length;
        StringBuilder sb = new StringBuilder(n * 3);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append(' ');
            boolean wild = mask == null || i >= mask.length || mask[i] == 0;
            if (wild) {
                sb.append("??");
            } else {
                int v = pat[i] & 0xFF;
                sb.append(HEX[(v >>> 4) & 0xF]).append(HEX[v & 0xF]);
            }
        }
        return sb.toString();
    }

    /** 至少有一个字节是精确的（全 ?? 的模式没意义，UI 用这个判断能不能搜） */
    public boolean hasFixedByte() {
        for (byte m : mask) {
            if (m != 0) return true;
        }
        return false;
    }

    /** 字节数（含通配位）。 */
    public int length() {
        return pat.length;
    }

    @Override
    public String toString() {
        return format();
    }

    /* ---------------- 内部小工具 ---------------- */

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    private static boolean isSep(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r';
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        return -1;
    }
}
