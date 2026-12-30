package com.ce2apk.core;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.Random;

public final class RegressionPropertiesTest {
    private static final Random RNG = new Random(0xCE2A_2026L);
    private static int passed;
    private static int round;

    private static void check(boolean ok, String property) {
        if (!ok) throw new AssertionError(property + ", round=" + round);
        passed++;
    }

    // round9/11: 经 double 丢失 2^53 以外的整数低位。
    private static void exactI64RoundTrip(long x) {
        for (boolean hex : new boolean[]{false, true}) {
            String s = ValueFormat.format(x, Native.T_I64, hex);
            check(Long.valueOf(x).equals(ValueFormat.parseLong(s, Native.T_I64, hex)), s);
        }
    }

    // 无符号最高位、前导零和超宽十六进制输入边界。
    private static void unsignedMatchesBigInteger(long x, long y) {
        String digits = Long.toHexString(x);
        BigInteger a = new BigInteger(digits, 16);
        BigInteger b = new BigInteger(Long.toHexString(y), 16);
        Long parsed = ValueFormat.parseUnsignedHexLong("000" + digits);
        check(parsed != null && parsed == a.longValue(), digits);
        check(Integer.signum(ValueFormat.compareUnsignedLong(x, y)) == a.compareTo(b), "unsigned order");
        String overflow = a.setBit(64).toString(16);
        for (String bad : new String[]{null, "", overflow, "-" + digits, digits + "G", "0x" + digits}) {
            check(ValueFormat.parseUnsignedHexLong(bad) == null, "invalid unsigned " + bad);
        }
    }

    // round11: 四种锚点地址相加溢出必须拒绝，恰好 MAX 仍合法。
    private static void resolveWithoutWrap(long base, long offset) {
        RuleSet rules = RuleSet.parse("name=r;anchor=manual;value=area;type=i64;offset=0");
        BigInteger sum = BigInteger.valueOf(base).add(BigInteger.valueOf(offset));
        long expected = sum.bitLength() > 63 ? -1 : sum.longValue();
        for (String anchor : new String[]{"region", "manual", "module", "fingerprint"}) {
            RuleSet.Rule r = new RuleSet.Rule("r", anchor, "area", Native.T_I64, offset);
            check(rules.resolve(r, "area", base) == expected, anchor + " sum=" + sum);
        }
    }

    // round11: 相对偏移可为负，正负方向溢出才抛异常。
    private static void relativeOffsetExact(long address, long base) {
        BigInteger diff = BigInteger.valueOf(address).subtract(BigInteger.valueOf(base));
        CwCheat.Code code = new CwCheat.Code(0, address, 0);
        try {
            long actual = CwCheat.relativeOffset(code, base);
            check(diff.equals(BigInteger.valueOf(actual)), "difference " + diff);
        } catch (ArithmeticException e) {
            check(diff.bitLength() > 63, "unexpected overflow " + diff);
        }
    }

    // round9: 恢复失败时误建议冻结，包括周期和每帧回填。
    private static void freezeRequiresRestore(long orig) {
        for (String v : new String[]{"STABLE", "REFILL_PER_FRAME", "REFILL_PERIODIC",
                "REFILL_OTHER", "INSUFFICIENT", "RESTORE_FAILED"}) {
            String prefix = "bad; verdict = " + v + ";orig=" + orig;
            for (String suffix : new String[]{"", ";restore=failed", ";restore=ok"}) {
                ProbeResult p = ProbeResult.parse(prefix + suffix);
                boolean restored = suffix.equals(";restore=ok");
                check(p != null && p.restoreOk == restored && !p.describe().isBlank(), prefix + suffix);
                boolean freeze = restored && (v.equals("REFILL_PER_FRAME") || v.equals("REFILL_PERIODIC"));
                check("freeze".equals(p.suggestedAction()) == freeze, v + suffix);
            }
            check(ProbeResult.parse(prefix + ";samples=x" + orig) == null, "bad samples");
        }
        check(ProbeResult.parse("verdict=unknown" + orig) == null, "unknown verdict");
    }

