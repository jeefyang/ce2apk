package com.ce2apk.core;

import java.util.Locale;

/**
 * 「显示 = 输入」的进制与格式化工具（M1 契约，实现在 payload/java/src/com/ce2apk/core/ValueFormat.java）。
 * 规则：
 *   - 全局一个 hex 开关（0x）：显示与输入都按它走
 *   - f32 / f64 强制十进制（hex 开关对浮点无效）
 *   - 整数支持十进制与十六进制解析；越界返回 null
 *
 * <h3>raw 位模式约定（format 的输入）</h3>
 * {@code raw} 是内存按小端解码出来的原始位模式，按「<b>该类型位宽截断后的无符号值</b>」约定：
 * <ul>
 *   <li>i8  : 取 raw 的 bit0..7   （-1 时 raw = 0xFF）</li>
 *   <li>i16 : 取 raw 的 bit0..15  （-1 时 raw = 0xFFFF）</li>
 *   <li>i32 : 取 raw 的 bit0..31  （-1 时 raw = 0xFFFFFFFF）</li>
 *   <li>i64 : 全部 64 位        （-1 时 raw = 0xFFFFFFFFFFFFFFFF）</li>
 *   <li>f32 : bit0..31 是 IEEE-754 binary32 位模式</li>
 *   <li>f64 : 全部 64 位是 IEEE-754 binary64 位模式</li>
 * </ul>
 * 高位垃圾（例如调用方把 i8 的 -1 符号扩展成 0xFFFFFFFFFFFFFF80 传进来）会被掩码忽略，
 * 结果与传 0xFF 一致 —— 也就是「按位宽截断」是格式化前必经的一步。
 *
 * <h3>显示（format）</h3>
 * <ul>
 *   <li>整数 + hexMode=true  → {@code "0x"} + 大写十六进制，补零到 i8:2 / i16:4 / i32:8 / i64:16 位，
 *       显示的是<b>无符号位模式</b>（i8 的 -1 显示 {@code 0xFF}）</li>
 *   <li>整数 + hexMode=false → 有符号十进制（i64 的 -9223372036854775808 正常输出）</li>
 *   <li>f32 / f64 → 永远十进制，hexMode 被忽略；f32 用 {@link Float#toString(float)} 语义
 *       （0.1f 显示 {@code 0.1}，不出现 {@code 0.10000000149011612} 这种噪声）</li>
 * </ul>
 *
 * <h3>输入（parse）</h3>
 * <ul>
 *   <li>前后空白忽略；不接受正号 {@code '+'}；不接受 {@code 1_000} 这种 Java 下划线写法</li>
 *   <li>{@code 0x} / {@code 0X} 前缀：<b>无论 hexMode</b> 一律按十六进制解析</li>
 *   <li>整数 + hexMode=true 时，没有前缀的 {@code "FF"} 也按十六进制解析（键盘敲 FF 就是 255 的位模式）</li>
 *   <li>整数十六进制输入按<b>无符号位模式</b>解析再按位宽校验，随后转成有符号值（CE 风格）：
 *       i8 的 {@code "FF"} → -1，{@code "80"} → -128，{@code "100"} → null（超位宽）；
 *       i64 的 {@code "FFFFFFFFFFFFFFFF"} → -1</li>
 *   <li>整数十六进制带负号（{@code "-0x10"}）：按「数值取负」语义，即 -16，结果必须落在该类型有符号范围内
 *       （i8 的 {@code "-FF"} → null，{@code "-80"} → -128）</li>
 *   <li>整数十进制输入按有符号十进制解析，越界返回 null（i8: -128..127 等）</li>
 *   <li>浮点忽略 hexMode，只接受十进制（{@code "0x1"} → null）；NaN / Infinity 字面量不被接受；
 *       f32 溢出（|v| &gt; Float.MAX_VALUE，即舍入成 Infinity）→ null</li>
 *   <li>空串 / 只有负号 / 非法字符 / 整数收到 {@code "1.5"} → null</li>
 * </ul>
 * 未知 type 一律抛 {@link IllegalArgumentException}。
 */
