package com.ce2apk.core;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Random;

/**
 * ValueFormat 主机自测（不碰 JNI：Native 只用到编译期常量，不会加载 libutil.so）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `ValueFormat 自测：N 通过 / 0 失败`。
 */
public final class ValueFormatTest {
    private static int pass = 0;
    private static int fail = 0;

    private static final int T_I8  = Native.T_I8;
    private static final int T_I16 = Native.T_I16;
    private static final int T_I32 = Native.T_I32;
    private static final int T_I64 = Native.T_I64;
    private static final int T_F32 = Native.T_F32;
    private static final int T_F64 = Native.T_F64;

    /* ---------------- 断言小工具 ---------------- */

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    /** 字符串相等断言 */
    private static void eq(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    /** 数值相等断言（要求非 null 且 double 位相等） */
    private static void eqD(String name, Double got, double exp) {
        boolean ok = got != null && Double.compare(got.doubleValue(), exp) == 0;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    /** 非法输入：必须返回 null */
    private static void nil(String name, Double got) {
        boolean ok = got == null;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=null 实际=" + got);
        check(name, ok);
    }

    /** 未知类型：必须抛 IllegalArgumentException */
    private static void iae(String name, Runnable r) {
        boolean ok = false;
        try {
            r.run();
        } catch (IllegalArgumentException e) {
            ok = true;
        } catch (Throwable t) {
            System.out.println("[FAIL] " + name + "  期望 IllegalArgumentException，实际 " + t);
        }
        check(name, ok);
    }

    /* ---------------- 1. format：整数十六进制 / 十进制 ---------------- */

    private static void testFormatInts() {
        /* i8：raw 约定为「按位宽截断后的无符号位模式」，i8 的 -1 传 0xFF */
        eq("i8 hex 0",        "0x00", ValueFormat.format(0x00L, T_I8, true));
        eq("i8 hex 1",        "0x01", ValueFormat.format(0x01L, T_I8, true));
        eq("i8 hex -1",       "0xFF", ValueFormat.format(0xFFL, T_I8, true));
        eq("i8 hex 127",      "0x7F", ValueFormat.format(0x7FL, T_I8, true));
        eq("i8 hex -128",     "0x80", ValueFormat.format(0x80L, T_I8, true));
        eq("i8 hex 截断高位", "0xFF", ValueFormat.format(0x1FFL, T_I8, true));
        eq("i8 hex 兼容符号扩展入参", "0x80", ValueFormat.format(0xFFFFFFFFFFFFFF80L, T_I8, true));
        eq("i8 dec 0",        "0",    ValueFormat.format(0x00L, T_I8, false));
        eq("i8 dec 1",        "1",    ValueFormat.format(0x01L, T_I8, false));
        eq("i8 dec -1",       "-1",   ValueFormat.format(0xFFL, T_I8, false));
        eq("i8 dec 127",      "127",  ValueFormat.format(0x7FL, T_I8, false));
        eq("i8 dec -128",     "-128", ValueFormat.format(0x80L, T_I8, false));
        eq("i8 dec 截断高位", "-1",   ValueFormat.format(0x1FFL, T_I8, false));
        eq("i8 dec 兼容符号扩展入参", "-128", ValueFormat.format(0xFFFFFFFFFFFFFF80L, T_I8, false));

        eq("i16 hex 0",      "0x0000", ValueFormat.format(0x0000L, T_I16, true));
        eq("i16 hex 1",      "0x0001", ValueFormat.format(0x0001L, T_I16, true));
        eq("i16 hex -1",     "0xFFFF", ValueFormat.format(0xFFFFL, T_I16, true));
        eq("i16 hex 32767",  "0x7FFF", ValueFormat.format(0x7FFFL, T_I16, true));
        eq("i16 hex -32768", "0x8000", ValueFormat.format(0x8000L, T_I16, true));
        eq("i16 hex 截断高位", "0xFFFF", ValueFormat.format(0x1FFFFL, T_I16, true));
        eq("i16 dec 0",      "0",      ValueFormat.format(0x0000L, T_I16, false));
        eq("i16 dec 1",      "1",      ValueFormat.format(0x0001L, T_I16, false));
        eq("i16 dec -1",     "-1",     ValueFormat.format(0xFFFFL, T_I16, false));
        eq("i16 dec 32767",  "32767",  ValueFormat.format(0x7FFFL, T_I16, false));
        eq("i16 dec -32768", "-32768", ValueFormat.format(0x8000L, T_I16, false));
        eq("i16 dec 截断高位", "-1",   ValueFormat.format(0x1FFFFL, T_I16, false));

        eq("i32 hex 0",           "0x00000000", ValueFormat.format(0L, T_I32, true));
        eq("i32 hex 1",           "0x00000001", ValueFormat.format(1L, T_I32, true));
        eq("i32 hex -1",          "0xFFFFFFFF", ValueFormat.format(0xFFFFFFFFL, T_I32, true));
        eq("i32 hex max",         "0x7FFFFFFF", ValueFormat.format(0x7FFFFFFFL, T_I32, true));
        eq("i32 hex min",         "0x80000000", ValueFormat.format(0x80000000L, T_I32, true));
        eq("i32 hex 截断高位",    "0x00000000", ValueFormat.format(0x100000000L, T_I32, true));
        eq("i32 dec 0",           "0",           ValueFormat.format(0L, T_I32, false));
        eq("i32 dec 1",           "1",           ValueFormat.format(1L, T_I32, false));
        eq("i32 dec -1",          "-1",          ValueFormat.format(0xFFFFFFFFL, T_I32, false));
        eq("i32 dec max",         "2147483647",  ValueFormat.format(0x7FFFFFFFL, T_I32, false));
        eq("i32 dec min",         "-2147483648", ValueFormat.format(0x80000000L, T_I32, false));
        eq("i32 dec 截断高位",    "0",           ValueFormat.format(0x100000000L, T_I32, false));

        eq("i64 hex 0",   "0x0000000000000000", ValueFormat.format(0L, T_I64, true));
        eq("i64 hex 1",   "0x0000000000000001", ValueFormat.format(1L, T_I64, true));
        eq("i64 hex -1",  "0xFFFFFFFFFFFFFFFF", ValueFormat.format(-1L, T_I64, true));
        eq("i64 hex max", "0x7FFFFFFFFFFFFFFF", ValueFormat.format(Long.MAX_VALUE, T_I64, true));
        eq("i64 hex min", "0x8000000000000000", ValueFormat.format(Long.MIN_VALUE, T_I64, true));
        eq("i64 dec 0",   "0",                    ValueFormat.format(0L, T_I64, false));
        eq("i64 dec 1",   "1",                    ValueFormat.format(1L, T_I64, false));
        eq("i64 dec -1",  "-1",                   ValueFormat.format(-1L, T_I64, false));
        eq("i64 dec max", "9223372036854775807",  ValueFormat.format(Long.MAX_VALUE, T_I64, false));
        eq("i64 dec min（Long.MIN_VALUE 不炸）", "-9223372036854775808", ValueFormat.format(Long.MIN_VALUE, T_I64, false));
    }

    /* ---------------- 2. format：浮点强制十进制 ---------------- */

    private static long f32raw(float f) {
        return Float.floatToRawIntBits(f) & 0xFFFFFFFFL;
    }

    private static long f64raw(double d) {
        return Double.doubleToRawLongBits(d);
    }

    private static void testFormatFloats() {
        eq("f32 0.1 十进制干净", "0.1", ValueFormat.format(f32raw(0.1f), T_F32, false));
        eq("f32 0.1 hexMode 被忽略", "0.1", ValueFormat.format(f32raw(0.1f), T_F32, true));
        eq("f32 1.5", "1.5", ValueFormat.format(f32raw(1.5f), T_F32, true));
        eq("f32 -2.25", "-2.25", ValueFormat.format(f32raw(-2.25f), T_F32, false));
        eq("f32 +0.0", "0.0", ValueFormat.format(f32raw(0.0f), T_F32, false));
        eq("f32 -0.0", "-0.0", ValueFormat.format(f32raw(-0.0f), T_F32, false));
        eq("f32 MAX", "3.4028235E38", ValueFormat.format(f32raw(Float.MAX_VALUE), T_F32, true));
        eq("f32 MIN（最小正次正规）", "1.4E-45", ValueFormat.format(f32raw(Float.MIN_VALUE), T_F32, false));
        eq("f32 忽略 raw 高 32 位垃圾",
                ValueFormat.format(f32raw(0.5f), T_F32, false),
                ValueFormat.format(0xDEADBEEF00000000L | f32raw(0.5f), T_F32, false));
        check("f32 0.1 不含 0.10000000149011612 噪声",
                !ValueFormat.format(f32raw(0.1f), T_F32, false).contains("0.10000000149011612"));

        eq("f64 0.1 十进制干净", "0.1", ValueFormat.format(f64raw(0.1), T_F64, true));
        eq("f64 pi", "3.141592653589793", ValueFormat.format(f64raw(Math.PI), T_F64, false));
        eq("f64 +0.0", "0.0", ValueFormat.format(0L, T_F64, false));
        eq("f64 -1.5", "-1.5", ValueFormat.format(f64raw(-1.5), T_F64, false));
        eq("f64 MAX", "1.7976931348623157E308", ValueFormat.format(f64raw(Double.MAX_VALUE), T_F64, true));
        eq("f64 MIN（最小正次正规）", "4.9E-324", ValueFormat.format(f64raw(Double.MIN_VALUE), T_F64, false));
        eq("f64 100.0", "100.0", ValueFormat.format(f64raw(100.0), T_F64, false));
    }

    /* ---------------- 3. parse：整数（十进制 / 十六进制 / 越界 / 非法） ---------------- */

    private static void testParseInts() {
        /* i8 十进制 */
        eqD("i8 十进制 0", ValueFormat.parse("0", T_I8, false), 0);
        eqD("i8 十进制 1", ValueFormat.parse("1", T_I8, false), 1);
        eqD("i8 十进制 -1", ValueFormat.parse("-1", T_I8, false), -1);
        eqD("i8 十进制 127", ValueFormat.parse("127", T_I8, false), 127);
        eqD("i8 十进制 -128", ValueFormat.parse("-128", T_I8, false), -128);
        eqD("i8 十进制 前后空白", ValueFormat.parse("  \t42\n ", T_I8, false), 42);
        nil("i8 十进制 128 越界", ValueFormat.parse("128", T_I8, false));
        nil("i8 十进制 -129 越界", ValueFormat.parse("-129", T_I8, false));
        nil("i8 十进制 255 越界（十进制是有符号语义）", ValueFormat.parse("255", T_I8, false));

        /* i8 十六进制：无前缀 + hexMode=true（CE 风格：FF → -1） */
        eqD("i8 hexMode FF → -1", ValueFormat.parse("FF", T_I8, true), -1);
        eqD("i8 hexMode 7F → 127", ValueFormat.parse("7F", T_I8, true), 127);
        eqD("i8 hexMode 80 → -128", ValueFormat.parse("80", T_I8, true), -128);
        eqD("i8 hexMode 00 → 0", ValueFormat.parse("00", T_I8, true), 0);
        eqD("i8 hexMode 10 → 16", ValueFormat.parse("10", T_I8, true), 16);
        eqD("i8 hexMode 小写 ff → -1", ValueFormat.parse("ff", T_I8, true), -1);
        nil("i8 hexMode 100 超位宽", ValueFormat.parse("100", T_I8, true));
        nil("i8 hexMode 1FF 超位宽", ValueFormat.parse("1FF", T_I8, true));

        /* i8 带 0x 前缀：无论 hexMode */
        eqD("i8 0xFF hexMode=false → -1", ValueFormat.parse("0xFF", T_I8, false), -1);
        eqD("i8 0X80 hexMode=false → -128", ValueFormat.parse("0X80", T_I8, false), -128);
        eqD("i8 0x7f hexMode=false → 127", ValueFormat.parse("0x7f", T_I8, false), 127);
        eqD("i8 0xFF hexMode=true → -1", ValueFormat.parse("0xFF", T_I8, true), -1);
        eqD("i8 带空白 0xFF", ValueFormat.parse("  0xFF  ", T_I8, false), -1);
        nil("i8 0x100 超位宽", ValueFormat.parse("0x100", T_I8, false));
        nil("i8 0x1FF 超位宽", ValueFormat.parse("0x1FF", T_I8, true));
        nil("i8 hexMode=false 的裸 FF 当十进制解析 → 非法", ValueFormat.parse("FF", T_I8, false));

        /* 十六进制带负号：数值取负，须在有符号范围内 */
        eqD("i8 -0x10 → -16", ValueFormat.parse("-0x10", T_I8, false), -16);
        eqD("i8 hexMode -80 → -128", ValueFormat.parse("-80", T_I8, true), -128);
        eqD("i8 hexMode -7F → -127", ValueFormat.parse("-7F", T_I8, true), -127);
        nil("i8 hexMode -FF 越界", ValueFormat.parse("-FF", T_I8, true));
        nil("i8 -0x81 越界", ValueFormat.parse("-0x81", T_I8, false));

        /* i16 */
        eqD("i16 十进制 32767", ValueFormat.parse("32767", T_I16, false), 32767);
        eqD("i16 十进制 -32768", ValueFormat.parse("-32768", T_I16, false), -32768);
        nil("i16 十进制 32768 越界", ValueFormat.parse("32768", T_I16, false));
        nil("i16 十进制 -32769 越界", ValueFormat.parse("-32769", T_I16, false));
        eqD("i16 0xFFFF → -1", ValueFormat.parse("0xFFFF", T_I16, false), -1);
        eqD("i16 0x8000 → -32768", ValueFormat.parse("0x8000", T_I16, false), -32768);
        eqD("i16 hexMode FFFF → -1", ValueFormat.parse("FFFF", T_I16, true), -1);
        eqD("i16 hexMode 7FFF → 32767", ValueFormat.parse("7FFF", T_I16, true), 32767);
        eqD("i16 -0x8000 → -32768", ValueFormat.parse("-0x8000", T_I16, false), -32768);
        nil("i16 0x10000 超位宽", ValueFormat.parse("0x10000", T_I16, false));
        nil("i16 hexMode 10000 超位宽", ValueFormat.parse("10000", T_I16, true));
        nil("i16 -0x8001 越界", ValueFormat.parse("-0x8001", T_I16, false));

        /* i32 */
        eqD("i32 十进制 max", ValueFormat.parse("2147483647", T_I32, false), 2147483647L);
        eqD("i32 十进制 min", ValueFormat.parse("-2147483648", T_I32, false), -2147483648L);
        nil("i32 十进制 2147483648 越界", ValueFormat.parse("2147483648", T_I32, false));
        nil("i32 十进制 -2147483649 越界", ValueFormat.parse("-2147483649", T_I32, false));
        eqD("i32 0xFFFFFFFF → -1", ValueFormat.parse("0xFFFFFFFF", T_I32, false), -1);
        eqD("i32 0x80000000 → min", ValueFormat.parse("0x80000000", T_I32, false), -2147483648L);
        eqD("i32 0x7FFFFFFF → max", ValueFormat.parse("0x7FFFFFFF", T_I32, false), 2147483647L);
        eqD("i32 hexMode FFFFFFFF → -1", ValueFormat.parse("FFFFFFFF", T_I32, true), -1);
        eqD("i32 hexMode C8 → 200", ValueFormat.parse("C8", T_I32, true), 200);
        eqD("i32 -0x80000000 → min", ValueFormat.parse("-0x80000000", T_I32, false), -2147483648L);
        nil("i32 0x100000000 超位宽", ValueFormat.parse("0x100000000", T_I32, false));
        nil("i32 hexMode 100000000 超位宽", ValueFormat.parse("100000000", T_I32, true));
        nil("i32 -0x80000001 越界", ValueFormat.parse("-0x80000001", T_I32, false));

        /* i64 */
        eqD("i64 十进制 max", ValueFormat.parse("9223372036854775807", T_I64, false), (double) Long.MAX_VALUE);
        eqD("i64 十进制 min", ValueFormat.parse("-9223372036854775808", T_I64, false), (double) Long.MIN_VALUE);
        nil("i64 十进制 9223372036854775808 越界", ValueFormat.parse("9223372036854775808", T_I64, false));
        nil("i64 十进制 -9223372036854775809 越界", ValueFormat.parse("-9223372036854775809", T_I64, false));
        eqD("i64 0xFFFFFFFFFFFFFFFF → -1", ValueFormat.parse("0xFFFFFFFFFFFFFFFF", T_I64, false), -1);
        eqD("i64 0x8000000000000000 → min", ValueFormat.parse("0x8000000000000000", T_I64, false), (double) Long.MIN_VALUE);
        eqD("i64 0x7FFFFFFFFFFFFFFF → max", ValueFormat.parse("0x7FFFFFFFFFFFFFFF", T_I64, false), (double) Long.MAX_VALUE);
        eqD("i64 hexMode FFFFFFFFFFFFFFFF → -1", ValueFormat.parse("FFFFFFFFFFFFFFFF", T_I64, true), -1);
        eqD("i64 -0x8000000000000000 → min", ValueFormat.parse("-0x8000000000000000", T_I64, false), (double) Long.MIN_VALUE);
        nil("i64 0x10000000000000000 超位宽", ValueFormat.parse("0x10000000000000000", T_I64, false));
        nil("i64 hexMode 10000000000000000 超位宽", ValueFormat.parse("10000000000000000", T_I64, true));
        nil("i64 -0x8000000000000001 越界", ValueFormat.parse("-0x8000000000000001", T_I64, false));
        nil("i64 超长十六进制串", ValueFormat.parse("0xFFFFFFFFFFFFFFFFFFFFFFFF", T_I64, false));
    }

    /* ---------------- 4. parse：浮点（hexMode 忽略 / 溢出 / NaN / 非法） ---------------- */

    private static void testParseFloats() {
        eqD("f32 0.1", ValueFormat.parse("0.1", T_F32, false), (double) 0.1f);
        eqD("f32 0.1 忽略 hexMode", ValueFormat.parse("0.1", T_F32, true), (double) 0.1f);
        eqD("f32 1.5", ValueFormat.parse("1.5", T_F32, false), 1.5);
        eqD("f32 -2.25", ValueFormat.parse("-2.25", T_F32, false), -2.25);
        eqD("f32 .5", ValueFormat.parse(".5", T_F32, false), 0.5);
        eqD("f32 5.", ValueFormat.parse("5.", T_F32, false), 5.0);
        eqD("f32 1e3", ValueFormat.parse("1e3", T_F32, false), 1000.0);
        eqD("f32 1E-3", ValueFormat.parse("1E-3", T_F32, false), (double) 1e-3f);
        eqD("f32 前后空白", ValueFormat.parse("   -0.5  ", T_F32, false), -0.5);
        eqD("f32 纯整数输入", ValueFormat.parse("7", T_F32, false), 7.0);
        eqD("f32 MAX", ValueFormat.parse("3.4028235E38", T_F32, false), (double) Float.MAX_VALUE);
        eqD("f32 -MAX", ValueFormat.parse("-3.4028235E38", T_F32, true), (double) -Float.MAX_VALUE);
        nil("f32 溢出 3.5e38", ValueFormat.parse("3.5e38", T_F32, false));
        nil("f32 溢出 -3.5e38", ValueFormat.parse("-3.5e38", T_F32, false));
        nil("f32 溢出 1e39", ValueFormat.parse("1e39", T_F32, false));
        nil("f32 NaN 字面量", ValueFormat.parse("NaN", T_F32, false));
        nil("f32 Infinity 字面量", ValueFormat.parse("Infinity", T_F32, false));
        nil("f32 -Infinity 字面量", ValueFormat.parse("-Infinity", T_F32, false));
        nil("f32 0x1（浮点不接受十六进制）", ValueFormat.parse("0x1", T_F32, false));
        nil("f32 0x1 hexMode=true 仍不接受", ValueFormat.parse("0x1", T_F32, true));
        nil("f32 0X1p3（Java 十六进制浮点写法）", ValueFormat.parse("0X1p3", T_F32, false));
        nil("f32 空串", ValueFormat.parse("", T_F32, false));
        nil("f32 只有空白", ValueFormat.parse("   ", T_F32, false));
        nil("f32 只有负号", ValueFormat.parse("-", T_F32, false));
        nil("f32 只有小数点", ValueFormat.parse(".", T_F32, false));
        nil("f32 1.2.3", ValueFormat.parse("1.2.3", T_F32, false));
        nil("f32 1e（指数残缺）", ValueFormat.parse("1e", T_F32, false));
        nil("f32 5d（Java 后缀）", ValueFormat.parse("5d", T_F32, false));
        nil("f32 5f（Java 后缀）", ValueFormat.parse("5f", T_F32, false));
        nil("f32 +1.5（不接受正号）", ValueFormat.parse("+1.5", T_F32, false));
        nil("f32 1,5", ValueFormat.parse("1,5", T_F32, false));
        nil("f32 abc", ValueFormat.parse("abc", T_F32, false));

        eqD("f64 0.1", ValueFormat.parse("0.1", T_F64, false), 0.1);
        eqD("f64 0.1 忽略 hexMode", ValueFormat.parse("0.1", T_F64, true), 0.1);
        eqD("f64 pi", ValueFormat.parse("3.141592653589793", T_F64, true), Math.PI);
        eqD("f64 -1.5e-3", ValueFormat.parse("-1.5e-3", T_F64, false), -0.0015);
        eqD("f64 1e308", ValueFormat.parse("1e308", T_F64, false), 1e308);
        eqD("f64 MAX", ValueFormat.parse("1.7976931348623157E308", T_F64, false), Double.MAX_VALUE);
        eqD("f64 -0.0", ValueFormat.parse("-0.0", T_F64, false), -0.0);
        nil("f64 溢出 1.8e308", ValueFormat.parse("1.8e308", T_F64, false));
        nil("f64 溢出 1e999", ValueFormat.parse("1e999", T_F64, false));
        nil("f64 NaN", ValueFormat.parse("NaN", T_F64, false));
        nil("f64 nan", ValueFormat.parse("nan", T_F64, false));
        nil("f64 Infinity", ValueFormat.parse("Infinity", T_F64, false));
        nil("f64 -Infinity", ValueFormat.parse("-Infinity", T_F64, false));
        nil("f64 inf", ValueFormat.parse("inf", T_F64, false));
        nil("f64 0xFF", ValueFormat.parse("0xFF", T_F64, false));
        nil("f64 空串", ValueFormat.parse("", T_F64, false));
        nil("f64 null", ValueFormat.parse(null, T_F64, false));

        check("f32 与 f64 精度确实不同",
                ValueFormat.parse("0.1", T_F32, false).doubleValue()
                        != ValueFormat.parse("0.1", T_F64, false).doubleValue());
        check("f32 的 0.1 就是 (double)0.1f",
                ValueFormat.parse("0.1", T_F32, false).doubleValue() == (double) 0.1f);
    }

    /* ---------------- 5. 非法输入（整数类） ---------------- */

    private static void testIllegalInts() {
        int[] intTypes = {T_I8, T_I16, T_I32, T_I64};
        String[] names = {"i8", "i16", "i32", "i64"};
        String[] bad = {"", "   ", "-", "0x", "0X", "-0x", "--1", "+5", "1.5", "-1.5",
                        "12 34", "0xG", "1_000", "xyz", "0x 10", "1,000", "0b101", "1e3"};
        for (int i = 0; i < intTypes.length; i++) {
            int t = intTypes[i];
            for (String b : bad) {
                for (boolean hex : new boolean[]{false, true}) {
                    /* "1e3" / "0b101" 在 hexMode=true 下是合法十六进制（0x1E3 / 0xB101），跳过 */
                    if (hex && (b.equals("1e3") || b.equals("0b101"))) continue;
                    nil(names[i] + " 非法输入 [" + b + "] hexMode=" + hex, ValueFormat.parse(b, t, hex));
                }
            }
            nil(names[i] + " null 输入", ValueFormat.parse(null, t, false));
        }
        nil("i8 非法 0x110", ValueFormat.parse("0x110", T_I8, false));
    }

    /* ---------------- 6. 往返：format → parse ---------------- */

    private static void testRoundTrips() {
        int[] types = {T_I8, T_I16, T_I32, T_I64};
        String[] names = {"i8", "i16", "i32", "i64"};
        long[][] vals = {
                {0, 1, -1, 127, -128, 42, -7},
                {0, 1, -1, 32767, -32768, 1234, -4321},
                {0, 1, -1, 2147483647L, -2147483648L, 100000, -100000},
                {0, 1, -1, Long.MAX_VALUE, Long.MIN_VALUE, 1234567890123L, -1234567890123L}
        };
        for (int i = 0; i < types.length; i++) {
            int t = types[i];
            int bits = new int[]{8, 16, 32, 64}[i];
            long mask = bits == 64 ? -1L : ((1L << bits) - 1L);
            for (long v : vals[i]) {
                for (boolean hex : new boolean[]{false, true}) {
                    String s = ValueFormat.format(v & mask, t, hex);
                    Double back = ValueFormat.parse(s, t, hex);
                    String label = names[i] + " 往返 " + v + " hexMode=" + hex + " via [" + s + "]";
                    if (back == null) {
                        check(label, false);
                    } else {
                        eqD(label, back, (double) v);
                        /* 再 format 一次必须回到同一个串 */
                        eq(label + " 再格式化", ValueFormat.format(v & mask, t, hex), s);
                    }
                }
            }
        }
        /* 十六进制往返特别用例：i8 的 -1 ↔ "0xFF" */
        eq("i8 -1 十六进制往返", ValueFormat.format(0xFFL, T_I8, true), "0xFF");
        eqD("i8 0xFF 往返", ValueFormat.parse(ValueFormat.format(0xFFL, T_I8, true), T_I8, true), -1);
        eqD("i32 0xFFFFFFFF 往返", ValueFormat.parse(ValueFormat.format(0xFFFFFFFFL, T_I32, true), T_I32, true), -1);
        eqD("i64 全 F 往返", ValueFormat.parse(ValueFormat.format(-1L, T_I64, true), T_I64, true), -1);
        /* hexMode=true 下十进制串会被当十六进制，这是规则本身：i32 "1F" = 31 */
        eqD("i32 hexMode 1F → 31", ValueFormat.parse("1F", T_I32, true), 31);
    }

    private static void testFloatRoundTrips() {
        float[] f32s = {0.0f, -0.0f, 1.5f, -2.25f, 0.1f, 0.2f, 3.4e38f, 1.4e-45f, 123.456f, -1.0e-10f};
        for (float v : f32s) {
            String s = ValueFormat.format(f32raw(v), T_F32, true);
            Double back = ValueFormat.parse(s, T_F32, true);
            boolean same = back != null
                    && Float.floatToRawIntBits(back.floatValue()) == Float.floatToRawIntBits(v);
            check("f32 位级往返 " + v + " via [" + s + "]", same);
        }
        double[] f64s = {0.0, -0.0, 1.5, -2.25, 0.1, 0.3, Math.PI, 1e-300, 1e300,
                         Double.MAX_VALUE, Double.MIN_VALUE, 123456789.125};
        for (double v : f64s) {
            String s = ValueFormat.format(f64raw(v), T_F64, false);
            Double back = ValueFormat.parse(s, T_F64, false);
            boolean same = back != null
                    && Double.doubleToRawLongBits(back.doubleValue()) == Double.doubleToRawLongBits(v);
            check("f64 位级往返 " + v + " via [" + s + "]", same);
        }
        /* 显示干净的三连：f32 0.1 → "0.1" → 0.1f → "0.1" */
        String s1 = ValueFormat.format(f32raw(0.1f), T_F32, false);
        Double p1 = ValueFormat.parse(s1, T_F32, false);
        eq("f32 0.1 显示串", "0.1", s1);
        eq("f32 0.1 再显示仍是 0.1", "0.1", ValueFormat.format(f32raw(p1.floatValue()), T_F32, false));
    }

    /* ---------------- 7. typeName / 未知类型 ---------------- */

    private static void testTypeNameAndUnknownType() {
        eq("typeName 0", "i8", ValueFormat.typeName(T_I8));
        eq("typeName 1", "i16", ValueFormat.typeName(T_I16));
        eq("typeName 2", "i32", ValueFormat.typeName(T_I32));
        eq("typeName 3", "i64", ValueFormat.typeName(T_I64));
        eq("typeName 4", "f32", ValueFormat.typeName(T_F32));
        eq("typeName 5", "f64", ValueFormat.typeName(T_F64));
        iae("typeName(6) 抛异常", () -> ValueFormat.typeName(6));
        iae("typeName(-1) 抛异常", () -> ValueFormat.typeName(-1));
        iae("typeName(100) 抛异常", () -> ValueFormat.typeName(100));
        iae("format 未知类型 6 抛异常", () -> ValueFormat.format(0L, 6, false));
        iae("format 未知类型 -1 抛异常", () -> ValueFormat.format(0L, -1, true));
        iae("parse 未知类型 6 抛异常", () -> ValueFormat.parse("1", 6, false));
        iae("parse 未知类型 -1 抛异常", () -> ValueFormat.parse("1", -1, true));
        iae("format 未知类型（非法 raw 也要先报类型）", () -> ValueFormat.format(Long.MIN_VALUE, 99, true));
    }

    /* ---------------- 8. 写入越界 4 模式（STRICT / CLAMP / TRUNCATE / AUTO_WIDEN）单测与属性测试 ---------------- */

    private static void checkWriteFail(String name, ValueFormat.WriteParseResult r, int expType) {
        boolean ok = r != null && !r.ok && !r.adjusted && !r.widened && r.actualType == expType;
        if (!ok) System.out.println("[FAIL] " + name + " 期望 ok=false,actualType=" + expType
                + " 实际 " + (r == null ? "null" : ("ok=" + r.ok + ",adj=" + r.adjusted
                + ",widened=" + r.widened + ",actualType=" + r.actualType)));
        check(name, ok);
    }

    private static void checkWriteInt(String name, ValueFormat.WriteParseResult r,
                                      long expVal, boolean expAdj, int expActualType, boolean expWidened) {
        boolean ok = r != null && r.ok && r.isInt && r.intVal == expVal && r.adjusted == expAdj
                && r.actualType == expActualType && r.widened == expWidened;
        if (!ok) {
            System.out.println("[FAIL] " + name + " 期望 ok=true,intVal=" + expVal + ",adj=" + expAdj
                    + ",type=" + expActualType + ",widened=" + expWidened
                    + " 实际 " + (r == null ? "null" : ("ok=" + r.ok + ",isInt=" + r.isInt
                    + ",intVal=" + r.intVal + ",adj=" + r.adjusted
                    + ",type=" + r.actualType + ",widened=" + r.widened)));
        }
        check(name, ok);
    }

    private static void checkWriteFloat(String name, ValueFormat.WriteParseResult r,
                                        double expVal, boolean expAdj, int expType) {
        boolean ok = r != null && r.ok && !r.isInt && r.actualType == expType && !r.widened
                && Double.compare(r.floatVal, expVal) == 0 && r.adjusted == expAdj;
        if (!ok) {
            System.out.println("[FAIL] " + name + " 期望 ok=true,floatVal=" + expVal + ",adj=" + expAdj
                    + ",type=" + expType
                    + " 实际 " + (r == null ? "null" : ("ok=" + r.ok + ",isInt=" + r.isInt
                    + ",floatVal=" + r.floatVal + ",adj=" + r.adjusted
                    + ",type=" + r.actualType + ",widened=" + r.widened)));
        }
        check(name, ok);
    }

    private static long refSignExtend(long u, int bits) {
        long m = bits == 64 ? -1L : ((1L << bits) - 1L);
        long v = u & m;
        if (bits == 64) return v;
        long signBit = 1L << (bits - 1);
        if ((v & signBit) != 0) v |= ~m;
        return v;
    }

    private static void testParseForWriteUnit() {
        final int STRICT = ValueFormat.OVERFLOW_STRICT;
        final int CLAMP = ValueFormat.OVERFLOW_CLAMP;
        final int TRUNC = ValueFormat.OVERFLOW_TRUNCATE;
        final int WIDEN = ValueFormat.OVERFLOW_AUTO_WIDEN;

        // 1) 非法输入在所有 4 模式下必须全部 ok=false
        String[] badAll = {null, "", "   ", "+", "+1", "+0x1", "+1.5", "-", "0x", "-0x", "NaN", "Infinity", "-Infinity", "abc", "1 2"};
        for (int t = T_I8; t <= T_F64; t++) {
            for (int mode : new int[]{STRICT, CLAMP, TRUNC, WIDEN, -1, 99}) {
                for (String b : badAll) {
                    for (boolean hex : new boolean[]{false, true}) {
                        for (boolean uns : new boolean[]{false, true}) {
                            if (hex && t <= T_I64 && "abc".equals(b)) continue; // 0xABC 在 hex 下合法
                            checkWriteFail("bad t=" + t + " m=" + mode + " [" + b + "]",
                                    ValueFormat.parseForWrite(b, t, hex, uns, mode), t);
                        }
                    }
                }
            }
            if (t <= T_I64) {
                for (int mode : new int[]{STRICT, CLAMP, TRUNC, WIDEN}) {
                    checkWriteFail("int rejects decimal t=" + t + " m=" + mode,
                            ValueFormat.parseForWrite("12.3", t, false, false, mode), t);
                }
            } else {
                for (int mode : new int[]{STRICT, CLAMP, TRUNC, WIDEN}) {
                    checkWriteFail("float rejects hex t=" + t + " m=" + mode,
                            ValueFormat.parseForWrite("0x10", t, true, false, mode), t);
                }
            }
        }

        // 2) 未知 overflowMode 按 STRICT 处理
        checkWriteFail("unknown mode -1 acts as STRICT",
                ValueFormat.parseForWrite("200", T_I8, false, false, -1), T_I8);
        checkWriteFail("unknown mode 42 acts as STRICT",
                ValueFormat.parseForWrite("200", T_I8, false, false, 42), T_I8);
        checkWriteInt("unknown mode accepts in-range",
                ValueFormat.parseForWrite("127", T_I8, false, false, 42), 127L, false, T_I8, false);

        // 3) i8 边界用例（有符号/无符号 × 十进制/十六进制 × 4 模式）
        checkWriteFail("i8 STRICT 128", ValueFormat.parseForWrite("128", T_I8, false, false, STRICT), T_I8);
        checkWriteInt("i8 CLAMP 128 -> 127", ValueFormat.parseForWrite("128", T_I8, false, false, CLAMP), 127L, true, T_I8, false);
        checkWriteInt("i8 CLAMP -999 -> -128", ValueFormat.parseForWrite("-999", T_I8, false, false, CLAMP), -128L, true, T_I8, false);
        checkWriteInt("i8 TRUNC 128 -> -128", ValueFormat.parseForWrite("128", T_I8, false, false, TRUNC), -128L, true, T_I8, false);
        checkWriteInt("i8 TRUNC 257 -> 1", ValueFormat.parseForWrite("257", T_I8, false, false, TRUNC), 1L, true, T_I8, false);
        checkWriteInt("i8 TRUNC -129 -> 127", ValueFormat.parseForWrite("-129", T_I8, false, false, TRUNC), 127L, true, T_I8, false);

        // AUTO_WIDEN: i8 -> i16 -> i32 -> i64 -> fail
        checkWriteInt("i8 WIDEN 127 stays i8", ValueFormat.parseForWrite("127", T_I8, false, false, WIDEN), 127L, false, T_I8, false);
        checkWriteInt("i8 WIDEN 128 -> i16", ValueFormat.parseForWrite("128", T_I8, false, false, WIDEN), 128L, true, T_I16, true);
        checkWriteInt("i8 WIDEN -129 -> i16", ValueFormat.parseForWrite("-129", T_I8, false, false, WIDEN), -129L, true, T_I16, true);
        checkWriteInt("i8 WIDEN 32768 -> i32", ValueFormat.parseForWrite("32768", T_I8, false, false, WIDEN), 32768L, true, T_I32, true);
        checkWriteInt("i8 WIDEN -32769 -> i32", ValueFormat.parseForWrite("-32769", T_I8, false, false, WIDEN), -32769L, true, T_I32, true);
        checkWriteInt("i8 WIDEN 2147483648 -> i64", ValueFormat.parseForWrite("2147483648", T_I8, false, false, WIDEN), 2147483648L, true, T_I64, true);
        checkWriteFail("i8 WIDEN 9223372036854775808 -> fail", ValueFormat.parseForWrite("9223372036854775808", T_I8, false, false, WIDEN), T_I8);
        checkWriteInt("i16 WIDEN 99999 -> i32", ValueFormat.parseForWrite("99999", T_I16, false, false, WIDEN), 99999L, true, T_I32, true);
        checkWriteInt("i32 WIDEN 5000000000 -> i64", ValueFormat.parseForWrite("5000000000", T_I32, false, false, WIDEN), 5000000000L, true, T_I64, true);
        checkWriteFail("i64 WIDEN overflow -> fail", ValueFormat.parseForWrite("999999999999999999999", T_I64, false, false, WIDEN), T_I64);

        // unsigned i8
        checkWriteFail("u8 STRICT -1", ValueFormat.parseForWrite("-1", T_I8, false, true, STRICT), T_I8);
        checkWriteFail("u8 STRICT 256", ValueFormat.parseForWrite("256", T_I8, false, true, STRICT), T_I8);
        checkWriteInt("u8 STRICT 255 -> -1", ValueFormat.parseForWrite("255", T_I8, false, true, STRICT), -1L, false, T_I8, false);
        checkWriteInt("u8 CLAMP -5 -> 0", ValueFormat.parseForWrite("-5", T_I8, false, true, CLAMP), 0L, true, T_I8, false);
        checkWriteInt("u8 CLAMP 999 -> 255(-1)", ValueFormat.parseForWrite("999", T_I8, false, true, CLAMP), -1L, true, T_I8, false);
        checkWriteInt("u8 TRUNC -1 -> 255(-1)", ValueFormat.parseForWrite("-1", T_I8, false, true, TRUNC), -1L, true, T_I8, false);
        checkWriteInt("u8 TRUNC 256 -> 0", ValueFormat.parseForWrite("256", T_I8, false, true, TRUNC), 0L, true, T_I8, false);
        checkWriteInt("u8 WIDEN 255 stays i8", ValueFormat.parseForWrite("255", T_I8, false, true, WIDEN), -1L, false, T_I8, false);
        checkWriteInt("u8 WIDEN 256 -> i16", ValueFormat.parseForWrite("256", T_I8, false, true, WIDEN), 256L, true, T_I16, true);
        checkWriteInt("u8 WIDEN 65535 -> i16(-1)", ValueFormat.parseForWrite("65535", T_I8, false, true, WIDEN), -1L, true, T_I16, true);
        checkWriteInt("u8 WIDEN 65536 -> i32", ValueFormat.parseForWrite("65536", T_I8, false, true, WIDEN), 65536L, true, T_I32, true);
        checkWriteInt("u8 WIDEN 4294967296 -> i64", ValueFormat.parseForWrite("4294967296", T_I8, false, true, WIDEN), 4294967296L, true, T_I64, true);
        checkWriteInt("u8 WIDEN 2^64-1 -> i64(-1)", ValueFormat.parseForWrite("18446744073709551615", T_I8, false, true, WIDEN), -1L, true, T_I64, true);
        checkWriteFail("u8 WIDEN 2^64 -> fail", ValueFormat.parseForWrite("18446744073709551616", T_I8, false, true, WIDEN), T_I8);
        checkWriteFail("u8 WIDEN -1 -> fail", ValueFormat.parseForWrite("-1", T_I8, false, true, WIDEN), T_I8);

        // hex signed vs unsigned
        checkWriteInt("i8 hex CLAMP 0xFF in-range", ValueFormat.parseForWrite("0xFF", T_I8, false, false, CLAMP), -1L, false, T_I8, false);
        checkWriteInt("i8 hex CLAMP 0x123 -> 0xFF(-1)", ValueFormat.parseForWrite("0x123", T_I8, false, false, CLAMP), -1L, true, T_I8, false);
        checkWriteInt("i8 hex TRUNC 0x123 -> 0x23", ValueFormat.parseForWrite("0x123", T_I8, false, false, TRUNC), 0x23L, true, T_I8, false);
        checkWriteInt("i8 hex WIDEN 0x123 -> i16", ValueFormat.parseForWrite("0x123", T_I8, false, false, WIDEN), 0x123L, true, T_I16, true);
        checkWriteInt("i8 neg hex CLAMP -0x80 in-range", ValueFormat.parseForWrite("-0x80", T_I8, false, false, CLAMP), -128L, false, T_I8, false);
        checkWriteInt("i8 neg hex CLAMP -0x90 -> -128", ValueFormat.parseForWrite("-0x90", T_I8, false, false, CLAMP), -128L, true, T_I8, false);
        checkWriteInt("i8 neg hex TRUNC -0x90 -> 0x70", ValueFormat.parseForWrite("-0x90", T_I8, false, false, TRUNC), 0x70L, true, T_I8, false);
        checkWriteInt("i8 neg hex WIDEN -0x90 -> i16", ValueFormat.parseForWrite("-0x90", T_I8, false, false, WIDEN), -0x90L, true, T_I16, true);

        // 4) 超大位数 BigInteger（i64 与 u64）
        String huge = "999999999999999999999999999999";
        String negHuge = "-" + huge;
        checkWriteFail("i64 STRICT huge", ValueFormat.parseForWrite(huge, T_I64, false, false, STRICT), T_I64);
        checkWriteInt("i64 CLAMP huge -> MAX", ValueFormat.parseForWrite(huge, T_I64, false, false, CLAMP), Long.MAX_VALUE, true, T_I64, false);
        checkWriteInt("i64 CLAMP -huge -> MIN", ValueFormat.parseForWrite(negHuge, T_I64, false, false, CLAMP), Long.MIN_VALUE, true, T_I64, false);
        checkWriteInt("u64 CLAMP huge -> -1(2^64-1)", ValueFormat.parseForWrite(huge, T_I64, false, true, CLAMP), -1L, true, T_I64, false);
        checkWriteInt("u64 CLAMP -huge -> 0", ValueFormat.parseForWrite(negHuge, T_I64, false, true, CLAMP), 0L, true, T_I64, false);
        checkWriteInt("i64 TRUNC 0x10000000000000005 -> 5",
                ValueFormat.parseForWrite("0x10000000000000005", T_I64, false, false, TRUNC), 5L, true, T_I64, false);
        checkWriteInt("u64 STRICT 2^64-1 -> -1",
                ValueFormat.parseForWrite("18446744073709551615", T_I64, false, true, STRICT), -1L, false, T_I64, false);
        checkWriteInt("u64 TRUNC 2^64 -> 0",
                ValueFormat.parseForWrite("18446744073709551616", T_I64, false, true, TRUNC), 0L, true, T_I64, false);

        // 5) 浮点溢出（f32 & f64，含 AUTO_WIDEN 不扩宽而安全钳制）
        checkWriteFail("f32 STRICT 1e40", ValueFormat.parseForWrite("1e40", T_F32, false, false, STRICT), T_F32);
        checkWriteFloat("f32 CLAMP 1e40 -> +MAX", ValueFormat.parseForWrite("1e40", T_F32, false, false, CLAMP), Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("f32 CLAMP -1e40 -> -MAX", ValueFormat.parseForWrite("-1e40", T_F32, false, false, CLAMP), -Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("f32 TRUNC 1e40 -> +MAX", ValueFormat.parseForWrite("1e40", T_F32, false, false, TRUNC), Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("f32 TRUNC -1e40 -> -MAX", ValueFormat.parseForWrite("-1e40", T_F32, false, false, TRUNC), -Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("f32 WIDEN 1e40 clamps (no widen)", ValueFormat.parseForWrite("1e40", T_F32, false, false, WIDEN), Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("f32 WIDEN -1e40 clamps (no widen)", ValueFormat.parseForWrite("-1e40", T_F32, false, false, WIDEN), -Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("f32 CLAMP 1.5 normal", ValueFormat.parseForWrite("1.5", T_F32, false, false, CLAMP), 1.5, false, T_F32);

        checkWriteFail("f64 STRICT 1e999", ValueFormat.parseForWrite("1e999", T_F64, false, false, STRICT), T_F64);
        checkWriteFloat("f64 CLAMP 1e999 -> +MAX", ValueFormat.parseForWrite("1e999", T_F64, false, false, CLAMP), Double.MAX_VALUE, true, T_F64);
        checkWriteFloat("f64 CLAMP -1e999 -> -MAX", ValueFormat.parseForWrite("-1e999", T_F64, false, false, CLAMP), -Double.MAX_VALUE, true, T_F64);
        checkWriteFloat("f64 TRUNC 1e999 -> +MAX", ValueFormat.parseForWrite("1e999", T_F64, false, false, TRUNC), Double.MAX_VALUE, true, T_F64);
        checkWriteFloat("f64 TRUNC -1e999 -> -MAX", ValueFormat.parseForWrite("-1e999", T_F64, false, false, TRUNC), -Double.MAX_VALUE, true, T_F64);
        checkWriteFloat("f64 WIDEN 1e999 -> +MAX", ValueFormat.parseForWrite("1e999", T_F64, false, false, WIDEN), Double.MAX_VALUE, true, T_F64);
    }

    private static void testStepForWriteUnit() {
        final int STRICT = ValueFormat.OVERFLOW_STRICT;
        final int CLAMP = ValueFormat.OVERFLOW_CLAMP;
        final int TRUNC = ValueFormat.OVERFLOW_TRUNCATE;
        final int WIDEN = ValueFormat.OVERFLOW_AUTO_WIDEN;

        // i8 signed: 127 + 1
        checkWriteFail("step i8 STRICT 127+1", ValueFormat.stepForWrite(127L, T_I8, 1L, null, false, STRICT), T_I8);
        checkWriteInt("step i8 CLAMP 127+1 -> 127", ValueFormat.stepForWrite(127L, T_I8, 1L, null, false, CLAMP), 127L, true, T_I8, false);
        checkWriteInt("step i8 TRUNC 127+1 -> -128", ValueFormat.stepForWrite(127L, T_I8, 1L, null, false, TRUNC), -128L, true, T_I8, false);
        checkWriteInt("step i8 WIDEN 127+1 -> i16 128", ValueFormat.stepForWrite(127L, T_I8, 1L, null, false, WIDEN), 128L, true, T_I16, true);
        checkWriteInt("step i8 WIDEN 127+100000 -> i32", ValueFormat.stepForWrite(127L, T_I8, 100000L, null, false, WIDEN), 100127L, true, T_I32, true);
        checkWriteInt("step i8 WIDEN 0+5000000000 -> i64", ValueFormat.stepForWrite(0L, T_I8, 5000000000L, null, false, WIDEN), 5000000000L, true, T_I64, true);

        // u8: 0 - 1, 255 + 1
        checkWriteFail("step u8 STRICT 0-1", ValueFormat.stepForWrite(0L, T_I8, -1L, null, true, STRICT), T_I8);
        checkWriteInt("step u8 CLAMP 0-1 -> 0", ValueFormat.stepForWrite(0L, T_I8, -1L, null, true, CLAMP), 0L, true, T_I8, false);
        checkWriteInt("step u8 TRUNC 0-1 -> 255(-1)", ValueFormat.stepForWrite(0L, T_I8, -1L, null, true, TRUNC), -1L, true, T_I8, false);
        checkWriteFail("step u8 WIDEN 0-1 -> fail", ValueFormat.stepForWrite(0L, T_I8, -1L, null, true, WIDEN), T_I8);
        checkWriteFail("step u8 STRICT 255+1", ValueFormat.stepForWrite(0xFFL, T_I8, 1L, null, true, STRICT), T_I8);
        checkWriteInt("step u8 CLAMP 255+1 -> 255(-1)", ValueFormat.stepForWrite(0xFFL, T_I8, 1L, null, true, CLAMP), -1L, true, T_I8, false);
        checkWriteInt("step u8 TRUNC 255+1 -> 0", ValueFormat.stepForWrite(0xFFL, T_I8, 1L, null, true, TRUNC), 0L, true, T_I8, false);
        checkWriteInt("step u8 WIDEN 255+1 -> i16 256", ValueFormat.stepForWrite(0xFFL, T_I8, 1L, null, true, WIDEN), 256L, true, T_I16, true);

        // u64: 2^64-1 + 1, 0 - 1
        checkWriteFail("step u64 STRICT (2^64-1)+1", ValueFormat.stepForWrite(-1L, T_I64, 1L, null, true, STRICT), T_I64);
        checkWriteInt("step u64 CLAMP (2^64-1)+1 -> -1", ValueFormat.stepForWrite(-1L, T_I64, 1L, null, true, CLAMP), -1L, true, T_I64, false);
        checkWriteInt("step u64 TRUNC (2^64-1)+1 -> 0", ValueFormat.stepForWrite(-1L, T_I64, 1L, null, true, TRUNC), 0L, true, T_I64, false);
        checkWriteFail("step u64 WIDEN (2^64-1)+1 -> fail", ValueFormat.stepForWrite(-1L, T_I64, 1L, null, true, WIDEN), T_I64);
        checkWriteInt("step u64 STRICT (2^63)+1", ValueFormat.stepForWrite(Long.MIN_VALUE, T_I64, 1L, null, true, STRICT), Long.MIN_VALUE + 1L, false, T_I64, false);

        // f32 & f64 step
        checkWriteFloat("step f32 0.1 + 0.2 -> 0.3f",
                ValueFormat.stepForWrite(f32raw(0.1f), T_F32, 0L, new BigDecimal("0.2"), false, STRICT), (double) 0.3f, false, T_F32);
        checkWriteFail("step f32 STRICT MAX + 1e38",
                ValueFormat.stepForWrite(f32raw(Float.MAX_VALUE), T_F32, 0L, new BigDecimal("1e38"), false, STRICT), T_F32);
        checkWriteFloat("step f32 CLAMP MAX + 1e38 -> MAX",
                ValueFormat.stepForWrite(f32raw(Float.MAX_VALUE), T_F32, 0L, new BigDecimal("1e38"), false, CLAMP), Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("step f32 TRUNC -MAX - 1e38 -> -MAX",
                ValueFormat.stepForWrite(f32raw(-Float.MAX_VALUE), T_F32, 0L, new BigDecimal("-1e38"), false, TRUNC), -Float.MAX_VALUE, true, T_F32);
        checkWriteFloat("step f32 WIDEN MAX + 1e38 clamps (no widen)",
                ValueFormat.stepForWrite(f32raw(Float.MAX_VALUE), T_F32, 0L, new BigDecimal("1e38"), false, WIDEN), Float.MAX_VALUE, true, T_F32);
        checkWriteFail("step f32 NaN rejected even in CLAMP",
                ValueFormat.stepForWrite(f32raw(Float.NaN), T_F32, 0L, BigDecimal.ONE, false, CLAMP), T_F32);
        checkWriteFail("step f32 +Inf rejected even in CLAMP",
                ValueFormat.stepForWrite(f32raw(Float.POSITIVE_INFINITY), T_F32, 0L, BigDecimal.ONE, false, CLAMP), T_F32);
        checkWriteFail("step f32 null delta rejected",
                ValueFormat.stepForWrite(f32raw(1.0f), T_F32, 0L, null, false, CLAMP), T_F32);

        checkWriteFail("step f64 STRICT MAX + 1e308",
                ValueFormat.stepForWrite(f64raw(Double.MAX_VALUE), T_F64, 0L, new BigDecimal("1e308"), false, STRICT), T_F64);
        checkWriteFloat("step f64 CLAMP MAX + 1e308 -> MAX",
                ValueFormat.stepForWrite(f64raw(Double.MAX_VALUE), T_F64, 0L, new BigDecimal("1e308"), false, CLAMP), Double.MAX_VALUE, true, T_F64);
        checkWriteFloat("step f64 TRUNC -MAX - 1e308 -> -MAX",
                ValueFormat.stepForWrite(f64raw(-Double.MAX_VALUE), T_F64, 0L, new BigDecimal("-1e308"), false, TRUNC), -Double.MAX_VALUE, true, T_F64);
        checkWriteFloat("step f64 WIDEN -MAX - 1e308 -> -MAX",
                ValueFormat.stepForWrite(f64raw(-Double.MAX_VALUE), T_F64, 0L, new BigDecimal("-1e308"), false, WIDEN), -Double.MAX_VALUE, true, T_F64);
        checkWriteFail("step f64 NaN rejected",
                ValueFormat.stepForWrite(f64raw(Double.NaN), T_F64, 0L, BigDecimal.ONE, false, TRUNC), T_F64);
        checkWriteFail("step f64 -Inf rejected",
                ValueFormat.stepForWrite(f64raw(Double.NEGATIVE_INFINITY), T_F64, 0L, BigDecimal.ONE, false, TRUNC), T_F64);
    }

    private static void testOverflowProperties() {
        Random rng = new Random(20261231L);
        int[] intTypes = {T_I8, T_I16, T_I32, T_I64};
        int[] bitWidths = {8, 16, 32, 64};

        // Property 1: random BigInteger inputs across all 4 int types × signed/unsigned × dec/hex × 4 modes
        for (int ti = 0; ti < intTypes.length; ti++) {
            int type = intTypes[ti];
            int bits = bitWidths[ti];
            BigInteger uMax = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
            BigInteger sMin = BigInteger.ONE.shiftLeft(bits - 1).negate();
            BigInteger sMax = BigInteger.ONE.shiftLeft(bits - 1).subtract(BigInteger.ONE);

            for (int i = 0; i < 60; i++) {
                int magBits = (i % 4 == 0) ? Math.max(1, bits - 1)
                        : ((i % 4 == 1) ? Math.min(63, bits + 4)
                        : ((i % 4 == 2) ? 64 : 96));
                BigInteger mag = new BigInteger(magBits, rng);
                boolean neg = rng.nextBoolean() && mag.signum() > 0;
                BigInteger bi = neg ? mag.negate() : mag;

                for (boolean hex : new boolean[]{false, true}) {
                    String literal = (neg ? "-" : "") + (hex ? (rng.nextBoolean() ? "0x" : "") + mag.toString(16) : mag.toString(10));
                    boolean hexFlag = hex && !literal.contains("0x");
                    for (boolean uns : new boolean[]{false, true}) {
                        BigInteger lo = uns ? BigInteger.ZERO : (!hex ? sMin : (neg ? sMin : BigInteger.ZERO));
                        BigInteger hi = uns ? uMax : (!hex ? sMax : (neg ? BigInteger.ZERO : uMax));
                        boolean inRange = bi.compareTo(lo) >= 0 && bi.compareTo(hi) <= 0;

                        ValueFormat.WriteParseResult rStrict = ValueFormat.parseForWrite(literal, type, hexFlag, uns, ValueFormat.OVERFLOW_STRICT);
                        ValueFormat.WriteParseResult rClamp = ValueFormat.parseForWrite(literal, type, hexFlag, uns, ValueFormat.OVERFLOW_CLAMP);
                        ValueFormat.WriteParseResult rTrunc = ValueFormat.parseForWrite(literal, type, hexFlag, uns, ValueFormat.OVERFLOW_TRUNCATE);
                        ValueFormat.WriteParseResult rWiden = ValueFormat.parseForWrite(literal, type, hexFlag, uns, ValueFormat.OVERFLOW_AUTO_WIDEN);

                        // STRICT matches legacy parseLong / parseUnsignedIntToSignedLong
                        Long legacy = uns
                                ? ValueFormat.parseUnsignedIntToSignedLong(literal, type, hexFlag)
                                : ValueFormat.parseLong(literal, type, hexFlag);
                        check("prop STRICT==legacy", rStrict.ok == (legacy != null) && !rStrict.widened && rStrict.actualType == type
                                && (!rStrict.ok || rStrict.intVal == legacy.longValue()));

                        // CLAMP always succeeds and clamps into [lo, hi]
                        BigInteger expClamped = bi.compareTo(lo) < 0 ? lo : (bi.compareTo(hi) > 0 ? hi : bi);
                        long expClampVal = refSignExtend(expClamped.longValue(), bits);
                        check("prop CLAMP", rClamp.ok && rClamp.isInt && !rClamp.widened && rClamp.actualType == type
                                && rClamp.intVal == expClampVal && rClamp.adjusted == !inRange);

                        // TRUNCATE always succeeds and preserves low `bits`
                        long expTruncVal = refSignExtend(bi.longValue(), bits);
                        check("prop TRUNC", rTrunc.ok && rTrunc.isInt && !rTrunc.widened && rTrunc.actualType == type
                                && rTrunc.intVal == expTruncVal && rTrunc.adjusted == !inRange);

                        // AUTO_WIDEN selects the narrowest integer type >= type that fits strictly, else fails
                        int expWidenType = -1;
                        long expWidenVal = 0L;
                        for (int cand = type; cand <= T_I64; cand++) {
                            Long cv = uns
                                    ? ValueFormat.parseUnsignedIntToSignedLong(literal, cand, hexFlag)
                                    : ValueFormat.parseLong(literal, cand, hexFlag);
                            if (cv != null) {
                                expWidenType = cand;
                                expWidenVal = cv.longValue();
                                break;
                            }
                        }
                        if (expWidenType < 0) {
                            check("prop WIDEN fail", !rWiden.ok && !rWiden.widened && rWiden.actualType == type);
                        } else {
                            boolean w = expWidenType != type;
                            check("prop WIDEN ok", rWiden.ok && rWiden.actualType == expWidenType
                                    && rWiden.widened == w && rWiden.adjusted == w && rWiden.intVal == expWidenVal);
                        }
                    }
                }
            }
        }

        // Property 2: stepForWrite integer oracle across all 4 modes + TRUNCATE wrap-around invertibility
        for (int ti = 0; ti < intTypes.length; ti++) {
            int type = intTypes[ti];
            int bits = bitWidths[ti];
            long m = bits == 64 ? -1L : ((1L << bits) - 1L);
            BigInteger uMax = BigInteger.ONE.shiftLeft(bits).subtract(BigInteger.ONE);
            BigInteger sMin = BigInteger.ONE.shiftLeft(bits - 1).negate();
            BigInteger sMax = BigInteger.ONE.shiftLeft(bits - 1).subtract(BigInteger.ONE);

            for (int i = 0; i < 60; i++) {
                long raw = rng.nextLong();
                long delta = (i % 4 == 0) ? (rng.nextInt(5) - 2)
                        : ((i % 4 == 1) ? (rng.nextInt(100000) - 50000) : rng.nextLong());
                for (boolean uns : new boolean[]{false, true}) {
                    BigInteger cur = uns
                            ? (bits < 64 ? BigInteger.valueOf(raw & m)
                                         : (raw >= 0 ? BigInteger.valueOf(raw) : BigInteger.valueOf(raw).add(BigInteger.ONE.shiftLeft(64))))
                            : BigInteger.valueOf(refSignExtend(raw, bits));
                    BigInteger next = cur.add(BigInteger.valueOf(delta));
                    BigInteger lo = uns ? BigInteger.ZERO : sMin;
                    BigInteger hi = uns ? uMax : sMax;
                    boolean inRange = next.compareTo(lo) >= 0 && next.compareTo(hi) <= 0;

                    ValueFormat.WriteParseResult rs = ValueFormat.stepForWrite(raw, type, delta, null, uns, ValueFormat.OVERFLOW_STRICT);
                    ValueFormat.WriteParseResult rc = ValueFormat.stepForWrite(raw, type, delta, null, uns, ValueFormat.OVERFLOW_CLAMP);
                    ValueFormat.WriteParseResult rt = ValueFormat.stepForWrite(raw, type, delta, null, uns, ValueFormat.OVERFLOW_TRUNCATE);
                    ValueFormat.WriteParseResult rw = ValueFormat.stepForWrite(raw, type, delta, null, uns, ValueFormat.OVERFLOW_AUTO_WIDEN);

                    check("prop step STRICT", rs.ok == inRange && !rs.widened && rs.actualType == type
                            && (!inRange || (!rs.adjusted && rs.intVal == refSignExtend(next.longValue(), bits))));
                    BigInteger expC = next.compareTo(lo) < 0 ? lo : (next.compareTo(hi) > 0 ? hi : next);
                    check("prop step CLAMP", rc.ok && !rc.widened && rc.actualType == type
                            && rc.adjusted == !inRange && rc.intVal == refSignExtend(expC.longValue(), bits));
                    check("prop step TRUNC", rt.ok && !rt.widened && rt.actualType == type
                            && rt.adjusted == !inRange && rt.intVal == refSignExtend(next.longValue(), bits));

                    int expW = -1;
                    int expWBits = 0;
                    for (int cand = type; cand <= T_I64; cand++) {
                        int cb = bitWidths[cand];
                        BigInteger cLo = uns ? BigInteger.ZERO : BigInteger.ONE.shiftLeft(cb - 1).negate();
                        BigInteger cHi = uns ? BigInteger.ONE.shiftLeft(cb).subtract(BigInteger.ONE)
                                             : BigInteger.ONE.shiftLeft(cb - 1).subtract(BigInteger.ONE);
                        if (next.compareTo(cLo) >= 0 && next.compareTo(cHi) <= 0) {
                            expW = cand;
                            expWBits = cb;
                            break;
                        }
                    }
                    if (expW < 0) {
                        check("prop step WIDEN fail", !rw.ok && !rw.widened && rw.actualType == type);
                    } else {
                        boolean w = expW != type;
                        check("prop step WIDEN ok", rw.ok && rw.actualType == expW
                                && rw.widened == w && rw.adjusted == w
                                && rw.intVal == refSignExtend(next.longValue(), expWBits));
                    }

                    // TRUNCATE invertibility: (raw + delta) - delta == raw (mod 2^bits) when delta != Long.MIN_VALUE
                    if (delta != Long.MIN_VALUE) {
                        ValueFormat.WriteParseResult back = ValueFormat.stepForWrite(rt.intVal, type, -delta, null, uns, ValueFormat.OVERFLOW_TRUNCATE);
                        check("prop step TRUNC invertible", back.ok && ((back.intVal & m) == (raw & m)));
                    }
                }
            }
        }
    }

    public static void main(String[] args) {
        check("exact decimal", ValueFormat.parseLong("9007199254740993", 3, false) == 9007199254740993L);
        check("exact hex", ValueFormat.parseLong("8000000000000001", 3, true) == Long.MIN_VALUE + 1);
        check("overflow", ValueFormat.parseLong("9223372036854775808", 3, false) == null);
        check("float rejected", ValueFormat.parseLong("1", 4, false) == null);
        testFormatInts();
        testFormatFloats();
        testParseInts();
        testParseFloats();
        testIllegalInts();
        testRoundTrips();
        testFloatRoundTrips();
        testTypeNameAndUnknownType();
        testParseForWriteUnit();
        testStepForWriteUnit();
        testOverflowProperties();

        System.out.println("ValueFormat 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
