package com.ce2apk.core;

/**
 * CwCheat 主机自测（纯 Java，不碰 JNI）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `CwCheat 自测：N 通过 / 0 失败`。
 */
public final class CwCheatTest {
    private static int pass = 0;
    private static int fail = 0;

    /* ---------------- 断言小工具 ---------------- */

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    private static void eqI(String name, int got, int exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    private static void eqL(String name, long got, long exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " (0x"
                + Long.toHexString(exp) + ") 实际=" + got + " (0x" + Long.toHexString(got) + ")");
        check(name, ok);
    }

    private static void nil(String name, Object got) {
        boolean ok = got == null;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=null 实际=" + got);
        check(name, ok);
    }

    private static String hex(long v) {
        return "0x" + Long.toHexString(v);
    }

    /** 单行解析成功并逐字段断言 */
    private static void code(String name, String line, int expType, long expAddr, long expVal) {
        CwCheat.Code c = CwCheat.parseLine(line);
        if (c == null) {
            System.out.println("[FAIL] " + name + "  解析失败 [" + line + "]");
            check(name, false);
            return;
        }
        eqI(name + ".codeType", c.codeType, expType);
        eqL(name + ".address(" + hex(expAddr) + ")", c.address, expAddr);
        eqL(name + ".value(" + hex(expVal) + ")", c.value, expVal);
    }

    /** 单行必须被跳过（parseLine → null，且 parse 整段 → null） */
    private static void bad(String name, String line) {
        nil(name + " parseLine → null [" + line + "]", CwCheat.parseLine(line));
        nil(name + " parse 整段 → null [" + line + "]", CwCheat.parse(line));
    }

    /* ---------------- 1. 三种 codeType：带 0x ---------------- */

    private static void testBasicTypes() {
        /* 0 = 8 位写 */
        code("8位 带0x", "0x00001000 0x000000FF", 0, 0x1000L, 0xFFL);
        /* 1 = 16 位写 */
        code("16位 带0x", "0x10001000 0x00001234", 1, 0x1000L, 0x1234L);
        /* 2 = 32 位写 */
        code("32位 带0x", "0x20001000 0xDEADBEEF", 2, 0x1000L, 0xDEADBEEFL);

        eqI("CT_8BIT == 0", CwCheat.CT_8BIT, 0);
        eqI("CT_16BIT == 1", CwCheat.CT_16BIT, 1);
        eqI("CT_32BIT == 2", CwCheat.CT_32BIT, 2);

        /* 上档 0X 前缀 */
        code("8位 0X 前缀", "0X00001000 0X000000FF", 0, 0x1000L, 0xFFL);
        code("16位 0X 前缀", "0X10001000 0X00001234", 1, 0x1000L, 0x1234L);
        code("32位 0X 前缀", "0X20001000 0XDEADBEEF", 2, 0x1000L, 0xDEADBEEFL);

        /* 0x 只加在第一个 token 上也行 */
        code("只有地址带 0x", "0x20001000 DEADBEEF", 2, 0x1000L, 0xDEADBEEFL);
        code("只有值带 0x", "20001000 0xDEADBEEF", 2, 0x1000L, 0xDEADBEEFL);

        /* 短 token（不补零）：类型位永远是 32 位地址的 bit28..31，短 token 不会影响它 */
        code("短 token 0 0", "0 0", 0, 0L, 0L);
        code("短 token 100 1", "100 1", 0, 0x100L, 1L);
        code("短 token 01000 FFFF", "01000 FFFF", 0, 0x1000L, 0xFFFFL);
        code("短 token 1000 FFFF（4 位 = 地址 0x1000，无类型位）", "1000 FFFF", 0, 0x1000L, 0xFFFFL);
        code("短 token 20000000 1", "20000000 1", 2, 0L, 1L);
        code("短 token f 1（0xF 只是地址低位 → 类型 0）", "f 1", 0, 0xFL, 1L);
        nil("短 token 30000000 1（类型 3）", CwCheat.parseLine("30000000 1"));

        /* 单行接口 parseLine 与 parse 一致 */
        CwCheat.Code[] one = CwCheat.parse("0x20001000 0xDEADBEEF");
        check("parse 单行非 null", one != null);
        if (one != null) {
            eqI("parse 单行 长度 1", one.length, 1);
            eqI("parse 单行 codeType", one[0].codeType, 2);
            eqL("parse 单行 address", one[0].address, 0x1000L);
            eqL("parse 单行 value", one[0].value, 0xDEADBEEFL);
        }
    }