    // 字节模式通配掩码丢失、全通配误判及非法半字节。
    private static void patternRoundTrip(byte[] data) {
        byte[] pat = data.clone();
        byte[] mask = new byte[pat.length];
        boolean fixed = false;
        for (int i = 0; i < pat.length; i++) {
            if (round % 3 != 0 && RNG.nextBoolean()) {
                mask[i] = -1;
                fixed = true;
            } else {
                pat[i] = 0;
            }
        }
        String text = BytesPattern.format(pat, mask);
        BytesPattern p = BytesPattern.parse(text);
        check(p != null && Arrays.equals(pat, p.pat) && Arrays.equals(mask, p.mask), text);
        check(p.hasFixedByte() == fixed && text.equals(p.format()), text);
        check(BytesPattern.parse(text + " G0") == null && BytesPattern.parse(text + " ?") == null, text);
    }

    // M5: 大跨度差值截断、重复地址和乱序不能干扰步长推断。
    private static void inferBoundedStride(int stride) {
        long[] a = {Long.MAX_VALUE, 2L * stride, stride, 0, stride, Long.MIN_VALUE};
        long[] before = a.clone();
        check(StepInfer.infer(a) == (stride <= 64 ? stride : 0), "stride " + stride);
        check(Arrays.equals(a, before), "input mutated");
    }

    // M8: 跨记录读取和 stride*count 整数溢出。
    private static void layoutBounds(int stride) {
        int type = RNG.nextInt(6);
        int width = new int[]{1, 2, 4, 8, 4, 8}[type];
        int count = 2 + RNG.nextInt(10);
        byte[] block = new byte[stride * count];
        int index = RNG.nextInt(stride);
        block[block.length - stride + index] = 1;
        int off = index / width * width;
        int[] expected = off + width <= stride ? new int[]{off} : new int[0];
        check(Arrays.equals(expected, StructLayout.guessFieldOffsets(block, stride, count, type)), "field " + index);
        check(StructLayout.guessFieldOffsets(block, stride, count + 1, type).length == 0, "short block");
        check(StructLayout.guessFieldOffsets(block, Integer.MAX_VALUE - stride, 2, type).length == 0, "overflow");
    }

    // HexCodec: 有符号 byte 高位、奇数位和非法字符。
    private static void hexRoundTrip(byte[] data) {
        String text = HexCodec.toHex(data, 0, data.length);
        check(Arrays.equals(data, HexCodec.parseHex(text)), text);
        check(HexCodec.parseHex(text + "F") == null && HexCodec.parseHex("Z" + text) == null, text);
    }

    public static void main(String[] args) {
        for (long x : new long[]{0, -1, Long.MIN_VALUE, Long.MAX_VALUE, 9007199254740993L, -9007199254740993L}) {
            exactI64RoundTrip(x);
            unsignedMatchesBigInteger(x, x);
        }
        for (round = 1; round <= 400; round++) {
            long x = RNG.nextLong(), y = RNG.nextLong();
            exactI64RoundTrip(x);
            unsignedMatchesBigInteger(x, y);
            long base = x & Long.MAX_VALUE;
            resolveWithoutWrap(base, y & Long.MAX_VALUE);
            resolveWithoutWrap(base, Long.MAX_VALUE - base);
            relativeOffsetExact(x, y);
            relativeOffsetExact(Long.MIN_VALUE, 1 + RNG.nextInt(1000));
            relativeOffsetExact(Long.MAX_VALUE, -1 - RNG.nextInt(1000));
            freezeRequiresRestore(x);
            byte[] data = new byte[1 + RNG.nextInt(64)];
            RNG.nextBytes(data);
            patternRoundTrip(data);
            hexRoundTrip(data);
            int stride = 1 + RNG.nextInt(96);
            inferBoundedStride(stride);
            layoutBounds(stride);
        }
        System.out.println("RegressionProperties 自测：" + passed + " 通过 / 0 失败");
    }
}
