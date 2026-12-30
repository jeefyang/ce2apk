package com.ce2apk.core;

import java.util.Locale;

/**
 * hex 视图的纯文本编解码（M2 契约，实现在这里）。
 * 规则：
 *   - 偏移/地址显示：十六进制大写、补零到 16 位，带 0x 前缀（例 0x0000000056CB34C0）
 *   - 字节串：大写两位一组、空格分隔（例 "A1 B2 FF"）
 *   - 解析：接受空格分隔或连写，大小写都行；"??" 不算合法字节（返回 null）
 *   - ASCII 列：0x20..0x7E 原样，其它用 '.'
 *
 * <h3>边界约定（不抛未说明的异常）</h3>
 * <ul>
 *   <li>{@link #formatAddr(long)}：按 64 位<b>无符号</b>位模式输出 —— 负的 long（最高位为 1 的地址）
 *       用 {@link Long#toHexString(long)} 得到 16 位无符号十六进制串，再转大写，不做符号判断，
 *       因此 {@code -1L → "0xFFFFFFFFFFFFFFFF"}、{@code Long.MIN_VALUE → "0x8000000000000000"}</li>
 *   <li>{@link #hexByte(int)}：取低 8 位（{@code b & 0xFF}），两位大写</li>
 *   <li>{@link #toHex(byte[], int, int)} / {@link #ascii(byte[], int, int)}：
 *       {@code len <= 0} 一律返回 {@code ""}（先判 len，因此 data==null 且 len<=0 也是 {@code ""}）；
 *       {@code len > 0} 时 data 为 null 或 {@code off/len} 越界 → {@link IllegalArgumentException}</li>
 *   <li>{@link #parseHex(String)}：空白（空格 / \t / \n / \r / \f）可出现在任意位置并被忽略（不区分大小写）；
 *       null / 空串 / 全是空白 / 奇数个 hex 字符 / 出现任何非 hex 字符（"{@code ?}"、"{@code ??}"、中文、{@code 0x} 前缀等）
 *       → 返回 null；超过 {@value #MAX_PARSE_BYTES} 字节 → 返回 null</li>
 * </ul>
 */
public final class HexCodec {
    private HexCodec() {}

    /** parseHex 允许的最大结果字节数，超过即返回 null */
    private static final int MAX_PARSE_BYTES = 65536;

    /** formatAddr 的固定十六进制位数（64 位） */
    private static final int ADDR_HEX_DIGITS = 16;

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    /** 地址 → "0x0000000056CB34C0"（16 位十六进制大写，补零） */
    public static String formatAddr(long addr) {
        /* Long.toHexString 对负数返回 16 位无符号补码（如 -1L → "ffffffffffffffff"），
         * 对非负数返回不带前导零的最短串；统一转大写后左补 '0' 到 16 位。 */
        String h = Long.toHexString(addr).toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(2 + ADDR_HEX_DIGITS);
        sb.append("0x");
        for (int i = h.length(); i < ADDR_HEX_DIGITS; i++) {
            sb.append('0');
        }
        sb.append(h);
        return sb.toString();
    }

    /** 字节 → "A1"（大写两位） */
    public static String hexByte(int b) {
        int v = b & 0xFF;
        return new String(new char[]{HEX[v >>> 4], HEX[v & 0x0F]});
    }

    /** data[off..off+len) → "A1 B2 FF"；len<=0 返回 ""；越界抛 IllegalArgumentException */
    public static String toHex(byte[] data, int off, int len) {
        if (len <= 0) {
            return "";
        }
        checkRange(data, off, len);
        int chars = len * 3 - 1;
        if (chars < 0) {
            /* len 极大时 3*len 溢出：实际受 data.length 限制，越界检查已经挡住，这里防御性用 StringBuilder 默认容量 */
            chars = 0;
        }
        StringBuilder sb = new StringBuilder(chars);
        int end = off + len;
        for (int i = off; i < end; i++) {
            if (i > off) {
                sb.append(' ');
            }
            int v = data[i] & 0xFF;
            sb.append(HEX[v >>> 4]).append(HEX[v & 0x0F]);
        }
        return sb.toString();
    }

    /** "a1 b2ff" / "A1B2" → 字节数组；非法（奇数位、非 hex 字符、含 "??"）返回 null */
    public static byte[] parseHex(String text) {
        if (text == null) {
            return null;
        }
        int n = text.length();
        int maxNibbles = MAX_PARSE_BYTES * 2;
        /* 第一遍：跳过 ASCII 空白，校验全部为 hex 字符，统计 nibble 数，做长度上限保护 */
        int nibbles = 0;
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (isAsciiSpace(c)) {
                continue;
            }
            if (hexVal(c) < 0) {
                return null;
            }
            if (++nibbles > maxNibbles) {
                return null;
            }
        }
        if (nibbles == 0 || (nibbles & 1) != 0) {
            return null;
        }
        byte[] out = new byte[nibbles / 2];
        int idx = 0;
        int hi = -1;
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (isAsciiSpace(c)) {
                continue;
            }
            int v = hexVal(c);
            if (hi < 0) {
                hi = v;
            } else {
                out[idx++] = (byte) ((hi << 4) | v);
                hi = -1;
            }
        }
        return out;
    }

    /** data[off..off+len) → ASCII 列（可打印 0x20..0x7E，其余 '.'） */
    public static String ascii(byte[] data, int off, int len) {
        if (len <= 0) {
            return "";
        }
        checkRange(data, off, len);
        StringBuilder sb = new StringBuilder(len);
        int end = off + len;
        for (int i = off; i < end; i++) {
            int v = data[i] & 0xFF;
            sb.append(v >= 0x20 && v <= 0x7E ? (char) v : '.');
        }
        return sb.toString();
    }

    /* ---------------- 内部工具 ---------------- */

    /** 范围校验；越界或 data == null 抛 IllegalArgumentException */
    private static void checkRange(byte[] data, int off, int len) {
        if (data == null) {
            throw new IllegalArgumentException("data == null");
        }
        if (off < 0 || len < 0 || off > data.length || len > data.length - off) {
            throw new IllegalArgumentException(
                    "范围越界: off=" + off + ", len=" + len + ", data.length=" + data.length);
        }
    }

    private static boolean isAsciiSpace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == '\u000B';
    }

    private static int hexVal(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }
}