    /* ---------------- 2. 不带 0x / 大小写 ---------------- */

    private static void testNoPrefixAndCase() {
        code("8位 无 0x", "00001000 000000FF", 0, 0x1000L, 0xFFL);
        code("16位 无 0x", "10001000 00001234", 1, 0x1000L, 0x1234L);
        code("32位 无 0x", "20001000 DEADBEEF", 2, 0x1000L, 0xDEADBEEFL);

        code("32位 全小写", "0x2000abcd 0xdeadbeef", 2, 0xabcdL, 0xdeadbeefL);
        code("16位 全小写", "0x1000abcd 0x0000beef", 1, 0xabcdL, 0xbeefL);
        code("8位 全小写", "0x0000abcd 0x000000ff", 0, 0xabcdL, 0xffL);
        code("16位 混写 8 位 token", "0x1AbCdEf0 0x00aBcD", 1, 0xabcdef0L, 0xabcdL);
        code("16位 无前缀 混写 8 位 token", "1AbCdEf0 00aBcD", 1, 0xabcdef0L, 0xabcdL);
        code("8位 无前缀 全小写", "0000abcd ff", 0, 0xabcdL, 0xffL);
        code("7 位 token 的第一个十六进制位不是类型位（类型位 = bit28..31）",
                "0x1AbCdEf 0x00aBcD", 0, 0x1abcdefL, 0xabcdL);
        code("7 位 token 无前缀", "1AbCdEf 00aBcD", 0, 0x1abcdefL, 0xabcdL);

        /* 大小写必须得到同样的结果 */
        CwCheat.Code a = CwCheat.parseLine("0x2AbCdEf0 0xDeAdBeEf");
        CwCheat.Code b = CwCheat.parseLine("0X2ABCDEF0 0XDEADBEEF");
        check("大小写结果一致", a != null && b != null
                && a.codeType == b.codeType && a.address == b.address && a.value == b.value);
        if (a != null) {
            eqI("混写 codeType", a.codeType, 2);
            eqL("混写 address", a.address, 0x0ABCDEF0L);
            eqL("混写 value", a.value, 0xDEADBEEFL);
        }
    }

    /* ---------------- 3. 多行 / 注释 / 额外 token ---------------- */

    private static final String MULTI =
            "; CWCheat 测试码\n"
            + "\n"
            + "0x20001000 0xDEADBEEF ; 金币 32 位\n"
            + "0x30001000 0x00000001 ; 类型 3 不认识，跳过\n"
            + "0x00001004 0x000000FF\n"
            + "   \n"
            + "垃圾行\n"
            + "0x10001008 0x00001234\n"
            + "0x00001000\n"
            + "0x40001000 0x00000001\n"
            + "0x2000100C 0x11111111\n"
            + "0x0000100D 0x00000000 ; 值 0 也是合法的\n"
            + "0x10001010 0xZZZZ ; 第二个 token 非法\n"
            + "\t0x20001014\t0x22222222\t; 前面是 Tab\n";

