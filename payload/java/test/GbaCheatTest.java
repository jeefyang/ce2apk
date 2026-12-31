package com.ce2apk.core;

import java.util.List;
import java.util.Locale;
import java.util.Random;

public final class GbaCheatTest {
    private static int passed = 0;

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void testKnownFormats() {
        String script = ""
                + "// 绿宝石 测试金手指\n"
                + "# 空行与注释应忽略\n"
                + "\n"
                + "82025A00 0063 // EWRAM 16-bit 写 99\n"
                + "83005000 FFFF # IWRAM 16-bit 写 0xFFFF (-1)\n"
                + "32025A10 00FF\n"
                + "33000001 007F\n"
                + "02025B00:0063\n"
                + "02025B10:80000000\n"
                + "03000100 2A\n"
                + "0203FFFF 01\n"       // EWRAM 末尾 1 字节合法
                + "03007FFE:1234\n"     // IWRAM 末尾 2 字节合法
                + "// 以下为非法或非 RAM 写码，应安全忽略\n"
                + "0203FFFF:1234\n"     // 跨 EWRAM 末尾越界
                + "03008000 0001\n"     // 超 IWRAM
                + "08001000 1234\n"     // ROM 区
                + "D0000020 0001\n"     // 条件码
                + "32025A00 0100\n"     // 8-bit 码值超 0xFF
                + "82025A00 10000\n"    // 16-bit 码值超 0xFFFF
                + "garbage line here\n"
                + "82025A00\n";

        List<GbaCheat.Entry> list = GbaCheat.parse(script);
        check(list.size() == 9, "valid count=" + list.size());

        // 0: 82025A00 0063
        GbaCheat.Entry e0 = list.get(0);
        check(e0.guestAddr == 0x02025A00L && e0.region == GbaCheat.REGION_EWRAM
                && e0.offset == 0x25A00L && e0.combinedOffset == 0x25A00L
                && e0.widthBytes == 2 && e0.nativeType == Native.T_I16
                && e0.rawValue == 0x63L && e0.signedValue == 99L, "e0");

        // 1: 83005000 FFFF -> signedValue == -1
        GbaCheat.Entry e1 = list.get(1);
        check(e1.guestAddr == 0x03005000L && e1.region == GbaCheat.REGION_IWRAM
                && e1.offset == 0x5000L && e1.combinedOffset == 0x45000L
                && e1.widthBytes == 2 && e1.nativeType == Native.T_I16
                && e1.rawValue == 0xFFFFL && e1.signedValue == -1L, "e1 FFFF -> -1");

        // 2: 32025A10 00FF -> i8 signedValue == -1
        GbaCheat.Entry e2 = list.get(2);
        check(e2.guestAddr == 0x02025A10L && e2.region == GbaCheat.REGION_EWRAM
                && e2.widthBytes == 1 && e2.nativeType == Native.T_I8
                && e2.rawValue == 0xFFL && e2.signedValue == -1L, "e2 00FF -> -1");

        // 3: 33000001 007F -> IWRAM i8 127
        GbaCheat.Entry e3 = list.get(3);
        check(e3.guestAddr == 0x03000001L && e3.region == GbaCheat.REGION_IWRAM
                && e3.combinedOffset == 0x40001L && e3.widthBytes == 1
                && e3.signedValue == 127L, "e3");

        // 4: 02025B00:0063 -> 16-bit
        GbaCheat.Entry e4 = list.get(4);
        check(e4.guestAddr == 0x02025B00L && e4.widthBytes == 2 && e4.nativeType == Native.T_I16
                && e4.rawValue == 0x63L && e4.signedValue == 99L, "e4");

        // 5: 02025B10:80000000 -> 32-bit Integer.MIN_VALUE
        GbaCheat.Entry e5 = list.get(5);
        check(e5.guestAddr == 0x02025B10L && e5.widthBytes == 4 && e5.nativeType == Native.T_I32
                && e5.rawValue == 0x80000000L && e5.signedValue == Integer.MIN_VALUE, "e5 0x80000000 -> MIN_VALUE");

        // 6: 03000100 2A -> IWRAM 8-bit 0x2A
        GbaCheat.Entry e6 = list.get(6);
        check(e6.guestAddr == 0x03000100L && e6.region == GbaCheat.REGION_IWRAM
                && e6.widthBytes == 1 && e6.nativeType == Native.T_I8
                && e6.rawValue == 0x2AL && e6.signedValue == 42L, "e6");

        // 7 & 8: boundary end offsets
        check(list.get(7).offset == 0x3FFFFL && list.get(7).combinedOffset == 0x3FFFFL, "e7 ewram end");
        check(list.get(8).offset == 0x7FFEL && list.get(8).combinedOffset == 0x47FFEL, "e8 iwram end");

        // null / empty safe
        check(GbaCheat.parse(null).isEmpty(), "null empty");
        check(GbaCheat.parse("").isEmpty(), "empty string");
    }

    private static void testRandomAddressOffsetInvariants() {
        Random rng = new Random(0x8603_6BA0L);
        for (int r = 0; r < 300; r++) {
            boolean iwram = rng.nextBoolean();
            long base = iwram ? 0x03000000L : 0x02000000L;
            long maxSz = iwram ? 0x8000L : 0x40000L;
            int mode = r % 3; // 0: CB 8-bit, 1: CB 16-bit, 2: Direct 32-bit
            int w = (mode == 0) ? 1 : (mode == 1) ? 2 : 4;
            long off = (rng.nextInt((int) (maxSz - w)) & ~(w - 1));
            long guest = base + off;

            String line;
            long wantRaw, wantSigned;
            if (mode == 0) {
                int v = rng.nextInt(256);
                wantRaw = v;
                wantSigned = (byte) v;
                long code = (iwram ? 0x33000000L : 0x32000000L) | off;
                line = String.format(Locale.US, "%08X %04X", code, v);
            } else if (mode == 1) {
                int v = rng.nextInt(65536);
                wantRaw = v;
                wantSigned = (short) v;
                long code = (iwram ? 0x83000000L : 0x82000000L) | off;
                line = String.format(Locale.US, "%08X %04X", code, v);
            } else {
                int v = rng.nextInt();
                wantRaw = v & 0xFFFFFFFFL;
                wantSigned = v;
                line = String.format(Locale.US, "%08X:%08X", guest, wantRaw);
            }

            List<GbaCheat.Entry> res = GbaCheat.parse(line);
            check(res.size() == 1, "parse rand line=" + line);
            GbaCheat.Entry e = res.get(0);
            check(e.guestAddr == guest, "guestAddr");
            check(e.region == (iwram ? GbaCheat.REGION_IWRAM : GbaCheat.REGION_EWRAM), "region");
            check(e.offset == off, "offset");
            check(e.combinedOffset == (iwram ? 0x40000L + off : off), "combinedOffset");
            check(e.widthBytes == w, "widthBytes");
            check(e.rawValue == wantRaw && e.signedValue == wantSigned, "value sign-ext");
        }
    }

    public static void main(String[] args) {
        testKnownFormats();
        testRandomAddressOffsetInvariants();
        System.out.println("GbaCheat 自测：" + passed + " 通过 / 0 失败");
    }
}
