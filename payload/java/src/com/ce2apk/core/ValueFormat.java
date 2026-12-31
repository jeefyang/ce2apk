package com.ce2apk.core;

import java.math.BigDecimal;
import java.util.Locale;

/**
 * 「显示 = 输入」的进制与格式化工具（M1 契约，实现在 payload/java/src/com/ce2apk/core/ValueFormat.java）。
 * 规则：
 *   - 全局一个 hex 开关（0x）：显示与输入都按它走
 *   - f32 / f64 强制十进制（hex 开关对浮点无效）
 *   - 整数支持十进制与十六进制解析；越界返回 null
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

    /** 无符号格式化（T_I8 -> 0..255, T_I16 -> 0..65535, T_I32 -> 0..4294967295；i64/浮点回退原 format） */
    public static String formatUnsigned(long raw, int type, boolean hex) {
        checkType(type);
        if (type == Native.T_I8 || type == Native.T_I16 || type == Native.T_I32) {
            if (hex) return format(raw, type, true);
            int bits = intBits(type);
            long u = raw & mask(bits);
            return Long.toString(u);
        }
        return format(raw, type, hex);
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

    /**
     * 解析无符号整数输入并返回按 type 有符号补码扩展的 long（可直接传 Native.scanFirstLong / writeLong）。
     * 超出无符号范围或非法输入（含负号/正号/小数/浮点类型）返回 null。
     */
    public static Long parseUnsignedIntToSignedLong(String text, int type, boolean hex) {
        checkType(type);
        if (text == null || isFloat(type)) return null;
        String s = text.trim();
        if (s.isEmpty() || s.startsWith("-") || s.startsWith("+")) return null;

        boolean prefix = s.startsWith("0x") || s.startsWith("0X");
        String body = prefix ? s.substring(2) : s;
        if (body.isEmpty()) return null;

        int bits = intBits(type);
        if (prefix || hex) {
            if (!HEX_DIGITS_RE.matcher(body).matches()) return null;
            Long uObj = parseUnsignedHexLong(body);
            if (uObj == null) return null;
            long u = uObj.longValue();
            if (bits < 64 && (u & ~mask(bits)) != 0) return null;
            return Long.valueOf(signExtend(u, bits));
        }

        if (!DEC_INT_RE.matcher(body).matches()) return null;
        if (bits < 64) {
            long u;
            try {
                u = Long.parseLong(body);
            } catch (NumberFormatException e) {
                return null;
            }
            if (u < 0L || u > mask(bits)) return null;
            return Long.valueOf(signExtend(u, bits));
        }

        // 64 位无符号十进制（API 24 安全，不调用 Long.parseUnsignedLong）
        // 2^64 - 1 = 18446744073709551615 => div10 = 1844674407370955161, rem = 5
        long acc = 0L;
        final long maxDiv10 = 1844674407370955161L;
        for (int i = 0; i < body.length(); i++) {
            int d = body.charAt(i) - '0';
            if (compareUnsignedLong(acc, maxDiv10) > 0) return null;
            if (acc == maxDiv10 && d > 5) return null;
            acc = acc * 10L + d;
        }
        return Long.valueOf(acc);
    }

    /**
     * 计算浮点近似搜索区间 [low, high]：
     * "100" -> [99.5, 100.5], "12.3" -> [12.25, 12.35], "-5.25" -> [-5.255, -5.245]。
     * 非法数字返回 null。
     */
    public static double[] floatApproxBounds(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.isEmpty() || !FLOAT_RE.matcher(s).matches()) return null;
        BigDecimal bd;
        try {
            bd = new BigDecimal(s);
        } catch (NumberFormatException e) {
            return null;
        }
        int scale = bd.scale();
        if (scale < -300 || scale > 300) return null;
        BigDecimal eps = BigDecimal.valueOf(5L).scaleByPowerOfTen(-(scale + 1));
        double lo = bd.subtract(eps).doubleValue();
        double hi = bd.add(eps).doubleValue();
        if (Double.isNaN(lo) || Double.isInfinite(lo) || Double.isNaN(hi) || Double.isInfinite(hi)) {
            return null;
        }
        if (lo > hi) return null;
        return new double[]{lo, hi};
    }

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

    /** 类型显示名（i8 / i16 / i32 / i64 / f32 / f64） */
    public static String typeName(int type) {
        checkType(type);
        return NAMES[type];
    }
}