    private static void testMultiLine() {
        CwCheat.Code[] cs = CwCheat.parse(MULTI);
        check("多行能解析", cs != null);
        if (cs == null) return;
        eqI("多行 合法 6 条", cs.length, 6);
        eqI("多行[0] codeType", cs[0].codeType, 2);
        eqL("多行[0] address", cs[0].address, 0x1000L);
        eqL("多行[0] value", cs[0].value, 0xDEADBEEFL);
        eqI("多行[1] codeType", cs[1].codeType, 0);
        eqL("多行[1] address", cs[1].address, 0x1004L);
        eqL("多行[1] value", cs[1].value, 0xFFL);
        eqI("多行[2] codeType", cs[2].codeType, 1);
        eqL("多行[2] address", cs[2].address, 0x1008L);
        eqL("多行[2] value", cs[2].value, 0x1234L);
        eqI("多行[3] codeType", cs[3].codeType, 2);
        eqL("多行[3] address", cs[3].address, 0x100CL);
        eqL("多行[3] value", cs[3].value, 0x11111111L);
        eqI("多行[4] codeType", cs[4].codeType, 0);
        eqL("多行[4] address", cs[4].address, 0x100DL);
        eqL("多行[4] value 0", cs[4].value, 0L);
        eqI("多行[5] codeType", cs[5].codeType, 2);
        eqL("多行[5] address", cs[5].address, 0x1014L);
        eqL("多行[5] value", cs[5].value, 0x22222222L);

        /* CRLF 行尾 */
        CwCheat.Code[] crlf = CwCheat.parse(
                "0x00001000 0x000000FF\r\n0x10001004 0x0000ABCD\r\n");
        check("CRLF 多行能解析", crlf != null);
        if (crlf != null) {
            eqI("CRLF 条数 2", crlf.length, 2);
            eqI("CRLF[0] codeType", crlf[0].codeType, 0);
            eqL("CRLF[0] address", crlf[0].address, 0x1000L);
            eqI("CRLF[1] codeType", crlf[1].codeType, 1);
            eqL("CRLF[1] value", crlf[1].value, 0xABCDL);
        }

        /* 注释与额外 token */
        code("行尾 ; 注释", "0x20001000 0xDEADBEEF ; 32 位写金币", 2, 0x1000L, 0xDEADBEEFL);
        nil("行首 ; 后跟着码也算整行注释", CwCheat.parse("; 0x00001000 0x000000FF"));
        code("Tab 分隔", "0x00001000\t0x000000FF", 0, 0x1000L, 0xFFL);
        code("多个空格 / 前后空白", "   0x10001000    0x00001234   ", 1, 0x1000L, 0x1234L);
        code("第三个 token 起忽略（合法 token）",
                "0x20001000 0xDEADBEEF 0x00000001 0x00000002", 2, 0x1000L, 0xDEADBEEFL);
        code("第三个 token 起忽略（垃圾内容）",
                "0x20001000 0xDEADBEEF hello !!!", 2, 0x1000L, 0xDEADBEEFL);
        code("第二个 token 与注释紧贴", "0x20001000 0xDEADBEEF;注释", 2, 0x1000L, 0xDEADBEEFL);
    }

    /* ---------------- 4. 跳过非法行 ---------------- */

    private static void testSkipInvalid() {
        /* 不认识的类型 3..F */
        for (int t = 3; t <= 0xF; t++) {
            String line = "0x" + Integer.toHexString(t) + "0001000 0x00000001";
            nil("类型 " + t + " 不认识 → null [" + line + "]", CwCheat.parse(line));
        }
        bad("类型 D (0xD0001000)", "0xD0001000 0x00000001");
        bad("类型 F (0xF0001000)", "0xF0001000 0x00000001");
        bad("类型 E (0xE0001000)", "0xE0001000 0x00000001");
        bad("类型 7 (0x70001000)", "0x70001000 0x00000001");

        /* token 数量 / 内容非法 */
        bad("只有一个 token", "0x00001000");
        bad("只有空白和注释", "   ; nothing");
        bad("空行", "");
        bad("只有空白", "    \t  ");
        bad("纯垃圾", "hello world");
        bad("第二个 token 非十六进制", "0x00001000 0xZZZZZZZZ");
        bad("第一个 token 非十六进制", "0xZZZZZZZZ 0x00000001");
        bad("0x 后没有数字", "0x 0x00000001");
        bad("第二个 token 是裸 0x", "0x00001000 0x");
        bad("逗号分隔（token 带逗号）", "0x00001000, 0x00000001");
        bad("冒号分隔（单 token）", "0x00001000:0x00000001");
        bad("两个 token 粘一起", "0x000010000x00000001");
        bad("第二个 token 带符号 +1", "0x00001000 +1");
        bad("第二个 token 带符号 -1", "0x00001000 -1");
        bad("第二个 token 含下划线", "0x00001000 0x0000_0001");
        bad("第一个 token 超 16 位十六进制", "0x000000000000000000001 0x1");
        bad("第一个 token 含 G", "0xG0001000 0x1");

        /* 整段都是非法 / 空 → null */
        nil("null → null", CwCheat.parse(null));
        nil("空串 → null", CwCheat.parse(""));
        nil("只有换行 → null", CwCheat.parse("\n\n\r\n"));
        nil("只有注释 → null", CwCheat.parse("; a\n; b"));
        nil("只有非法行 → null", CwCheat.parse(
                "0x30001000 0x1\n0xD0001000 0x2\ngarbage\n0x00001000"));
    }

