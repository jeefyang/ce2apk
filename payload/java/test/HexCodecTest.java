package com.ce2apk.core;

import java.util.Arrays;

/**
 * HexCodec 主机自测（纯 Java，不碰 JNI）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `HexCodec 自测：N 通过 / 0 失败`。
 */
public final class HexCodecTest {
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

    /** 字符串相等断言（null 安全） */
    private static void eq(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    /** 字节数组相等断言 */
    private static void eqBytes(String name, byte[] got, byte[] exp) {
        boolean ok = exp == null ? got == null : (got != null && Arrays.equals(got, exp));
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + desc(exp) + " 实际=" + desc(got));
        check(name, ok);
    }

    /** 必须返回 null */
    private static void nil(String name, Object got) {
        boolean ok = got == null;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=null 实际=" + got);
        check(name, ok);
    }

    /** 必须抛 IllegalArgumentException */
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

    private static String desc(byte[] b) {
        if (b == null) return "null";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < b.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(HexCodec.hexByte(b[i]));
        }
        return sb.append(']').toString();
    }

    private static boolean isUpperHex16(String s) {
        if (s == null || s.length() != 18 || !s.startsWith("0x")) return false;
        for (int i = 2; i < 18; i++) {
            char c = s.charAt(i);
            boolean digit = c >= '0' && c <= '9';
            boolean upper = c >= 'A' && c <= 'F';
            if (!digit && !upper) return false;
        }
        return true;
    }

    /* ---------------- 1. formatAddr ---------------- */

    private static void testFormatAddr() {
        eq("formatAddr 0", "0x0000000000000000", HexCodec.formatAddr(0L));
        eq("formatAddr 1", "0x0000000000000001", HexCodec.formatAddr(1L));
        eq("formatAddr 0xFFFFFFFFL", "0x00000000FFFFFFFF", HexCodec.formatAddr(0xFFFFFFFFL));
        eq("formatAddr 0x56CB34C0L", "0x0000000056CB34C0", HexCodec.formatAddr(0x56CB34C0L));
        eq("formatAddr 0xDEADBEEFL", "0x00000000DEADBEEF", HexCodec.formatAddr(0xDEADBEEFL));
        eq("formatAddr Long.MAX_VALUE", "0x7FFFFFFFFFFFFFFF", HexCodec.formatAddr(Long.MAX_VALUE));
        /* 最高位为 1 的地址：按 16 位无符号输出，不出现负号、不丢高位 */
        eq("formatAddr Long.MIN_VALUE", "0x8000000000000000", HexCodec.formatAddr(Long.MIN_VALUE));
        eq("formatAddr -1L", "0xFFFFFFFFFFFFFFFF", HexCodec.formatAddr(-1L));
        eq("formatAddr -2L", "0xFFFFFFFFFFFFFFFE", HexCodec.formatAddr(-2L));
        eq("formatAddr 0xFFFFFFFFFFL(40 位地址)", "0x000000FFFFFFFFFF", HexCodec.formatAddr(0xFFFFFFFFFFL));
        eq("formatAddr 0x8000000000000001L", "0x8000000000000001",
                HexCodec.formatAddr(0x8000000000000001L));

        long[] all = {0L, 1L, 0x0AL, 0x100L, 0xFFFFFFFFL, 0x123456789ABCL,
                Long.MAX_VALUE, Long.MIN_VALUE, -1L, -123456789L};
        for (long v : all) {
            String s = HexCodec.formatAddr(v);
            check("formatAddr 形状(0x + 16 位大写 hex) " + v + " → " + s, isUpperHex16(s));
        }
    }

    /* ---------------- 2. hexByte ---------------- */

    private static void testHexByte() {
        eq("hexByte 0", "00", HexCodec.hexByte(0));
        eq("hexByte 0x0B", "0B", HexCodec.hexByte(0x0B));
        eq("hexByte 0x1FF", "FF", HexCodec.hexByte(0x1FF));
        eq("hexByte -1", "FF", HexCodec.hexByte(-1));
        eq("hexByte 0x80", "80", HexCodec.hexByte(0x80));
        eq("hexByte -128", "80", HexCodec.hexByte(-128));
        eq("hexByte 0x7E", "7E", HexCodec.hexByte(0x7E));
        eq("hexByte 255", "FF", HexCodec.hexByte(255));
        eq("hexByte 256", "00", HexCodec.hexByte(256));
        eq("hexByte 0xAB", "AB", HexCodec.hexByte(0xAB));
        eq("hexByte Integer.MIN_VALUE", "00", HexCodec.hexByte(Integer.MIN_VALUE));

        /* 0..255 每个值都是两位大写 hex，且与低 8 位一致 */
        boolean allOk = true;
        for (int i = 0; i < 256; i++) {
            String s = HexCodec.hexByte(i);
            if (s.length() != 2 || !s.equals(HexCodec.hexByte(i | 0xABCDEF00))) {
                allOk = false;
                System.out.println("[FAIL] hexByte 覆盖 0..255 于 " + i + " → " + s);
            }
        }
        check("hexByte 0..255 全量两位且只看低 8 位", allOk);
    }

    /* ---------------- 3. toHex ---------------- */

    private static void testToHex() {
        eq("toHex 空数组 len 0", "", HexCodec.toHex(new byte[0], 0, 0));
        eq("toHex len 0（off 在末尾）", "", HexCodec.toHex(new byte[]{1, 2, 3}, 3, 0));
        eq("toHex len -1", "", HexCodec.toHex(new byte[]{1, 2, 3}, 0, -1));
        eq("toHex len -5 且 off 越界也返回空", "", HexCodec.toHex(new byte[]{1, 2, 3}, 99, -5));

        byte[] data = {(byte) 0xA1, (byte) 0xB2, (byte) 0xFF, 0x00, 0x0B, 0x7F, (byte) 0x80, 0x20};
        eq("toHex 3 字节", "A1 B2 FF", HexCodec.toHex(data, 0, 3));
        eq("toHex len 1", "A1", HexCodec.toHex(data, 0, 1));
        eq("toHex len 8", "A1 B2 FF 00 0B 7F 80 20", HexCodec.toHex(data, 0, 8));
        eq("toHex 子区间 off=1 len=2", "B2 FF", HexCodec.toHex(data, 1, 2));
        eq("toHex 子区间 off=4 len=3", "0B 7F 80", HexCodec.toHex(data, 4, 3));
        eq("toHex 单字节 0x0B 补零", "0B", HexCodec.toHex(new byte[]{0x0B}, 0, 1));
        eq("toHex 单字节 0x05", "05", HexCodec.toHex(new byte[]{0x05}, 0, 1));

        byte[] sixteen = new byte[16];
        for (int i = 0; i < 16; i++) sixteen[i] = (byte) i;
        eq("toHex len 16",
                "00 01 02 03 04 05 06 07 08 09 0A 0B 0C 0D 0E 0F",
                HexCodec.toHex(sixteen, 0, 16));

        /* 越界 → IllegalArgumentException */
        iae("toHex null 且 len>0 抛 IAE", () -> HexCodec.toHex(null, 0, 1));
        iae("toHex off<0 抛 IAE", () -> HexCodec.toHex(data, -1, 1));
        iae("toHex off>length 抛 IAE", () -> HexCodec.toHex(data, 9, 1));
        iae("toHex off+len 越界抛 IAE", () -> HexCodec.toHex(data, 6, 3));
        iae("toHex 空数组 len=1 抛 IAE", () -> HexCodec.toHex(new byte[0], 0, 1));
        iae("toHex off=Integer.MAX_VALUE len=1 不溢出且抛 IAE",
                () -> HexCodec.toHex(data, Integer.MAX_VALUE, 1));
        eq("toHex data=null 且 len<=0 返回空", "", HexCodec.toHex(null, 0, 0));
    }

    /* ---------------- 4. ascii ---------------- */

    private static void testAscii() {
        eq("ascii 空数组 len 0", "", HexCodec.ascii(new byte[0], 0, 0));
        eq("ascii len -1", "", HexCodec.ascii(new byte[]{0x41}, 0, -1));
        eq("ascii len 0 且 off 越界", "", HexCodec.ascii(new byte[]{0x41}, 50, 0));

        /* 边界：0x1F / 0x20 / 0x7E / 0x7F / 0x80 / 0xFF */
        byte[] edge = {0x1F, 0x20, 0x41, 0x7E, 0x7F, (byte) 0x80, (byte) 0xFF, 0x00};
        eq("ascii 边界字节", ". A~....", HexCodec.ascii(edge, 0, 8));
        eq("ascii len 1 0x20", " ", HexCodec.ascii(new byte[]{0x20}, 0, 1));
        eq("ascii len 1 0x1F", ".", HexCodec.ascii(new byte[]{0x1F}, 0, 1));
        eq("ascii len 1 0x7E", "~", HexCodec.ascii(new byte[]{0x7E}, 0, 1));
        eq("ascii len 1 0x7F", ".", HexCodec.ascii(new byte[]{0x7F}, 0, 1));
        eq("ascii len 1 0x80", ".", HexCodec.ascii(new byte[]{(byte) 0x80}, 0, 1));

        byte[] text = "Hello, CE!".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        eq("ascii 8 字节子串", "Hello, C", HexCodec.ascii(text, 0, 8));
        eq("ascii 全长", "Hello, CE!", HexCodec.ascii(text, 0, text.length));
        eq("ascii 子区间 off=7 len=3", "CE!", HexCodec.ascii(text, 7, 3));

        byte[] sixteen = new byte[16];
        for (int i = 0; i < 16; i++) sixteen[i] = (byte) ('A' + i);
        eq("ascii len 16", "ABCDEFGHIJKLMNOP", HexCodec.ascii(sixteen, 0, 16));

        byte[] mix = {0x00, 0x41, (byte) 0xFE, 0x7E, 0x0A, 0x20};
        /* 0x00→'.', 0x41→'A', 0xFE→'.', 0x7E→'~', 0x0A→'.', 0x20→' ' */
        eq("ascii 混合", ".A.~. ", HexCodec.ascii(mix, 0, 6));
        eq("ascii 混合子区间 off=1 len=2", "A.", HexCodec.ascii(mix, 1, 2));

        iae("ascii null 且 len>0 抛 IAE", () -> HexCodec.ascii(null, 0, 1));
        iae("ascii off<0 抛 IAE", () -> HexCodec.ascii(mix, -1, 2));
        iae("ascii off>length 抛 IAE", () -> HexCodec.ascii(mix, 7, 1));
        iae("ascii off+len 越界抛 IAE", () -> HexCodec.ascii(mix, 4, 3));
        iae("ascii 空数组 len=1 抛 IAE", () -> HexCodec.ascii(new byte[0], 0, 1));
        eq("ascii data=null 且 len<=0 返回空", "", HexCodec.ascii(null, 0, 0));
    }

    /* ---------------- 5. parseHex ---------------- */

    private static void testParseHexValid() {
        byte[] a1b2 = {(byte) 0xA1, (byte) 0xB2};
        eqBytes("parseHex \"a1 b2\"", HexCodec.parseHex("a1 b2"), a1b2);
        eqBytes("parseHex \"A1B2\"", HexCodec.parseHex("A1B2"), a1b2);
        eqBytes("parseHex \"a1  B2\"", HexCodec.parseHex("a1  B2"), a1b2);
        eqBytes("parseHex \"A1\\nB2\"", HexCodec.parseHex("A1\nB2"), a1b2);
        eqBytes("parseHex \"\\t a1\\r\\n b2 \\t\"", HexCodec.parseHex("\t a1\r\n b2 \t"), a1b2);
        eqBytes("parseHex \"  A1 B2  \"", HexCodec.parseHex("  A1 B2  "), a1b2);
        eqBytes("parseHex \"a1B2\" 混合大小写", HexCodec.parseHex("a1B2"), a1b2);
        eqBytes("parseHex \"A1B2FF\"", HexCodec.parseHex("A1B2FF"),
                new byte[]{(byte) 0xA1, (byte) 0xB2, (byte) 0xFF});
        eqBytes("parseHex \"a1 b2 ff\"", HexCodec.parseHex("a1 b2 ff"),
                new byte[]{(byte) 0xA1, (byte) 0xB2, (byte) 0xFF});
        eqBytes("parseHex \"00\"", HexCodec.parseHex("00"), new byte[]{0x00});
        eqBytes("parseHex \"FF\"", HexCodec.parseHex("FF"), new byte[]{(byte) 0xFF});
        eqBytes("parseHex \"0a\"", HexCodec.parseHex("0a"), new byte[]{0x0A});
        eqBytes("parseHex \"fF\"", HexCodec.parseHex("fF"), new byte[]{(byte) 0xFF});
        eqBytes("parseHex \"09\"", HexCodec.parseHex("09"), new byte[]{0x09});
        eqBytes("parseHex 连写 16 字节",
                HexCodec.parseHex("000102030405060708090A0B0C0D0E0F"),
                new byte[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15});
        eqBytes("parseHex 空格分隔 8 字节",
                HexCodec.parseHex("00 01 7F 80 FE FF 0A 0B"),
                new byte[]{0, 1, 0x7F, (byte) 0x80, (byte) 0xFE, (byte) 0xFF, 0x0A, 0x0B});
        eqBytes("parseHex 分隔符混排", HexCodec.parseHex(" a1\tb2\nc3\r\n FF "),
                new byte[]{(byte) 0xA1, (byte) 0xB2, (byte) 0xC3, (byte) 0xFF});
    }

    private static void testParseHexInvalid() {
        nil("parseHex null", HexCodec.parseHex(null));
        nil("parseHex 空串", HexCodec.parseHex(""));
        nil("parseHex 只有空格", HexCodec.parseHex("   "));
        nil("parseHex 只有 tab/换行", HexCodec.parseHex("\t\n\r "));
        nil("parseHex 奇数位 \"a\"", HexCodec.parseHex("a"));
        nil("parseHex 奇数位 \"a1b\"", HexCodec.parseHex("a1b"));
        nil("parseHex 奇数位 \"a1 b\"", HexCodec.parseHex("a1 b"));
        nil("parseHex 奇数位 \"A1B2F\"", HexCodec.parseHex("A1B2F"));
        nil("parseHex \"??\"", HexCodec.parseHex("??"));
        nil("parseHex \"?\"", HexCodec.parseHex("?"));
        nil("parseHex \"a1 ? b2\"", HexCodec.parseHex("a1 ? b2"));
        nil("parseHex \"?? ??\"", HexCodec.parseHex("?? ??"));
        nil("parseHex 非 hex 字母 \"zz\"", HexCodec.parseHex("zz"));
        nil("parseHex \"GG\"", HexCodec.parseHex("GG"));
        nil("parseHex \"a1-b2\"", HexCodec.parseHex("a1-b2"));
        nil("parseHex \"0x12\"（带前缀不接受）", HexCodec.parseHex("0x12"));
        nil("parseHex \"0X12\"", HexCodec.parseHex("0X12"));
        nil("parseHex 中文", HexCodec.parseHex("中文"));
        nil("parseHex 中文夹 hex", HexCodec.parseHex("a1中b2"));
        nil("parseHex 全角空格", HexCodec.parseHex("a1\u3000b2"));
        nil("parseHex 全角数字", HexCodec.parseHex("a1Ａb2"));
        nil("parseHex 逗号分隔", HexCodec.parseHex("a1,b2"));
        nil("parseHex 冒号分隔", HexCodec.parseHex("a1:b2"));
    }

    private static void testParseHexLimit() {
        /* 正好 65536 字节 = 131072 个 hex 字符：合法 */
        char[] maxChars = new char[65536 * 2];
        Arrays.fill(maxChars, '0');
        for (int i = 1; i < maxChars.length; i += 2) maxChars[i] = 'A';
        byte[] max = HexCodec.parseHex(new String(maxChars));
        check("parseHex 65536 字节（边界内）非 null", max != null);
        check("parseHex 65536 字节长度正确", max != null && max.length == 65536);
        /* 全为 "0A" 对 → 每字节都是 0x0A */
        check("parseHex 65536 字节内容正确", max != null && max[0] == (byte) 0x0A
                && max[65535] == (byte) 0x0A);

        /* 65537 字节 → null */
        char[] over = new char[65537 * 2];
        Arrays.fill(over, '0');
        nil("parseHex 65537 字节超限 → null", HexCodec.parseHex(new String(over)));

        /* 带空格但总字节数超限 → null */
        StringBuilder sp = new StringBuilder(65537 * 3);
        for (int i = 0; i < 65537; i++) {
            if (i > 0) sp.append(' ');
            sp.append("00");
        }
        nil("parseHex 65537 字节带空格超限 → null", HexCodec.parseHex(sp.toString()));

        /* 带空格但正好 65536 字节 → 合法 */
        StringBuilder spOk = new StringBuilder(65536 * 3);
        for (int i = 0; i < 65536; i++) {
            if (i > 0) spOk.append(' ');
            spOk.append("0F");
        }
        byte[] spBytes = HexCodec.parseHex(spOk.toString());
        check("parseHex 65536 字节带空格合法", spBytes != null && spBytes.length == 65536);
    }

    /* ---------------- 6. 往返 ---------------- */

    private static void testHexRoundTrips() {
        byte[][] samples = {
                {0x00},
                {0x7F},
                {(byte) 0xFF},
                {(byte) 0xA1, (byte) 0xB2, (byte) 0xFF},
                {0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07},
                {0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07,
                        0x08, 0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F},
                new byte[16],
                new byte[17],
                new byte[64],
                new byte[256],
        };
        for (byte[] s : samples) {
            if (s.length == 17 || s.length == 64 || s.length == 256) {
                for (int i = 0; i < s.length; i++) s[i] = (byte) (i * 37 + 11);
            }
        }
        for (byte[] s : samples) {
            String hex = HexCodec.toHex(s, 0, s.length);
            byte[] back = HexCodec.parseHex(hex);
            eqBytes("往返 toHex→parseHex len=" + s.length, back, s);
        }

        /* 0..255 全字节序列往返 */
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) all[i] = (byte) i;
        eqBytes("往返 0..255 全字节", HexCodec.parseHex(HexCodec.toHex(all, 0, all.length)), all);

        /* hexByte → parseHex 单字节往返 */
        boolean byteOk = true;
        for (int i = 0; i < 256; i++) {
            byte[] one = HexCodec.parseHex(HexCodec.hexByte(i));
            if (one == null || one.length != 1 || one[0] != (byte) i) {
                byteOk = false;
                System.out.println("[FAIL] hexByte→parseHex 往返于 " + i);
            }
        }
        check("往返 hexByte→parseHex 覆盖 0..255", byteOk);

        /* 子区间往返：大数组的切片 */
        byte[] big = new byte[512];
        for (int i = 0; i < big.length; i++) big[i] = (byte) (i ^ 0x5A);
        byte[] slice = new byte[16];
        System.arraycopy(big, 100, slice, 0, 16);
        eqBytes("往返 子区间 off=100 len=16",
                HexCodec.parseHex(HexCodec.toHex(big, 100, 16)), slice);
    }

    private static void testAsciiRoundTrips() {
        /* 单字节：可打印范围与源字节一致，其它为 '.' */
        boolean single = true;
        byte[] one = new byte[1];
        for (int i = 0; i < 256; i++) {
            one[0] = (byte) i;
            char c = HexCodec.ascii(one, 0, 1).charAt(0);
            boolean printable = i >= 0x20 && i <= 0x7E;
            char expect = printable ? (char) i : '.';
            if (c != expect) {
                single = false;
                System.out.println("[FAIL] ascii 单字节 " + i + " → " + c + " 期望 " + expect);
            }
        }
        check("往返 ascii 单字节 0..255 与源字节一致性", single);

        /* 全 256 字节：长度一致、可打印位置一致、其它是 '.' */
        byte[] all = new byte[256];
        for (int i = 0; i < 256; i++) all[i] = (byte) i;
        String col = HexCodec.ascii(all, 0, all.length);
        check("ascii 全 256 字节长度一致", col.length() == 256);
        boolean full = true;
        for (int i = 0; i < 256; i++) {
            char c = col.charAt(i);
            char expect = (i >= 0x20 && i <= 0x7E) ? (char) i : '.';
            if (c != expect) {
                full = false;
                System.out.println("[FAIL] ascii 全 256 字节在 " + i + " → " + c);
            }
        }
        check("ascii 全 256 字节逐位一致", full);

        /* 文本串往返：toHex + ascii 两列对齐 */
        byte[] text = "CE2APK hex-view".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        String hex = HexCodec.toHex(text, 0, text.length);
        String asc = HexCodec.ascii(text, 0, text.length);
        eq("ascii 文本列", "CE2APK hex-view", asc);
        eqBytes("文本列 与 toHex→parseHex 往返一致", HexCodec.parseHex(hex), text);

        /* ascii 子区间截取与源字节一致 */
        byte[] mixed = new byte[32];
        for (int i = 0; i < mixed.length; i++) mixed[i] = (byte) (0x1E + i);
        String sub = HexCodec.ascii(mixed, 2, 16);
        check("ascii 子区间 len=16", sub.length() == 16);
        boolean subOk = true;
        for (int i = 0; i < 16; i++) {
            int src = mixed[2 + i] & 0xFF;
            char expect = (src >= 0x20 && src <= 0x7E) ? (char) src : '.';
            if (sub.charAt(i) != expect) subOk = false;
        }
        check("往返 ascii 子区间与源字节一致", subOk);
    }

    public static void main(String[] args) {
        testFormatAddr();
        testHexByte();
        testToHex();
        testAscii();
        testParseHexValid();
        testParseHexInvalid();
        testParseHexLimit();
        testHexRoundTrips();
        testAsciiRoundTrips();

        System.out.println("HexCodec 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
