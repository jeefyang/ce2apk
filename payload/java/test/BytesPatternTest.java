package com.ce2apk.core;

import java.util.Arrays;

/**
 * BytesPattern 主机自测（纯 Java，不碰 JNI）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `BytesPattern 自测：N 通过 / 0 失败`。
 */
public final class BytesPatternTest {
    private static int pass = 0;
    private static int fail = 0;

    private static final int WILD = 0;          /* mask 通配位 */
    private static final int FIXED = 0xFF;      /* mask 精确位（byte 0xFF，按 &0xFF 比较） */

    /* ---------------- 断言小工具 ---------------- */

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    private static void eq(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    private static void eqI(String name, int got, int exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    /** 非法输入：必须返回 null */
    private static void nil(String name, BytesPattern got) {
        boolean ok = got == null;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=null 实际=[" + got + "]");
        check(name, ok);
    }

    /** 逐字节校验 pat / mask 的十六进制期望串，"??" 表示通配 */
    private static void bytes(String name, BytesPattern p, String... hex) {
        if (p == null) {
            System.out.println("[FAIL] " + name + "  期望 " + Arrays.toString(hex) + " 实际=null");
            check(name, false);
            return;
        }
        if (p.pat.length != hex.length || p.mask.length != hex.length) {
            System.out.println("[FAIL] " + name + "  长度 期望=" + hex.length
                    + " 实际 pat=" + p.pat.length + " mask=" + p.mask.length);
            check(name, false);
            return;
        }
        for (int i = 0; i < hex.length; i++) {
            String h = hex[i];
            int patGot = p.pat[i] & 0xFF;
            int maskGot = p.mask[i] & 0xFF;
            if (h.equals("??")) {
                if (patGot != 0 || maskGot != WILD) {
                    System.out.println("[FAIL] " + name + "  [" + i + "] 期望通配 实际 pat=" + patGot
                            + " mask=" + maskGot);
                    check(name, false);
                    return;
                }
            } else {
                int expPat = Integer.parseInt(h, 16);
                if (patGot != expPat || maskGot != FIXED) {
                    System.out.println("[FAIL] " + name + "  [" + i + "] 期望 pat=" + expPat
                            + " mask=255 实际 pat=" + patGot + " mask=" + maskGot);
                    check(name, false);
                    return;
                }
            }
        }
        check(name, true);
    }

    /* ---------------- 1. 合法：单字节 / 多字节 ---------------- */

    private static void testValidBasics() {
        bytes("单字节 A1", BytesPattern.parse("A1"), "A1");
        bytes("单字节 00", BytesPattern.parse("00"), "00");
        bytes("单字节 FF", BytesPattern.parse("FF"), "FF");
        bytes("单字节 7f 小写", BytesPattern.parse("7f"), "7f");
        bytes("多字节 空格分隔", BytesPattern.parse("A1 FF 00 7F"), "A1", "FF", "00", "7F");
        bytes("多字节 前后空白", BytesPattern.parse("  A1 FF  "), "A1", "FF");
        bytes("多字节 混合分隔（空格/制表/换行/回车）",
                BytesPattern.parse("A1\tFF\n00\r\n7F"), "A1", "FF", "00", "7F");
        bytes("多字节 只有制表", BytesPattern.parse("DE\tAD\tBE\tEF"), "DE", "AD", "BE", "EF");
        bytes("多字节 只有换行", BytesPattern.parse("DE\nAD\nBE\nEF"), "DE", "AD", "BE", "EF");
        bytes("多字节 多个连续空白", BytesPattern.parse("A1   \t\t  FF"), "A1", "FF");
        bytes("多字节 数字字节 09 10 90", BytesPattern.parse("09 10 90"), "09", "10", "90");
    }

    /* ---------------- 2. 合法：大小写 / 连写 / 通配位置 ---------------- */

    private static void testValidWildcardAndCase() {
        bytes("通配在前 ?? FF", BytesPattern.parse("?? FF"), "??", "FF");
        bytes("通配在中 A1 ?? FF", BytesPattern.parse("A1 ?? FF"), "A1", "??", "FF");
        bytes("通配在后 FF ??", BytesPattern.parse("FF ??"), "FF", "??");
        bytes("通配只有单个 ??", BytesPattern.parse("??"), "??");
        bytes("通配全 ?? ?? ??", BytesPattern.parse("?? ?? ??"), "??", "??", "??");
        bytes("通配连写 ??FF", BytesPattern.parse("??FF"), "??", "FF");
        bytes("通配连写 A1??", BytesPattern.parse("A1??"), "A1", "??");
        bytes("通配连写 ????", BytesPattern.parse("????"), "??", "??");

        bytes("连写 A1FF", BytesPattern.parse("A1FF"), "A1", "FF");
        bytes("连写 A1FF00", BytesPattern.parse("A1FF00"), "A1", "FF", "00");
        bytes("连写小写 a1ff", BytesPattern.parse("a1ff"), "a1", "ff");
        bytes("连写 a1??ff", BytesPattern.parse("a1??ff"), "a1", "??", "ff");
        bytes("混合 A1 ??FF", BytesPattern.parse("A1 ??FF"), "A1", "??", "FF");
        bytes("混合 A1?? FF", BytesPattern.parse("A1?? FF"), "A1", "??", "FF");
        bytes("混合 ?? FF A1??00", BytesPattern.parse("?? FF A1??00"),
                "??", "FF", "A1", "??", "00");
        bytes("大小写混合 aB cD eF", BytesPattern.parse("aB cD eF"), "AB", "CD", "EF");
        bytes("通配大小写无关", BytesPattern.parse("dE ?? f0"), "DE", "??", "F0");
    }

    /* ---------------- 3. 非法输入 ---------------- */

    private static void testIllegal() {
        nil("空串", BytesPattern.parse(""));
        nil("null", BytesPattern.parse(null));
        nil("只有空格", BytesPattern.parse("   "));
        nil("只有制表换行", BytesPattern.parse("\t\n\r "));
        nil("单字符 A（奇数位）", BytesPattern.parse("A"));
        nil("三位 A1F（奇数位）", BytesPattern.parse("A1F"));
        nil("三位带空格 A1 F（奇数位）", BytesPattern.parse("A1 F"));
        nil("连写奇数位 A1FF0", BytesPattern.parse("A1FF0"));
        nil("非 hex G1", BytesPattern.parse("G1"));
        nil("非 hex Z0", BytesPattern.parse("Z0"));
        nil("非 hex 1G", BytesPattern.parse("1G"));
        nil("非 hex A1 AZ FF", BytesPattern.parse("A1 AZ FF"));
        nil("非 hex a1 zz ff", BytesPattern.parse("a1 zz ff"));
        nil("0x 前缀不接受", BytesPattern.parse("0xA1"));
        nil("负号 -1", BytesPattern.parse("-1"));
        nil("十进制三串 100", BytesPattern.parse("100"));
        nil("单问号 ?", BytesPattern.parse("?"));
        nil("单问号带 byte A1 ? FF", BytesPattern.parse("A1 ? FF"));
        nil("三个问号 ???", BytesPattern.parse("???"));
        nil("五个问号 ?????", BytesPattern.parse("?????"));
        nil("问号后接 hex ??A", BytesPattern.parse("??A"));
        nil("问号后接 hex ?A", BytesPattern.parse("?A"));
        nil("字节中间插问号 1??F", BytesPattern.parse("1??F"));
        nil("问号隔开 A1 ?? ? FF", BytesPattern.parse("A1 ?? ? FF"));
        nil("逗号分隔 A1,FF", BytesPattern.parse("A1,FF"));
        nil("冒号分隔 A1:FF", BytesPattern.parse("A1:FF"));
        nil("下划线 1_0", BytesPattern.parse("1_0"));
        nil("单字节 odd 09 1", BytesPattern.parse("09 1"));
    }

    /* ---------------- 4. 4096 字节边界 ---------------- */

    private static void testLengthLimit() {
        StringBuilder sb4096 = new StringBuilder();
        for (int i = 0; i < BytesPattern.MAX_BYTES; i++) {
            if (i > 0) sb4096.append(' ');
            sb4096.append("AB");
        }
        BytesPattern ok = BytesPattern.parse(sb4096.toString());
        check("4096 字节边界：parse 非 null", ok != null);
        if (ok != null) {
            eqI("4096 字节边界：长度", ok.pat.length, BytesPattern.MAX_BYTES);
            eqI("4096 字节边界：mask 长度", ok.mask.length, BytesPattern.MAX_BYTES);
            eqI("4096 字节边界：首字节", ok.pat[0] & 0xFF, 0xAB);
            eqI("4096 字节边界：末字节", ok.pat[BytesPattern.MAX_BYTES - 1] & 0xFF, 0xAB);
            eqI("4096 字节边界：末字节 mask", ok.mask[BytesPattern.MAX_BYTES - 1] & 0xFF, 0xFF);
        }

        BytesPattern over = BytesPattern.parse(sb4096.toString() + " AB");
        nil("4097 字节 → null", over);

        /* 连写（无分隔）同样受 4096 上限约束：8192 字符 = 4096 字节 ok，8194 字符 = 4097 字节 null */
        StringBuilder tight = new StringBuilder(BytesPattern.MAX_BYTES * 2);
        for (int i = 0; i < BytesPattern.MAX_BYTES * 2; i++) tight.append(i % 2 == 0 ? 'C' : 'D');
        BytesPattern tightOk = BytesPattern.parse(tight.toString());
        check("连写 4096 字节 ok", tightOk != null && tightOk.pat.length == BytesPattern.MAX_BYTES);
        nil("连写 4097 字节 → null", BytesPattern.parse(tight.toString() + "CD"));

        /* 通配也计入 4096 上限 */
        StringBuilder wilds = new StringBuilder();
        for (int i = 0; i < BytesPattern.MAX_BYTES; i++) wilds.append("??");
        BytesPattern w4096 = BytesPattern.parse(wilds.toString());
        check("4096 个 ?? ok", w4096 != null && w4096.pat.length == BytesPattern.MAX_BYTES);
        nil("4097 个 ?? → null", BytesPattern.parse(wilds.toString() + "??"));
    }

    /* ---------------- 5. format ---------------- */

    private static void testFormat() {
        eq("format 单字节", "A1", BytesPattern.parse("a1").format());
        eq("format 多字节大写", "A1 FF 00 7F", BytesPattern.parse("a1ff007f").format());
        eq("format 通配在前", "?? FF", BytesPattern.parse("??ff").format());
        eq("format 通配在中", "A1 ?? FF", BytesPattern.parse("A1 ?? FF").format());
        eq("format 通配在后", "A1 FF ??", BytesPattern.parse("A1 FF ??").format());
        eq("format 全通配", "?? ?? ??", BytesPattern.parse("??????").format());
        eq("format 低位补零", "00 0A 0F", BytesPattern.parse("00 0a 0f").format());
        eq("format 输入乱空白归一化", "DE AD BE EF", BytesPattern.parse("\tDE\n\nAD   BE\tEF\r").format());
        eq("toString 等价 format", BytesPattern.parse("a1??ff").format(), BytesPattern.parse("a1??ff").toString());
        eq("静态 format 等价", BytesPattern.parse("a1??ff").format(),
                BytesPattern.format(BytesPattern.parse("a1??ff").pat, BytesPattern.parse("a1??ff").mask));
    }

    /* ---------------- 6. format ↔ parse 往返 ---------------- */

    private static void testRoundTrip() {
        String[] inputs = {
                "A1", "00", "FF", "A1 FF 00 7F", "A1 ?? FF", "?? FF", "FF ??", "??",
                "?? ?? ?? ??", "a1??ff", "A1 ??FF", "01 02 03 04 05 06 07 08",
                "DE AD ?? EF", "?? ?? 12 34 ??", "0F 1E 2D 3C 4B 5A 69 78"
        };
        for (String in : inputs) {
            BytesPattern p = BytesPattern.parse(in);
            if (p == null) {
                check("往返 parse 失败 " + in, false);
                continue;
            }
            String f = p.format();
            BytesPattern back = BytesPattern.parse(f);
            boolean same = back != null
                    && Arrays.equals(p.pat, back.pat)
                    && Arrays.equals(p.mask, back.mask);
            if (!same) System.out.println("[FAIL] 往返 " + in + " → [" + f + "]");
            check("往返 " + in + " via [" + f + "]", same);
            if (back != null) eq("往返再格式化稳定 " + in, back.format(), f);
        }

        /* 手工构造一条长模式往返 */
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 32; i++) {
            if (i > 0) sb.append(' ');
            sb.append(i % 3 == 0 ? "??" : String.format("%02X", (i * 7) & 0xFF));
        }
        String in = sb.toString();
        BytesPattern p = BytesPattern.parse(in);
        eq("32 字节混合模式往返字符串", p == null ? null : p.format(), in);
    }

    /* ---------------- 7. hasFixedByte ---------------- */

    private static void testHasFixedByte() {
        BytesPattern allWild = BytesPattern.parse("?? ?? ??");
        check("全 ?? hasFixedByte=false", allWild != null && !allWild.hasFixedByte());
        check("单个 ?? hasFixedByte=false",
                BytesPattern.parse("??") != null && !BytesPattern.parse("??").hasFixedByte());
        check("连写 ???? hasFixedByte=false",
                BytesPattern.parse("????") != null && !BytesPattern.parse("????").hasFixedByte());

        BytesPattern one = BytesPattern.parse("?? 00 ??");
        check("含一个精确字节（值为 00）hasFixedByte=true", one != null && one.hasFixedByte());
        BytesPattern one2 = BytesPattern.parse("?? ?? FF");
        check("含一个精确字节（值为 FF）hasFixedByte=true", one2 != null && one2.hasFixedByte());
        BytesPattern allFixed = BytesPattern.parse("A1 B2 C3");
        check("全精确 hasFixedByte=true", allFixed != null && allFixed.hasFixedByte());
        check("单字节精确 hasFixedByte=true",
                BytesPattern.parse("00") != null && BytesPattern.parse("00").hasFixedByte());

        int[] ks = {WILD, FIXED, WILD};
        if (one != null) {
            for (int i = 0; i < ks.length; i++) {
                eqI("mask[" + i + "] 值", one.mask[i] & 0xFF, ks[i]);
            }
        }
    }

    /* ---------------- 8. 字段契约：mask 是 byte 0xFF / 0，pat 通配位为 0 ---------------- */

    private static void testFieldContract() {
        BytesPattern p = BytesPattern.parse("A1 ?? FF");
        check("parse 非 null", p != null);
        if (p != null) {
            eqI("pat.length == 3", p.pat.length, 3);
            eqI("mask.length == 3", p.mask.length, 3);
            eqI("pat[0] 无符号", p.pat[0] & 0xFF, 0xA1);
            eqI("mask[0] 是 0xFF", p.mask[0] & 0xFF, 0xFF);
            check("mask[0] == (byte)0xFF", p.mask[0] == (byte) 0xFF);
            eqI("pat[1] 通配位为 0", p.pat[1] & 0xFF, 0);
            eqI("mask[1] 通配位为 0", p.mask[1] & 0xFF, 0);
            eqI("pat[2] 0xFF", p.pat[2] & 0xFF, 0xFF);
            eqI("mask[2] 0xFF", p.mask[2] & 0xFF, 0xFF);
            eqI("length()", p.length(), 3);
        }
        BytesPattern big = BytesPattern.parse("80");
        check("0x80 解析成负 byte", big != null && big.pat[0] == (byte) 0x80 && big.mask[0] == (byte) 0xFF);
    }

    public static void main(String[] args) {
        testValidBasics();
        testValidWildcardAndCase();
        testIllegal();
        testLengthLimit();
        testFormat();
        testRoundTrip();
        testHasFixedByte();
        testFieldContract();

        System.out.println("BytesPattern 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