    /* ---------------- 5. 地址掩码 & 32 位截断 ---------------- */

    private static void testMasking() {
        /* 地址掩码 0x0FFFFFFF */
        code("地址 0x0FFFFFFF（8 位）", "0x0FFFFFFF 0x00000001", 0, 0x0FFFFFFFL, 1L);
        code("地址 0x1FFFFFFF（16 位）", "0x1FFFFFFF 0x00000001", 1, 0x0FFFFFFFL, 1L);
        code("地址 0x2FFFFFFF（32 位）", "0x2FFFFFFF 0x00000001", 2, 0x0FFFFFFFL, 1L);
        code("地址 0x21234567 → 0x01234567", "0x21234567 0x89ABCDEF", 2, 0x01234567L, 0x89ABCDEFL);
        code("地址 0x10000000 → 0（16 位）", "0x10000000 0x0000BEEF", 1, 0L, 0xBEEFL);
        code("地址 0x20000000 → 0（32 位）", "0x20000000 0x00000000", 2, 0L, 0L);
        code("掩码只作用于第一个 token，不影响第二个",
                "0x2FFFFFFF 0xFFFFFFFF", 2, 0x0FFFFFFFL, 0xFFFFFFFFL);

        /* 第一个 token 超过 32 位：按低 32 位取（& 0xFFFFFFFF），再取类型位 */
        code("第一个 token 高位截断（低 32 位 = 0x20001000）",
                "0x1000020001000 0x1", 2, 0x1000L, 1L);
        check("0x1FFFFFFFF 低 32 位是 0xFFFFFFFF → 类型 15 → 整行跳过",
                CwCheat.parse("0x1FFFFFFFF 0x1") == null);

        /* value 截断到 32 位 */
        code("value 9 位十六进制 → 截断到低 32 位",
                "0x20001000 0x123456789", 2, 0x1000L, 0x23456789L);
        code("value 16 位全 F → 0xFFFFFFFF",
                "0x20001000 0xFFFFFFFFFFFFFFFF", 2, 0x1000L, 0xFFFFFFFFL);
        code("value 17 位十六进制（前导零后 9 位有效）→ 0xDEADBEEF",
                "0x20001000 0x00000001DEADBEEF", 2, 0x1000L, 0xDEADBEEFL);
        code("value 0x100000000 → 0",
                "0x20001000 0x100000000", 2, 0x1000L, 0L);
        code("value 0xFFFFFFFF（最大值）保留",
                "0x00001000 0xFFFFFFFF", 0, 0x1000L, 0xFFFFFFFFL);
        code("value 0x80000000（最高位为 1，不当负数）",
                "0x10001000 0x80000000", 1, 0x1000L, 0x80000000L);
        check("value 永远非负且 <= 0xFFFFFFFF",
                CwCheat.parseLine("0x10001000 0xFFFFFFFFFFFFFFFF").value >= 0
                        && CwCheat.parseLine("0x10001000 0xFFFFFFFFFFFFFFFF").value <= 0xFFFFFFFFL);
    }

    /* ---------------- 6. relativeOffset ---------------- */