public final class ValueFormat {
    private ValueFormat() {}

    /** 类型显示名，下标即 Native.T_*（0..5） */
    private static final String[] NAMES = {"i8", "i16", "i32", "i64", "f32", "f64"};

    private static void checkType(int type) {
        if (type < 0 || type >= NAMES.length) {
            throw new IllegalArgumentException("未知类型: " + type);
        }
    }

    private static boolean isFloat(int type) {
        return type == Native.T_F32 || type == Native.T_F64;
    }

    /** 整数类型的位宽；非整数类型返回 0 */
    private static int intBits(int type) {
        switch (type) {
            case Native.T_I8:  return 8;
            case Native.T_I16: return 16;
            case Native.T_I32: return 32;
            case Native.T_I64: return 64;
            default:           return 0;
        }
    }

    /** 该位宽的掩码（64 位时全 1） */
    private static long mask(int bits) {
        return bits == 64 ? -1L : ((1L << bits) - 1L);
    }

    /** 把无符号位模式按位宽符号扩展成有符号值 */
    private static long signExtend(long u, int bits) {
        long m = mask(bits);
        long v = u & m;
        if (bits == 64) return v;
        long signBit = 1L << (bits - 1);
        if ((v & signBit) != 0) v |= ~m;
        return v;
    }

    /** 把原始位模式格式化成界面显示串（hexMode=true 且是整数类型时带 0x 前缀） */
    public static String format(long raw, int type, boolean hexMode) {
        checkType(type);
        if (type == Native.T_F32) {
            float f = Float.intBitsToFloat((int) (raw & 0xFFFFFFFFL));
            return Float.toString(f);                       // 强制十进制，hexMode 忽略
        }
        if (type == Native.T_F64) {
            double d = Double.longBitsToDouble(raw);
            return Double.toString(d);                      // 强制十进制，hexMode 忽略
        }
        int bits = intBits(type);
        long u = raw & mask(bits);                          // 按位宽截断成无符号位模式
        if (hexMode) {
            int digits = bits / 4;
            String h = Long.toHexString(u).toUpperCase(Locale.ROOT);
            StringBuilder sb = new StringBuilder(2 + digits);
            sb.append("0x");
            for (int i = h.length(); i < digits; i++) sb.append('0');
            sb.append(h);
            return sb.toString();
        }
        return Long.toString(signExtend(u, bits));
    }

    /** 十进制浮点字面量：可选负号 + 数字 + 可选小数点 + 可选指数；不接受正号 / 0x / NaN / Infinity */
    private static final java.util.regex.Pattern FLOAT_RE =
            java.util.regex.Pattern.compile("-?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?");
    /** 十进制整数：仅数字（负号已在外部剥离） */
    private static final java.util.regex.Pattern DEC_INT_RE =
            java.util.regex.Pattern.compile("[0-9]+");
    /** 十六进制数字（前缀与负号已在外部剥离） */
    private static final java.util.regex.Pattern HEX_DIGITS_RE =
            java.util.regex.Pattern.compile("[0-9a-fA-F]+");

    /**
     * 解析用户输入（自绘键盘敲进来的串）为 double 值，供 Native.write / scanFirst 使用。
     * @param text    键盘输入（可能带 0x 前缀、负号、小数点；空串返回 null）
     * @param type    Native.T_*
     * @param hexMode 全局 hex 开关
     * @return 解析后的值；非法输入 / 越界返回 null
     */
    public static Double parse(String text, int type, boolean hexMode) {
        checkType(type);
        if (text == null) return null;
        String s = text.trim();
        if (s.isEmpty()) return null;
        if (isFloat(type)) return parseFloat(s, type);
        Long value = parseLong(s, type, hexMode);
        return value == null ? null : value.doubleValue();
    }

