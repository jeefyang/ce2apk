package com.ce2apk.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

public final class GroupAndTableTest {
    private static int passed = 0;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void testValueFormatUnsignedAndApprox() {
        // formatUnsigned & parseUnsignedIntToSignedLong 往返（i8 / i16 / i32 / i64）
        check("0".equals(ValueFormat.formatUnsigned(0L, Native.T_I8, false)), "u8 0");
        check("255".equals(ValueFormat.formatUnsigned(-1L, Native.T_I8, false)), "u8 255");
        check("0xFF".equals(ValueFormat.formatUnsigned(-1L, Native.T_I8, true)), "u8 0xFF");
        check("65535".equals(ValueFormat.formatUnsigned(-1L, Native.T_I16, false)), "u16 65535");
        check("50000".equals(ValueFormat.formatUnsigned(50000L, Native.T_I16, false)), "u16 50000");
        check("4294967295".equals(ValueFormat.formatUnsigned(-1L, Native.T_I32, false)), "u32 max");
        check("3000000000".equals(ValueFormat.formatUnsigned(3000000000L, Native.T_I32, false)), "u32 3B");
        // i64 / float 回退原 format
        check("-1".equals(ValueFormat.formatUnsigned(-1L, Native.T_I64, false)), "i64 fallback");
        check("1.5".equals(ValueFormat.formatUnsigned(Float.floatToRawIntBits(1.5f), Native.T_F32, false)), "f32 fallback");

        // parseUnsignedIntToSignedLong 边界 + 拒绝
        check(Long.valueOf(-1L).equals(ValueFormat.parseUnsignedIntToSignedLong("255", Native.T_I8, false)), "parse u8 255 -> -1");
        check(Long.valueOf(-128L).equals(ValueFormat.parseUnsignedIntToSignedLong("128", Native.T_I8, false)), "parse u8 128 -> -128");
        check(ValueFormat.parseUnsignedIntToSignedLong("256", Native.T_I8, false) == null, "u8 overflow 256");
        check(ValueFormat.parseUnsignedIntToSignedLong("-1", Native.T_I8, false) == null, "u8 neg rejected");
        check(Long.valueOf(-15536L).equals(ValueFormat.parseUnsignedIntToSignedLong("50000", Native.T_I16, false)), "parse u16 50000");
        check(ValueFormat.parseUnsignedIntToSignedLong("65536", Native.T_I16, false) == null, "u16 overflow");
        check(Long.valueOf(-1L).equals(ValueFormat.parseUnsignedIntToSignedLong("4294967295", Native.T_I32, false)), "parse u32 max");
        check(ValueFormat.parseUnsignedIntToSignedLong("4294967296", Native.T_I32, false) == null, "u32 overflow");
        check(Long.valueOf(-1L).equals(ValueFormat.parseUnsignedIntToSignedLong("18446744073709551615", Native.T_I64, false)), "u64 max");
        check(ValueFormat.parseUnsignedIntToSignedLong("18446744073709551616", Native.T_I64, false) == null, "u64 overflow");
        check(Long.valueOf(-1L).equals(ValueFormat.parseUnsignedIntToSignedLong("0xFFFFFFFFFFFFFFFF", Native.T_I64, false)), "u64 hex max");
        check(ValueFormat.parseUnsignedIntToSignedLong("12.5", Native.T_I32, false) == null, "u32 decimal float rejected");
        check(ValueFormat.parseUnsignedIntToSignedLong("10", Native.T_F32, false) == null, "float type rejected");

        // 随机往返属性测试：u8 / u16 / u32
        Random rng = new Random(0x8602_0001L);
        int[] types = {Native.T_I8, Native.T_I16, Native.T_I32};
        long[] masks = {0xFFL, 0xFFFFL, 0xFFFFFFFFL};
        for (int ti = 0; ti < types.length; ti++) {
            int t = types[ti];
            long m = masks[ti];
            for (int r = 0; r < 200; r++) {
                long raw = rng.nextLong() & m;
                for (boolean hex : new boolean[]{false, true}) {
                    String s = ValueFormat.formatUnsigned(raw, t, hex);
                    Long parsed = ValueFormat.parseUnsignedIntToSignedLong(s, t, hex);
                    check(parsed != null && ((parsed.longValue() & m) == raw),
                            "unsigned roundtrip t=" + t + " s=" + s);
                }
            }
        }

        // floatApproxBounds 精确区间与非法输入
        double[] b1 = ValueFormat.floatApproxBounds("100");
        check(b1 != null && b1[0] == 99.5 && b1[1] == 100.5, "approx 100");
        double[] b2 = ValueFormat.floatApproxBounds("12.3");
        check(b2 != null && b2[0] == 12.25 && b2[1] == 12.35, "approx 12.3");
        double[] b3 = ValueFormat.floatApproxBounds("-5.25");
        check(b3 != null && b3[0] == -5.255 && b3[1] == -5.245, "approx -5.25");
        double[] b4 = ValueFormat.floatApproxBounds("0.0");
        check(b4 != null && b4[0] == -0.05 && b4[1] == 0.05, "approx 0.0");
        for (String bad : new String[]{null, "", "   ", "NaN", "Infinity", "+10", "0x10", "abc", "1e999"}) {
            check(ValueFormat.floatApproxBounds(bad) == null, "approx bad: " + bad);
        }
    }