    private static void testRelativeOffset() {
        CwCheat.Code c = new CwCheat.Code(2, 0x1000L, 0xDEADBEEFL);
        eqL("base == 地址 → 0", CwCheat.relativeOffset(c, 0x1000L), 0L);
        eqL("base 比地址大 → 负偏移", CwCheat.relativeOffset(c, 0x2000L), -0x1000L);
        eqL("base = 0 → 地址本身", CwCheat.relativeOffset(c, 0L), 0x1000L);
        eqL("地址 0，base 0x1000 → -0x1000",
                CwCheat.relativeOffset(new CwCheat.Code(0, 0L, 0L), 0x1000L), -0x1000L);
        eqL("base = 0x0FFFFFFF",
                CwCheat.relativeOffset(c, 0x0FFFFFFFL), 0x1000L - 0x0FFFFFFFL);
        eqL("base = 0x80000000 → 负数",
                CwCheat.relativeOffset(c, 0x80000000L), 0x1000L - 0x80000000L);
        eqL("address = 0x0FFFFFFF，base = 0x10000000 → -1",
                CwCheat.relativeOffset(new CwCheat.Code(2, 0x0FFFFFFFL, 0L), 0x10000000L), -1L);
        eqL("address = 0x0FFFFFFF，base = 0 → 0x0FFFFFFF",
                CwCheat.relativeOffset(new CwCheat.Code(2, 0x0FFFFFFFL, 0L), 0L), 0x0FFFFFFFL);
        eqL("地址与 base 相差 1 → 1",
                CwCheat.relativeOffset(new CwCheat.Code(1, 0x1001L, 0L), 0x1000L), 1L);
        try {
            CwCheat.relativeOffset(c, Long.MIN_VALUE);
            throw new AssertionError("relativeOffset overflow");
        } catch (ArithmeticException expected) {
            check("relativeOffset overflow", true);
        }
        eqL("null code → 0", CwCheat.relativeOffset(null, 0x1000L), 0L);
        eqL("base 为负数 → 地址 - base",
                CwCheat.relativeOffset(c, -0x1000L), 0x2000L);

        /* 从解析结果算偏移（带类型位的地址已剥掉） */
        CwCheat.Code p = CwCheat.parseLine("0x20008000 0x00000001");
        check("解析结果非 null", p != null);
        if (p != null) {
            eqL("解析码 relativeOffset(base=0x8000) = 0",
                    CwCheat.relativeOffset(p, 0x8000L), 0L);
            eqL("解析码 relativeOffset(base=0x4000) = 0x4000",
                    CwCheat.relativeOffset(p, 0x4000L), 0x4000L);
            eqL("解析码 relativeOffset(base=0x10000) = -0x8000",
                    CwCheat.relativeOffset(p, 0x10000L), -0x8000L);
        }
    }

    /* ---------------- 7. byteWidth ---------------- */

    private static void testByteWidth() {
        eqI("byteWidth(0) = 1", CwCheat.byteWidth(0), 1);
        eqI("byteWidth(1) = 2", CwCheat.byteWidth(1), 2);
        eqI("byteWidth(2) = 4", CwCheat.byteWidth(2), 4);
        eqI("byteWidth(3) = 0", CwCheat.byteWidth(3), 0);
        eqI("byteWidth(4) = 0", CwCheat.byteWidth(4), 0);
        eqI("byteWidth(5) = 0", CwCheat.byteWidth(5), 0);
        eqI("byteWidth(6) = 0", CwCheat.byteWidth(6), 0);
        eqI("byteWidth(7) = 0", CwCheat.byteWidth(7), 0);
        eqI("byteWidth(0xD) = 0", CwCheat.byteWidth(0xD), 0);
        eqI("byteWidth(0xF) = 0", CwCheat.byteWidth(0xF), 0);
        eqI("byteWidth(-1) = 0", CwCheat.byteWidth(-1), 0);
        eqI("byteWidth(16) = 0", CwCheat.byteWidth(16), 0);
        eqI("byteWidth(100) = 0", CwCheat.byteWidth(100), 0);

        /* 与解析结果交叉验证 */
        CwCheat.Code c0 = CwCheat.parseLine("0x00001000 0x000000FF");
        CwCheat.Code c1 = CwCheat.parseLine("0x10001000 0x00001234");
        CwCheat.Code c2 = CwCheat.parseLine("0x20001000 0xDEADBEEF");
        check("byteWidth 交叉：三条都解析成功", c0 != null && c1 != null && c2 != null);
        if (c0 != null && c1 != null && c2 != null) {
            eqI("8 位码 byteWidth(codeType) = 1", CwCheat.byteWidth(c0.codeType), 1);
            eqI("16 位码 byteWidth(codeType) = 2", CwCheat.byteWidth(c1.codeType), 2);
            eqI("32 位码 byteWidth(codeType) = 4", CwCheat.byteWidth(c2.codeType), 4);
            eqI("不认识的类型 3 byteWidth = 0", CwCheat.byteWidth(3), 0);
        }
    }

    public static void main(String[] args) {
        testBasicTypes();
        testNoPrefixAndCase();
        testMultiLine();
        testSkipInvalid();
        testMasking();
        testRelativeOffset();
        testByteWidth();

        System.out.println("CwCheat 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
