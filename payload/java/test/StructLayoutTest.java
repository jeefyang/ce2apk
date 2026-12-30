package com.ce2apk.core;

import java.util.Arrays;

/**
 * StructLayout 主机自测（纯 Java，不碰 JNI）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `StructLayout 自测：N 通过 / 0 失败`。
 */
public final class StructLayoutTest {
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

    private static void eqI(String name, int got, int exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    private static void eq(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    /** 偏移数组断言：内容与顺序都要一致 */
    private static void eqA(String name, int[] got, int... exp) {
        boolean ok = got != null && Arrays.equals(got, exp);
        if (!ok) {
            System.out.println("[FAIL] " + name + "  期望=" + Arrays.toString(exp)
                    + " 实际=" + Arrays.toString(got));
        }
        check(name, ok);
    }

    /** 非法输入：必须返回长度 0 的数组（不是 null） */
    private static void empty(String name, int[] got) {
        boolean ok = got != null && got.length == 0;
        if (!ok) {
            System.out.println("[FAIL] " + name + "  期望=长度0 实际="
                    + (got == null ? "null" : Arrays.toString(got)));
        }
        check(name, ok);
    }

    /* ---------------- 构造字节块的小工具（小端） ---------------- */

    private static void putI8(byte[] b, int at, int v) {
        b[at] = (byte) v;
    }

    private static void putI16(byte[] b, int at, int v) {
        b[at] = (byte) v;
        b[at + 1] = (byte) (v >>> 8);
    }

    private static void putI32(byte[] b, int at, int v) {
        for (int i = 0; i < 4; i++) b[at + i] = (byte) (v >>> (8 * i));
    }

    private static void putI64(byte[] b, int at, long v) {
        for (int i = 0; i < 8; i++) b[at + i] = (byte) (v >>> (8 * i));
    }

    /** 写 count 条 * stride 的记录：把 [0,4) 和 [4,8) 填变化值，[8,16) 填常量 */
    private static byte[] blockVary04Const8to15(int stride, int count) {
        byte[] b = new byte[stride * count];
        for (int r = 0; r < count; r++) {
            int base = r * stride;
            putI32(b, base, r + 1);                 // 0x00：变化
            putI32(b, base + 4, 1000 + r * 37);     // 0x04：变化
            putI32(b, base + 8, 0x11223344);        // 0x08：常量（非零）
            putI32(b, base + 12, 0);                // 0x0C：常量（零）
        }
        return b;
    }

    /* ---------------- 1. 基本：0 和 4 变化，8 和 12 常量 → [0,4] ---------------- */

    private static void testBasicVaryOnly04() {
        int stride = 16;
        int count = 8;
        byte[] block = blockVary04Const8to15(stride, count);
        eqI("块长度 = stride*count", block.length, stride * count);

        int[] offs = StructLayout.guessFieldOffsets(block, stride, count, T_I32);
        eqI("基本 i32 命中数 = 2", offs.length, 2);
        eqA("基本 i32 → [0,4]", offs, 0, 4);

        /* 同块按 i16 看：0x00 拿低 16 位（变化），0x02 拿高 16 位（全 0，常量）→ 只有 0 和 4 */
        eqA("同块 i16 → [0,4]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I16), 0, 4);
        /* 按 i64 看：low 8 字节变化 → [0]；高 8 字节是常量区 → 不算 */
        eqA("同块 i64 → [0]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I64), 0);
        /* 按 i8 看：只有 0x00 与 0x04、0x05 三个字节的位置随记录变（0x01..0x03 与 0x06..0x0F 恒为 0） */
        eqA("同块 i8 → [0,4,5]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I8), 0, 4, 5);
        /* f32 与 i32 同宽：位模式不同 → 同样 [0,4] */
        eqA("同块 f32 → [0,4]",
                StructLayout.guessFieldOffsets(block, stride, count, T_F32), 0, 4);

        /* 只有最后一条记录不同也算变化 */
        byte[] lastDiff = new byte[16 * 8];
        for (int r = 0; r < 8; r++) putI32(lastDiff, r * 16 + 4, 7);
        putI32(lastDiff, 7 * 16 + 4, 8);           // 只有第 8 条不同
        eqA("仅最后一条不同 → [4]",
                StructLayout.guessFieldOffsets(lastDiff, 16, 8, T_I32), 4);

        /* 只有第一条记录不同也算变化 */
        byte[] firstDiff = new byte[16 * 8];
        for (int r = 0; r < 8; r++) putI32(firstDiff, r * 16 + 12, 5);
        putI32(firstDiff, 0 * 16 + 12, 6);
        eqA("仅第一条不同 → [12]",
                StructLayout.guessFieldOffsets(firstDiff, 16, 8, T_I32), 12);
    }

    /* ---------------- 2. 单个记录 / 常量 ---------------- */

    private static void testConstantAndSingle() {
        /* 1 条记录：所有候选都「全部相同」→ 空 */
        byte[] one = new byte[16];
        putI32(one, 0, 0xDEADBEEF);
        empty("count=1 → 空", StructLayout.guessFieldOffsets(one, 16, 1, T_I32));
        empty("count=1 i8 → 空", StructLayout.guessFieldOffsets(one, 16, 1, T_I8));

        /* 8 条完全相同的记录（非零常量）→ 空 */
        byte[] same = new byte[16 * 8];
        for (int r = 0; r < 8; r++) {
            putI32(same, r * 16, 0xA5A5A5A5);
            putI32(same, r * 16 + 4, 7);
            putI32(same, r * 16 + 8, -1);
            putI32(same, r * 16 + 12, 0x7FFFFFFF);
        }
        empty("全常量（非零）→ 空", StructLayout.guessFieldOffsets(same, 16, 8, T_I32));
        empty("全常量 i8 → 空", StructLayout.guessFieldOffsets(same, 16, 8, T_I8));
        empty("全常量 i64 → 空", StructLayout.guessFieldOffsets(same, 16, 8, T_I64));

        /* 全零块 → 空 */
        empty("全零块 → 空", StructLayout.guessFieldOffsets(new byte[64], 16, 4, T_I32));
    }

    /* ---------------- 3. 全变化 → 所有候选 ---------------- */

    private static void testAllVary() {
        int stride = 16;
        int count = 4;
        byte[] block = new byte[stride * count];
        for (int r = 0; r < count; r++) {
            for (int i = 0; i < stride; i++) {
                /* 每个字节都随 r 变 → i8/i16/i32/i64 的每个候选都变化 */
                putI8(block, r * stride + i, r * stride + i + 1);
            }
        }
        eqA("全变化 i32 → [0,4,8,12]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I32), 0, 4, 8, 12);
        eqA("全变化 i16 → 8 个候选",
                StructLayout.guessFieldOffsets(block, stride, count, T_I16),
                0, 2, 4, 6, 8, 10, 12, 14);
        eqA("全变化 i8 → 16 个候选",
                StructLayout.guessFieldOffsets(block, stride, count, T_I8),
                0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15);
        eqA("全变化 i64 → [0,8]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I64), 0, 8);
        eqA("全变化 f64 → [0,8]",
                StructLayout.guessFieldOffsets(block, stride, count, T_F64), 0, 8);

        /* 候选数超过初始缓冲（16）→ 扩容路径：stride=40, i8 → 40 个候选全变化 */
        int s2 = 40;
        byte[] b2 = new byte[s2 * 3];
        for (int r = 0; r < 3; r++) {
            for (int i = 0; i < s2; i++) putI8(b2, r * s2 + i, r * 100 + i);
        }
        int[] all40 = StructLayout.guessFieldOffsets(b2, s2, 3, T_I8);
        eqI("i8 stride=40 全变化 候选数 = 40", all40.length, 40);
        eqI("i8 stride=40 首元素 = 0", all40[0], 0);
        eqI("i8 stride=40 末元素 = 39", all40[39], 39);
        boolean asc = true;
        for (int i = 1; i < all40.length; i++) if (all40[i] <= all40[i - 1]) asc = false;
        check("i8 stride=40 结果严格升序", asc);

        /* stride 超大但只有 1 条记录 → 空且不 OOM（候选 100000 个都不该被预分配成结果） */
        empty("stride=100000 count=1 → 空",
                StructLayout.guessFieldOffsets(new byte[100000], 100000, 1, T_I8));
    }

    /* ---------------- 4. stride 不是 type size 的倍数 ---------------- */

    private static void testUnalignedStride() {
        /* stride=6, type=i32（size=4）：候选 0、4；off=4 需要字节 4..7 而记录只有 6 字节 → 跳过 */
        int stride = 6;
        int count = 8;
        byte[] block = new byte[stride * count];
        for (int r = 0; r < count; r++) {
            putI32(block, r * stride, r + 5);          // off=0 变化
            putI16(block, r * stride + 4, r + 9);      // off=4..5 也变化，但不该被当成字段
        }
        int[] offs = StructLayout.guessFieldOffsets(block, stride, count, T_I32);
        eqI("stride=6 i32 命中数 = 1", offs.length, 1);
        eqA("stride=6 i32 → [0]（off=4 跨记录，跳过）", offs, 0);

        /* 同块按 i16（size=2）：候选 0,2,4 都落在记录内；0x00 与 0x04 变化，0x02 是 putI32 的高位 0 → 常量 */
        eqA("stride=6 i16 → [0,4]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I16), 0, 4);
        /* 按 i8：变化字节在 0x00 与 0x04 两个位置 */
        eqA("stride=6 i8 → [0,4]",
                StructLayout.guessFieldOffsets(block, stride, count, T_I8), 0, 4);
        /* 按 i64（size=8）：off=0+8=8 > 6 → 一个候选都不求值 → 空 */
        empty("stride=6 i64 → 空（size 8 > stride 6）",
                StructLayout.guessFieldOffsets(block, stride, count, T_I64));

        /* stride=5, i16（size=2）：候选 0,2（0+2=2、2+2=4 <= 5），off=4 跳过（4+2=6 > 5） */
        int s5 = 5;
        byte[] b5 = new byte[s5 * 4];
        for (int r = 0; r < 4; r++) {
            putI8(b5, r * s5, r);
            putI8(b5, r * s5 + 2, r + 10);
            putI8(b5, r * s5 + 4, r + 20);
        }
        eqA("stride=5 i16 → [0,2]（off=4 跳过）",
                StructLayout.guessFieldOffsets(b5, s5, 4, T_I16), 0, 2);
        eqA("stride=5 i8 → [0,2,4]",
                StructLayout.guessFieldOffsets(b5, s5, 4, T_I8), 0, 2, 4);

        /* stride=4, i32 → 只有候选 0（最后一个记录读 4 字节刚好到块末尾，不能越界） */
        int s4 = 4;
        byte[] b4 = new byte[s4 * 5];
        for (int r = 0; r < 5; r++) putI32(b4, r * s4, r * 7);
        eqA("stride=4 i32 → [0]",
                StructLayout.guessFieldOffsets(b4, s4, 5, T_I32), 0);
        /* stride=4, i64 → size 8 > 4 → 空 */
        empty("stride=4 i64 → 空", StructLayout.guessFieldOffsets(b4, s4, 5, T_I64));

        /* stride=1, i8 → [0]（值全不同） */
        byte[] b1 = new byte[]{1, 2, 3, 4};
        eqA("stride=1 i8 → [0]", StructLayout.guessFieldOffsets(b1, 1, 4, T_I8), 0);
        /* stride=1, i8, 全 0 → 空 */
        empty("stride=1 i8 全零 → 空",
                StructLayout.guessFieldOffsets(new byte[]{0, 0, 0, 0}, 1, 4, T_I8));
    }

    /* ---------------- 5. 参数非法各分支 → 长度 0 ---------------- */

    private static void testIllegalArgs() {
        byte[] ok = new byte[16 * 4];

        empty("block=null", StructLayout.guessFieldOffsets(null, 16, 4, T_I32));
        empty("block=null 且 stride 非法", StructLayout.guessFieldOffsets(null, 0, 0, T_I32));

        empty("stride=0", StructLayout.guessFieldOffsets(ok, 0, 4, T_I32));
        empty("stride=-1", StructLayout.guessFieldOffsets(ok, -1, 4, T_I32));
        empty("stride=Integer.MIN_VALUE",
                StructLayout.guessFieldOffsets(ok, Integer.MIN_VALUE, 4, T_I32));

        empty("count=0", StructLayout.guessFieldOffsets(ok, 16, 0, T_I32));
        empty("count=-1", StructLayout.guessFieldOffsets(ok, 16, -1, T_I32));
        empty("count=Integer.MIN_VALUE",
                StructLayout.guessFieldOffsets(ok, 16, Integer.MIN_VALUE, T_I32));

        empty("type=-1", StructLayout.guessFieldOffsets(ok, 16, 4, -1));
        empty("type=6", StructLayout.guessFieldOffsets(ok, 16, 4, 6));
        empty("type=7", StructLayout.guessFieldOffsets(ok, 16, 4, 7));
        empty("type=100", StructLayout.guessFieldOffsets(ok, 16, 4, 100));
        empty("type=Integer.MIN_VALUE",
                StructLayout.guessFieldOffsets(ok, 16, 4, Integer.MIN_VALUE));
        empty("type=Integer.MAX_VALUE",
                StructLayout.guessFieldOffsets(ok, 16, 4, Integer.MAX_VALUE));

        /* block 太短：差 1 字节 */
        byte[] vary = blockVary04Const8to15(16, 8);
        eqA("正好 stride*count 字节 → [0,4]",
                StructLayout.guessFieldOffsets(vary, 16, 8, T_I32), 0, 4);
        byte[] shortBy1 = Arrays.copyOf(vary, vary.length - 1);
        empty("block 差 1 字节 → 空",
                StructLayout.guessFieldOffsets(shortBy1, 16, 8, T_I32));
        empty("block 差 1 条记录 → 空",
                StructLayout.guessFieldOffsets(Arrays.copyOf(vary, 16 * 7), 16, 8, T_I32));
        empty("空 block + count=1 → 空",
                StructLayout.guessFieldOffsets(new byte[0], 1, 1, T_I8));
        empty("空 block + count=4 → 空",
                StructLayout.guessFieldOffsets(new byte[0], 16, 4, T_I32));

        /* block 比 stride*count 长：尾巴忽略 → 结果与正好长度一致 */
        byte[] longer = Arrays.copyOf(vary, vary.length + 37);
        for (int i = vary.length; i < longer.length; i++) longer[i] = (byte) (i * 31);   // 尾巴里全是变化垃圾
        eqA("block 多 37 字节 → 仍 [0,4]",
                StructLayout.guessFieldOffsets(longer, 16, 8, T_I32), 0, 4);
        eqA("block 多 37 字节 i8 → 仍 [0,4,5]",
                StructLayout.guessFieldOffsets(longer, 16, 8, T_I8), 0, 4, 5);

        /* count 小于实际记录条数：只看前 count 条（后 4 条的差异不影响） */
        byte[] eight = new byte[16 * 8];
        for (int r = 0; r < 8; r++) {
            putI32(eight, r * 16, r);
            putI32(eight, r * 16 + 4, 0);          // 前 4 条全 0（常量），后 4 条才变化
            if (r >= 4) putI32(eight, r * 16 + 4, r);
        }
        eqA("count=4 只看前 4 条 → [0]（0x04 在前 4 条里还是常量）",
                StructLayout.guessFieldOffsets(eight, 16, 4, T_I32), 0);
        eqA("count=8 看全部 → [0,4]", StructLayout.guessFieldOffsets(eight, 16, 8, T_I32), 0, 4);
    }

    /* ---------------- 6. stride*count 溢出边界 ---------------- */

    private static void testOverflow() {
        byte[] small = new byte[64];

        /* count=Integer.MAX_VALUE：绝对不能 OOM / 不能抛异常，返回长度 0 */
        long t0 = System.nanoTime();
        empty("stride=16 count=MAX_VALUE → 空",
                StructLayout.guessFieldOffsets(small, 16, Integer.MAX_VALUE, T_I32));
        empty("stride=8 count=MAX_VALUE i64 → 空",
                StructLayout.guessFieldOffsets(small, 8, Integer.MAX_VALUE, T_I64));
        empty("stride=2 count=MAX_VALUE → 溢出 int → 空",
                StructLayout.guessFieldOffsets(small, 2, Integer.MAX_VALUE, T_I8));
        empty("stride=MAX_VALUE count=MAX_VALUE → 空",
                StructLayout.guessFieldOffsets(small, Integer.MAX_VALUE, Integer.MAX_VALUE, T_I8));
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        check("溢出分支在 1 秒内返回（实际 " + ms + " ms）", ms < 1000);

        /* int 乘法会回绕成 0 / 负数的组合：必须靠 long 乘法挡住（不能因为 block.length >= 负/0 就继续读） */
        empty("0x40000000*4 回绕成 0 → 空",
                StructLayout.guessFieldOffsets(small, 0x40000000, 4, T_I32));
        empty("0x20000000*8 回绕成 0 → 空",
                StructLayout.guessFieldOffsets(small, 0x20000000, 8, T_I64));
        empty("0x7FFFFFFF*2 回绕成 -2 → 空",
                StructLayout.guessFieldOffsets(small, 0x7FFFFFFF, 2, T_I8));
        empty("stride*count = MAX_VALUE+1 → 空",
                StructLayout.guessFieldOffsets(small, 0x40000000, 8, T_I32));
        empty("stride*count = MAX_VALUE（恰好不溢出但块太短）→ 空",
                StructLayout.guessFieldOffsets(small, 1, Integer.MAX_VALUE, T_I8));
        empty("stride*count = 2*MAX_VALUE 级别 → 空",
                StructLayout.guessFieldOffsets(small, 0x10000000, 32, T_I32));

        /* 边界内（不溢出）仍正常工作：stride=8 count=8 = 64 = block.length */
        byte[] b = new byte[64];
        for (int r = 0; r < 8; r++) putI32(b, r * 8 + 4, r * 3 + 1);
        eqA("stride=8 count=8 正好 64 字节 → [4]",
                StructLayout.guessFieldOffsets(b, 8, 8, T_I32), 4);
    }

    /* ---------------- 7. 位模式比较（不是 double 比较） ---------------- */

    private static void testBitPatternCompare() {
        /* i32 的 -1 与 1：位模式不同 → 变化 */
        byte[] a = new byte[16];
        putI32(a, 0, -1);          // 记录 0 的 0x00
        putI32(a, 8, 1);           // 记录 1 的 0x00；0x04 两条都是 0 → 常量
        eqA("i32 -1 vs 1 → [0]", StructLayout.guessFieldOffsets(a, 8, 2, T_I32), 0);

        /* f32 的 +0.0 与 -0.0：数值相等但位模式不同 → 算变化（比较按位模式） */
        byte[] z = new byte[16];
        putI32(z, 0, 0x00000000);        // 记录 0 的 0x00 = +0.0f
        putI32(z, 8, 0x80000000);        // 记录 1 的 0x00 = -0.0f；0x04 两条都是 +0.0f
        eqA("f32 +0.0 vs -0.0 位模式不同 → [0]",
                StructLayout.guessFieldOffsets(z, 8, 2, T_F32), 0);
        /* 按 i32 看也当然是变化 */
        eqA("同块 i32 0 vs 0x80000000 → [0]",
                StructLayout.guessFieldOffsets(z, 8, 2, T_I32), 0);
        /* 而 0x04 是两条都 +0.0 的常量位模式 → 不含 4 */
        check("f32 常量 +0.0 不算字段", !Arrays.equals(StructLayout.guessFieldOffsets(z, 8, 2, T_F32),
                new int[]{0, 4}));

        /* 高字节有垃圾但低字节不同 → 变化；全同 → 常量 */
        byte[] hb = new byte[16];
        putI32(hb, 0, 0x01000001);
        putI32(hb, 8, 0x01000001);
        empty("i32 高位含垃圾但两条相同 → 空",
                StructLayout.guessFieldOffsets(hb, 8, 2, T_I32));
    }

    /* ---------------- 8. describeRecord ---------------- */

    private static void testDescribeRecord() {
        /* i32：0x00=1 0x04=123（题目给的样例） */
        byte[] r1 = new byte[8];
        putI32(r1, 0, 1);
        putI32(r1, 4, 123);
        eq("i32 两条字段", StructLayout.describeRecord(r1, T_I32), "0x00=1 0x04=123");

        /* i8：有符号十进制 */
        eq("i8 4 字段", StructLayout.describeRecord(new byte[]{1, 2, 3, 4}, T_I8),
                "0x00=1 0x01=2 0x02=3 0x03=4");
        eq("i8 负数", StructLayout.describeRecord(new byte[]{-1, 127, -128, 0}, T_I8),
                "0x00=-1 0x01=127 0x02=-128 0x03=0");

        /* i16 小端 */
        byte[] r2 = new byte[4];
        putI16(r2, 0, 0x1234);
        putI16(r2, 2, -2);
        eq("i16 两条字段", StructLayout.describeRecord(r2, T_I16), "0x00=4660 0x02=-2");

        /* i32 负值 / 极值 */
        byte[] r3 = new byte[8];
        putI32(r3, 0, -1);
        putI32(r3, 4, Integer.MIN_VALUE);
        eq("i32 -1 / MIN_VALUE", StructLayout.describeRecord(r3, T_I32),
                "0x00=-1 0x04=-2147483648");
        byte[] r3b = new byte[8];
        putI32(r3b, 0, Integer.MAX_VALUE);
        putI32(r3b, 4, 0x7B);
        eq("i32 MAX_VALUE / 123", StructLayout.describeRecord(r3b, T_I32),
                "0x00=2147483647 0x04=123");

        /* i64：无精度损失的十进制 */
        byte[] r4 = new byte[16];
        putI64(r4, 0, 1234567890123L);
        putI64(r4, 8, Long.MIN_VALUE);
        eq("i64 两条字段", StructLayout.describeRecord(r4, T_I64),
                "0x00=1234567890123 0x08=-9223372036854775808");
        byte[] r4b = new byte[8];
        putI64(r4b, 0, -1L);
        eq("i64 -1", StructLayout.describeRecord(r4b, T_I64), "0x00=-1");

        /* f32 / f64：十进制浮点（ValueFormat 语义） */
        byte[] r5 = new byte[8];
        putI32(r5, 0, Float.floatToIntBits(1.5f));
        putI32(r5, 4, Float.floatToIntBits(0.1f));
        eq("f32 1.5 / 0.1", StructLayout.describeRecord(r5, T_F32), "0x00=1.5 0x04=0.1");
        byte[] r5b = new byte[4];
        putI32(r5b, 0, Float.floatToIntBits(-0.25f));
        eq("f32 -0.25", StructLayout.describeRecord(r5b, T_F32), "0x00=-0.25");
        byte[] r5c = new byte[4];
        putI32(r5c, 0, 0x7FC00000);
        eq("f32 NaN", StructLayout.describeRecord(r5c, T_F32), "0x00=NaN");
        byte[] r6 = new byte[16];
        putI64(r6, 0, Double.doubleToLongBits(-2.5));
        putI64(r6, 8, Double.doubleToLongBits(1e300));
        eq("f64 -2.5 / 1e300", StructLayout.describeRecord(r6, T_F64),
                "0x00=-2.5 0x08=1.0E300");

        /* 末尾不足一个字段的零头忽略 */
        byte[] r7 = new byte[6];
        putI32(r7, 0, 1);
        r7[4] = 9;
        r7[5] = 9;
        eq("i32 6 字节 → 只 1 个字段", StructLayout.describeRecord(r7, T_I32), "0x00=1");
        eq("i16 5 字节 → 2 个字段",
                StructLayout.describeRecord(new byte[]{1, 0, 2, 0, 9}, T_I16), "0x00=1 0x02=2");
        eq("i8 3 字节 → 3 个字段", StructLayout.describeRecord(new byte[]{7, 8, 9}, T_I8),
                "0x00=7 0x01=8 0x02=9");

        /* 长度 < size / 空 / null / type 非法 */
        eq("i32 3 字节 → \"\"", StructLayout.describeRecord(new byte[3], T_I32), "");
        eq("i32 空数组 → \"\"", StructLayout.describeRecord(new byte[0], T_I32), "");
        eq("i8 空数组 → \"\"", StructLayout.describeRecord(new byte[0], T_I8), "");
        eq("i64 7 字节 → \"\"", StructLayout.describeRecord(new byte[7], T_I64), "");
        eq("f32 3 字节 → \"\"", StructLayout.describeRecord(new byte[3], T_F32), "");
        eq("null + i32 → \"\"", StructLayout.describeRecord(null, T_I32), "");
        eq("null + i8 → \"\"", StructLayout.describeRecord(null, T_I8), "");
        eq("null + 非法 type → \"\"", StructLayout.describeRecord(null, 99), "");
        eq("type=-1 → \"\"", StructLayout.describeRecord(new byte[16], -1), "");
        eq("type=6 → \"\"", StructLayout.describeRecord(new byte[16], 6), "");
        eq("type=100 → \"\"", StructLayout.describeRecord(new byte[16], 100), "");

        /* 偏移到 3 位十六进制：0xFF、0x100 也要写对 */
        byte[] big = new byte[258];
        putI8(big, 0, 1);
        putI8(big, 255, 7);
        putI8(big, 257, 9);
        String s = StructLayout.describeRecord(big, T_I8);
        check("i8 258 字节前缀 = [0x00=1 0x01=0 ...]", s.startsWith("0x00=1 0x01=0 0x02=0 "));
        check("i8 258 字节结尾 = [... 0xFF=7 0x100=0 0x101=9]",
                s.endsWith(" 0xFF=7 0x100=0 0x101=9"));
        check("i8 258 字节字段数 = 258", s.split(" ").length == 258);

        /* 字段值里不含空格（整数），f32 负号正常 */
        String d = StructLayout.describeRecord(r1, T_I32);
        check("describeRecord 非空且无首尾空白", !d.isEmpty() && d.equals(d.trim()));

        /* 与 guessFieldOffsets 交叉：偏移串里的偏移集合 == 候选全集 */
        byte[] oneRec = new byte[16];
        putI32(oneRec, 0, 1);
        putI32(oneRec, 4, 1000);
        putI32(oneRec, 8, 0x11223344);
        putI32(oneRec, 12, 0);
        String sv = StructLayout.describeRecord(oneRec, T_I32);   // 一条 stride=16 的记录：4 个字段
        eq("16 字节 i32 记录 = 4 个字段", sv, "0x00=1 0x04=1000 0x08=287454020 0x0C=0");
    }

    public static void main(String[] args) {
        /* 类型编号契约 */
        eqI("T_I8=0", T_I8, 0);
        eqI("T_I16=1", T_I16, 1);
        eqI("T_I32=2", T_I32, 2);
        eqI("T_I64=3", T_I64, 3);
        eqI("T_F32=4", T_F32, 4);
        eqI("T_F64=5", T_F64, 5);

        testBasicVaryOnly04();
        testConstantAndSingle();
        testAllVary();
        testUnalignedStride();
        testIllegalArgs();
        testOverflow();
        testBitPatternCompare();
        testDescribeRecord();

        System.out.println("StructLayout 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