    private static void testGroupPattern() {
        // 小端组合：u16:14 ??2 u16:13（典型 GBA 背包项：道具ID + 2字节通配 + 下一项）
        BytesPattern p1 = GroupPattern.parseGroup("u16:14 ??2 u16:13", false);
        check(p1 != null && p1.length() == 6, "u16 ??2 u16 len");
        check("0E 00 ?? ?? 0D 00".equals(p1.format()), "u16 ??2 u16 LE=" + p1.format());

        // 大端组合 + 分号分隔
        BytesPattern p2 = GroupPattern.parseGroup("u16:0x1234;??;i32:0x01020304", true);
        check(p2 != null && "12 34 ?? 01 02 03 04".equals(p2.format()), "BE=" + (p2 == null ? "null" : p2.format()));

        // 纯数字简写默认 i32
        BytesPattern p3 = GroupPattern.parseGroup("100 50", false);
        check(p3 != null && "64 00 00 00 32 00 00 00".equals(p3.format()), "default i32=" + (p3 == null ? "null" : p3.format()));

        // 全类型混合：i8, u8, i16, u16, i32, u32, i64, f32, f64
        BytesPattern pAll = GroupPattern.parseGroup("i8:-1 u8:200 i16:-2 u16:50000 i32:-1 u32:4294967295 i64:1 f32:1.0 f64:2.0", false);
        check(pAll != null && pAll.length() == 1 + 1 + 2 + 2 + 4 + 4 + 8 + 4 + 8, "all types len");
        check((pAll.pat[0] & 0xFF) == 0xFF && (pAll.pat[1] & 0xFF) == 200, "i8/u8 bytes");

        // 非法表达式拒绝
        String[] badGroups = {
            null, "", "   ;; ",
            "??0", "??257", "??abc", "?",
            "badtype:1", "i8:", ":10",
            "i8:128", "u8:256", "u8:-1", "u16:65536", "f32:NaN", "f64:Infinity",
            "notanumber"
        };
        for (String bad : badGroups) {
            check(GroupPattern.parseGroup(bad, false) == null, "reject bad group: " + bad);
        }

        // 超 MAX_BYTES 拒绝
        StringBuilder huge = new StringBuilder();
        for (int i = 0; i < 17; i++) huge.append("??256 ");
        check(GroupPattern.parseGroup(huge.toString(), false) == null, "reject >4096 bytes");

        // fromString: UTF-8 (ASCII + 中文) / UTF-16LE / UTF-16BE
        BytesPattern sUtf8 = GroupPattern.fromString("HP绿宝石", GroupPattern.CHARSET_UTF8);
        check(sUtf8 != null && Arrays.equals(sUtf8.pat, "HP绿宝石".getBytes(StandardCharsets.UTF_8)) && sUtf8.hasFixedByte(), "UTF-8");
        BytesPattern sU16LE = GroupPattern.fromString("AB", GroupPattern.CHARSET_UTF16LE);
        check(sU16LE != null && "41 00 42 00".equals(sU16LE.format()), "UTF-16LE=" + (sU16LE == null ? "null" : sU16LE.format()));
        BytesPattern sU16BE = GroupPattern.fromString("AB", GroupPattern.CHARSET_UTF16BE);
        check(sU16BE != null && "00 41 00 42".equals(sU16BE.format()), "UTF-16BE=" + (sU16BE == null ? "null" : sU16BE.format()));
        check(GroupPattern.fromString("", GroupPattern.CHARSET_UTF8) == null, "empty string null");
        check(GroupPattern.fromString(null, GroupPattern.CHARSET_UTF8) == null, "null string null");
        check(GroupPattern.fromString("A", 99) == null, "invalid charset null");
    }

