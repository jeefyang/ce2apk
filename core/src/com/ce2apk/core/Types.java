package com.ce2apk.core;

/** 支持的类型 + 有符号解码 / 范围 / 比较。 */
public final class Types {
    public static final int I8 = 0, I16 = 1, I32 = 2, I64 = 3, F32 = 4, F64 = 5;

    public static int sizeOf(int t) {
        switch (t) { case I8: return 1; case I16: return 2; case I32: return 4;
            case I64: return 8; case F32: return 4; default: return 8; }
    }
    public static boolean isFloat(int t) { return t == F32 || t == F64; }

    /** 有符号整数解码（补码） */
    public static long signed(long raw, int t) {
        int bits = sizeOf(t) * 8;
        long mod = (bits == 64) ? 0 : (1L << bits);
        if (bits == 64) return raw;
        if (raw >= mod / 2) return raw - mod;
        return raw;
    }
    public static double asDouble(long raw, int t) {
        if (t == F32) return Float.intBitsToFloat((int) raw);
        if (t == F64) return Double.longBitsToDouble(raw);
        return signed(raw, t);
    }
    public static long maxOf(int t) {
        int bits = sizeOf(t) * 8;
        return bits == 64 ? Long.MAX_VALUE : (1L << (bits - 1)) - 1;
    }
    public static long minOf(int t) {
        int bits = sizeOf(t) * 8;
        return bits == 64 ? Long.MIN_VALUE : -(1L << (bits - 1));
    }
    /** 浮点比较前先按目标精度收敛（f32 用 float 精度） */
    public static double roundFor(double v, int t) {
        return t == F32 ? (double) (float) v : v;
    }
}