    private static Double parseFloat(String s, int type) {
        if (!FLOAT_RE.matcher(s).matches()) return null;     // 挡掉 0x / NaN / Infinity / 字母 / 正号 / 空
        double d;
        try {
            d = Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return null;
        }
        if (Double.isNaN(d) || Double.isInfinite(d)) return null;   // 如 f64 "1e999"
        if (type == Native.T_F32) {
            float f;
            try {
                f = Float.parseFloat(s);
            } catch (NumberFormatException e) {
                return null;
            }
            if (Float.isNaN(f) || Float.isInfinite(f)) return null; // f32 溢出（|v| > Float.MAX_VALUE）
            return (double) f;                                      // 返回按 f32 舍入后的值，保证往返精确
        }
        return d;
    }

    /** 精确解析整数，浮点类型、非法输入或越界返回 null。 */
    public static Long parseLong(String text, int type, boolean hexMode) {
        checkType(type);
        if (text == null || isFloat(type)) return null;
        int bits = intBits(type);
        String s = text.trim();
        boolean neg = s.startsWith("-");
        String body = neg ? s.substring(1) : s;
        if (body.isEmpty()) return null;

        boolean prefix = body.startsWith("0x") || body.startsWith("0X");
        if (prefix) body = body.substring(2);
        if (body.isEmpty()) return null;

        boolean hex = prefix || hexMode;
        if (!hex) {
            if (!DEC_INT_RE.matcher(body).matches()) return null;   // "1.5" / "abc" / "1e3" 等
            long v;
            try {
                v = Long.parseLong(neg ? "-" + body : body);        // 交给 Long 判 i64 边界
            } catch (NumberFormatException e) {
                return null;
            }
            long min = bits == 64 ? Long.MIN_VALUE : -(1L << (bits - 1));
            long max = bits == 64 ? Long.MAX_VALUE : (1L << (bits - 1)) - 1L;
            if (v < min || v > max) return null;
            return v;
        }

        if (!HEX_DIGITS_RE.matcher(body).matches()) return null;
        long u;
        try {
            Long uObj = parseUnsignedHexLong(body);                 // API 21+ 兼容，支持到 0xFFFFFFFFFFFFFFFF
            if (uObj == null) return null;
            u = uObj.longValue();
        } catch (NumberFormatException e) {
            return null;
        }

        if (neg) {
            // 负号 + 十六进制：数值取负，必须落在有符号范围内（-2^(bits-1) <= -u）
            long minMag = bits == 64 ? Long.MIN_VALUE : (1L << (bits - 1));
            if (compareUnsignedLong(u, minMag) > 0) return null;
            return -u;                                   // u == 2^63 时回卷成 Long.MIN_VALUE，正好
        }

        long m = mask(bits);
        if ((u & ~m) != 0) return null;                             // 超出该类型位宽（如 i8 "0x100"）
        return signExtend(u, bits);                        // 无符号位模式 → 有符号值（i8 "FF" → -1）
    }

    /** 类型显示名（i8 / i16 / i32 / i64 / f32 / f64） */
    /** API 21+ 安全无符号 64 位十六进制解析（避免 API 26 Long.parseUnsignedLong） */
    public static Long parseUnsignedHexLong(String digits) {
        if (digits == null || digits.isEmpty()) return null;
        int start = 0;
        int len = digits.length();
        while (start < len - 1 && digits.charAt(start) == '0') start++;
        if (len - start > 16) return null;
        long acc = 0L;
        for (int i = start; i < len; i++) {
            char c = digits.charAt(i);
            int d;
            if (c >= '0' && c <= '9') d = c - '0';
            else if (c >= 'a' && c <= 'f') d = c - 'a' + 10;
            else if (c >= 'A' && c <= 'F') d = c - 'A' + 10;
            else return null;
            acc = (acc << 4) | (d & 0xFL);
        }
        return Long.valueOf(acc);
    }

    /** API 21+ 安全无符号 64 位比较（避免 API 26 Long.compareUnsigned） */
    public static int compareUnsignedLong(long a, long b) {
        return Long.compare(a ^ Long.MIN_VALUE, b ^ Long.MIN_VALUE);
    }

    public static String typeName(int type) {
        checkType(type);
        return NAMES[type];
    }
}