    private static void testCheatTableProperties() {
        Random rng = new Random(0x8602_C7AB);
        String[] specialLabels = {
            "",
            "HP 主角",
            "\"quoted\" \\ slash \n newline \t tab \r cr \u0007 bell",
            "GBA 绿宝石 · 神奇糖果 (x99)",
            "{[]:,\"'}/\\"
        };
        String[] typeNames = {"i8", "i16", "i32", "i64", "f32", "f64"};

        // 50 轮随机全字段地址表往返属性测试
        for (int r = 0; r < 50; r++) {
            int count = r % 5;
            List<CheatTable.Entry> list = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                CheatTable.Entry e = new CheatTable.Entry();
                e.label = specialLabels[(r + i) % specialLabels.length];
                e.address = rng.nextLong(); // 含高位为 1 的无符号 64 位地址
                e.type = typeNames[(r + i) % typeNames.length];
                e.frozen = rng.nextBoolean();
                e.freezeMode = rng.nextInt(3);
                e.freezeValue = (r % 2 == 0) ? (rng.nextDouble() * 1000.0 - 500.0) : 0.0;
                e.freezeLongValue = rng.nextLong();
                e.freezeIsInt = rng.nextBoolean();
                e.xorActive = rng.nextBoolean();
                e.xorKey = rng.nextLong();
                if (rng.nextBoolean()) {
                    e.anchorPre = new byte[16];
                    e.anchorPost = new byte[16];
                    rng.nextBytes(e.anchorPre);
                    rng.nextBytes(e.anchorPost);
                    e.anchorRegionStart = rng.nextLong();
                    e.anchorRegionEnd = rng.nextLong();
                }
                e.pointerBound = rng.nextBoolean();
                e.pointerAddr = rng.nextLong();
                e.pointerOffset = rng.nextInt(65536);
                list.add(e);
            }

            String json = CheatTable.toJson("com.game.test\"pkg", list);
            List<CheatTable.Entry> back = CheatTable.fromJson(json);
            check(back != null && back.size() == list.size(), "ct roundtrip size round=" + r);
            for (int i = 0; i < list.size(); i++) {
                CheatTable.Entry a = list.get(i), b = back.get(i);
                check(a.label.equals(b.label), "label");
                check(a.address == b.address, "address");
                check(a.type.equals(b.type), "type");
                check(a.frozen == b.frozen, "frozen");
                check(a.freezeMode == b.freezeMode, "freezeMode");
                check(Double.compare(a.freezeValue, b.freezeValue) == 0, "freezeValue");
                check(a.freezeLongValue == b.freezeLongValue, "freezeLongValue");
                check(a.freezeIsInt == b.freezeIsInt, "freezeIsInt");
                check(a.xorActive == b.xorActive, "xorActive");
                check(a.xorKey == b.xorKey, "xorKey");
                check(Arrays.equals(a.anchorPre, b.anchorPre), "anchorPre");
                check(Arrays.equals(a.anchorPost, b.anchorPost), "anchorPost");
                check(a.anchorRegionStart == b.anchorRegionStart, "anchorRegionStart");
                check(a.anchorRegionEnd == b.anchorRegionEnd, "anchorRegionEnd");
                check(a.pointerBound == b.pointerBound, "pointerBound");
                check(a.pointerAddr == b.pointerAddr, "pointerAddr");
                check(a.pointerOffset == b.pointerOffset, "pointerOffset");
            }
        }

        // 空表往返
        String emptyJson = CheatTable.toJson("com.empty", Collections.<CheatTable.Entry>emptyList());
        List<CheatTable.Entry> emptyBack = CheatTable.fromJson(emptyJson);
        check(emptyBack != null && emptyBack.isEmpty(), "empty table");

        // 兼容手写整数地址 / 负数地址
        List<CheatTable.Entry> manual = CheatTable.fromJson(
                "{\"version\":1,\"entries\":[{\"label\":\"x\",\"address\":-4096,\"type\":\"i32\"}]}");
        check(manual != null && manual.size() == 1 && manual.get(0).address == -4096L, "manual neg address");

        // 损坏/非法 JSON 安全返回 null（绝不抛异常）
        String[] corrupt = {
            null, "", "   ", "{", "[]", "null", "123",
            "{\"version\":0,\"entries\":[]}",
            "{\"entries\":{}}",
            "{\"entries\":[123]}",
            "{\"entries\":[{\"label\":\"no_addr\"}]}",
            "{\"entries\":[{\"address\":\"0x1000\",\"anchorPre\":\"ZZ\"}]}",
            "{\"entries\":[{\"address\":\"0x1000\",\"frozen\":\"yes\"}]}",
            "{\"version\":1,\"entries\":[]} trailing",
            "{\"entries\":[{\"label\":\"unterminated"
        };
        for (String bad : corrupt) {
            check(CheatTable.fromJson(bad) == null, "corrupt json rejected: " + bad);
        }
    }

    public static void main(String[] args) {
        testValueFormatUnsignedAndApprox();
        testGroupPattern();
        testCheatTableProperties();
        System.out.println("GroupAndTable 自测：" + passed + " 通过 / 0 失败");
    }
}
