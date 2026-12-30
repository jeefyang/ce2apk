package com.ce2apk.core;

import java.util.Arrays;

/**
 * StepInfer 主机自测（纯 Java，不碰 JNI）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `StepInfer 自测：N 通过 / 0 失败`。
 */
public final class StepInferTest {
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

    /** 等差地址序列：[start, start+step, ...] 共 n 个 */
    private static long[] seq(long start, long step, int n) {
        long[] a = new long[n];
        for (int i = 0; i < n; i++) a[i] = start + step * i;
        return a;
    }

    private static void infer(String name, long[] addrs, int exp) {
        eqI(name, StepInfer.infer(addrs), exp);
    }

    /* ---------------- 1. 基本：等差 8 / 16 / 4 ---------------- */

    private static void testBasicSteps() {
        infer("等差 8（4 个）", new long[]{0x100, 0x108, 0x110, 0x118}, 8);
        infer("等差 8（3 个，差出现 2 次）", new long[]{0x200, 0x208, 0x210}, 8);
        infer("等差 8（8 个）", seq(0x1000, 8, 8), 8);
        infer("等差 16", new long[]{0x100, 0x110, 0x120, 0x130, 0x140}, 16);
        infer("等差 16（3 个）", new long[]{0x400, 0x410, 0x420}, 16);
        infer("等差 4", new long[]{0x10, 0x14, 0x18, 0x1C}, 4);
        infer("等差 4（3 个）", new long[]{0x10, 0x14, 0x18}, 4);
        infer("等差 12", new long[]{0x0, 0xC, 0x18, 0x24}, 12);
        infer("等差 20", new long[]{0x0, 0x14, 0x28, 0x3C}, 20);
        infer("等差 24", new long[]{0x0, 0x18, 0x30, 0x48}, 24);
        infer("等差 32", new long[]{0x800, 0x820, 0x840, 0x860}, 32);
        infer("等差 1（最小值）", new long[]{0x0, 0x1, 0x2, 0x3}, 1);
        infer("等差 64（上边界）", new long[]{0x0, 0x40, 0x80, 0xC0}, 64);
        infer("等差 2", new long[]{0x0, 0x2, 0x4, 0x6}, 2);
        infer("等差 6（非 4 倍数）", new long[]{0x0, 0x6, 0xC, 0x12}, 6);
        infer("等差 8 从大地址起", new long[]{0x7F0000100000L, 0x7F0000100008L,
                0x7F0000100010L, 0x7F0000100018L}, 8);
        infer("1000 个等差 16 的大数组", seq(0x10000, 16, 1000), 16);
        infer("100 个等差 24 的大数组", seq(0x2000, 24, 100), 24);
    }

    /* ---------------- 2. 乱序输入（先排序） ---------------- */

    private static void testUnsorted() {
        infer("乱序 [32,0,16,48]", new long[]{32, 0, 16, 48}, 16);
        infer("乱序 [24,8,0,16]", new long[]{24, 8, 0, 16}, 8);
        infer("乱序 [0x1C,0x10,0x14,0x18]", new long[]{0x1C, 0x10, 0x14, 0x18}, 4);
        infer("乱序 [3,2,1,0]", new long[]{3, 2, 1, 0}, 1);
        infer("乱序 [9,1,5,13]", new long[]{9, 1, 5, 13}, 4);
        infer("乱序 [0x124,0x100,0x112,0x136,0x148]",
                new long[]{0x124, 0x100, 0x112, 0x136, 0x148}, 0x12);
        infer("乱序 100 个等差 32", shuffle(seq(0x1000, 32, 100)), 32);
        infer("乱序 50 个等差 12", shuffle(seq(0x200, 12, 50)), 12);
        /* 升序与降序结果必须一致 */
        eqI("升序/降序一致 16", StepInfer.infer(new long[]{0x10, 0x20, 0x30, 0x40}),
                StepInfer.infer(new long[]{0x40, 0x30, 0x20, 0x10}));
    }

    /** 固定可复现的洗牌（不用 Random，避免随机源导致的不确定性） */
    private static long[] shuffle(long[] src) {
        long[] a = src.clone();
        int n = a.length;
        for (int i = 0; i < n; i++) {
            int j = (int) (((long) i * 7919 + 13) % n);
            long t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
        return a;
    }

    /* ---------------- 3. 退化输入 → 0 ---------------- */

    private static void testDegenerate() {
        eqI("null → 0", StepInfer.infer(null), 0);
        eqI("长度 0 → 0", StepInfer.infer(new long[0]), 0);
        eqI("长度 1 → 0", StepInfer.infer(new long[]{0x100}), 0);
        eqI("长度 2 → 0", StepInfer.infer(new long[]{0x100, 0x108}), 0);
        eqI("长度 2 相同 → 0", StepInfer.infer(new long[]{0x100, 0x100}), 0);
        eqI("全相同地址（3 个）→ 0", StepInfer.infer(new long[]{7, 7, 7}), 0);
        eqI("全相同地址（10 个）→ 0", StepInfer.infer(new long[]{5, 5, 5, 5, 5, 5, 5, 5, 5, 5}), 0);
        eqI("零地址 3 个 → 0", StepInfer.infer(new long[]{0, 0, 0}), 0);

        /* 差 > 64 → 0 */
        eqI("差 65∴被忽略（3 个）", StepInfer.infer(new long[]{0, 65, 130}), 0);
        eqI("差 100（3 个）→ 0", StepInfer.infer(new long[]{0, 100, 200}), 0);
        eqI("差 100（4 个）→ 0", StepInfer.infer(new long[]{0, 100, 200, 300}), 0);
        eqI("差 1000（4 个）→ 0", StepInfer.infer(new long[]{0, 1000, 2000, 3000}), 0);
        eqI("差 128 → 0", StepInfer.infer(new long[]{0, 128, 256, 384}), 0);
        eqI("差 4*1024 → 0", StepInfer.infer(new long[]{0, 4096, 8192, 12288}), 0);
        eqI("差 64 与 128 混合（只剩 64 出现 1 次）→ 0",
                StepInfer.infer(new long[]{0, 64, 192}), 0);

        /* 单一差只出现 1 次 → 0 */
        eqI("单一差只出现 1 次 [0,8,100] → 0", StepInfer.infer(new long[]{0, 8, 100}), 0);
        eqI("两个差各 1 次 [0,8,20] → 0", StepInfer.infer(new long[]{0, 8, 20}), 0);
        eqI("三个差各 1 次 [0,5,12,20] → 0", StepInfer.infer(new long[]{0, 5, 12, 20}), 0);
        eqI("被忽略的差占了多数 [0,8,200,400,600] → 0",
                StepInfer.infer(new long[]{0, 8, 200, 400, 600}), 0);
    }

    /* ---------------- 4. 并列差：4 的倍数优先、再取小的 ---------------- */

    private static void testTies() {
        /* 差 6 与 12 各 2 次：12 是 4 的倍数 → 12 */
        infer("并列 6 vs 12：4 倍数优先", new long[]{0, 6, 12, 24, 36}, 12);
        /* 差 5 与 8 各 2 次：8 是 4 的倍数 → 8 */
        infer("并列 5 vs 8：4 倍数优先", new long[]{0, 5, 10, 18, 26}, 8);
        /* 差 7 与 12 各 2 次：12 是 4 的倍数 → 12 */
        infer("并列 7 vs 12：4 倍数优先", new long[]{0, 7, 14, 26, 38}, 12);
        /* 差 10 与 16 各 2 次：16 是 4 的倍数 → 16 */
        infer("并列 10 vs 16：4 倍数优先", new long[]{0, 10, 20, 36, 52}, 16);
        /* 差 6 与 4 各 2 次：4 既是 4 倍数也更小 → 4 */
        infer("并列 6 vs 4：取 4", new long[]{0, 6, 12, 16, 20}, 4);
        /* 差 4 与 8 各 2 次：都是 4 倍数 → 取较小 4 */
        infer("并列 4 vs 8（同为 4 倍数）：取 4", new long[]{0, 4, 8, 16, 24}, 4);
        /* 差 16 与 20 各 2 次：都是 4 倍数 → 取较小 16 */
        infer("并列 16 vs 20（同为 4 倍数）：取 16", new long[]{0, 16, 32, 52, 72}, 16);
        /* 差 5 与 7 各 2 次：都不是 4 倍数 → 取较小 5 */
        infer("并列 5 vs 7（都非 4 倍数）：取 5", new long[]{0, 5, 10, 17, 24}, 5);
        /* 差 3 与 9 各 2 次：都不是 4 倍数 → 取较小 3 */
        infer("并列 3 vs 9（都非 4 倍数）：取 3", new long[]{0, 3, 6, 15, 24}, 3);
        /* 差 5、7、12 各 2 次：唯一 4 倍数 12 → 12 */
        infer("三方并列 5/7/12：取 12", new long[]{0, 5, 10, 17, 24, 36, 48}, 12);
        /* 多数派胜过 4 倍数：差 6 出现 3 次，差 12 出现 2 次 → 6 */
        infer("多数派 6(3 次) 胜过 12(2 次)", new long[]{0, 6, 12, 18, 30, 42}, 6);
        /* 差 8 出现 4 次，差 4 出现 2 次 → 8 */
        infer("多数派 8(4 次) 胜过 4(2 次)", new long[]{0, 8, 16, 24, 32, 36, 40}, 8);
    }

    /* ---------------- 5. 重复地址 / 夹杂噪声 ---------------- */

    private static void testNoiseAndDuplicates() {
        /* 重复地址产生 d=0（不计入），剩下的 8 出现 3 次 → 8 */
        infer("重复地址 [0,8,8,16,24] → 8", new long[]{0, 8, 8, 16, 24}, 8);
        infer("重复地址 [0,8,8,8,16] → 8", new long[]{0, 8, 8, 8, 16}, 8);
        infer("重复地址 [16,0,16,8,8,24] 乱序 → 8", new long[]{16, 0, 16, 8, 8, 24}, 8);
        /* 夹杂一条大跳跃：8 出现 3 次，跳跃差 1000 被忽略 → 8 */
        infer("夹杂大跳跃 [0,8,16,24,1024] → 8", new long[]{0, 8, 16, 24, 1024}, 8);
        /* 结构体内点数：20 字节一组，每组两个地址相差 4，组间差 16 → 4 与 16 并列（同为 4 倍数）取较小 4 */
        infer("嵌套 4 与 16：并列同为 4 倍数 → 4", new long[]{0, 4, 20, 24, 40, 44, 60}, 4);
        /* 只有 8 稳定重复，另有一个孤立小差 */
        infer("孤立小差 [0,8,16,24,28] → 8", new long[]{0, 8, 16, 24, 28}, 8);
    }

    /* ---------------- 6. 纯函数契约：不改入参 ---------------- */

    private static void testPure() {
        long[] in = {24, 0, 16, 8};
        long[] copy = in.clone();
        int r = StepInfer.infer(in);
        eqI("乱序推测结果 8", r, 8);
        check("不改入参（内容与顺序都不变）", Arrays.equals(in, copy));
        check("不改入参（同一引用仍是乱序）", in[0] == 24 && in[1] == 0 && in[2] == 16 && in[3] == 8);

        long[] in2 = {0, 8, 16};
        eqI("连续调用两次结果一致 1", StepInfer.infer(in2), StepInfer.infer(in2));
        eqI("连续调用结果 8", StepInfer.infer(in2), 8);

        /* 极端地址：Long.MIN / 0 / Long.MAX 差值会溢出，不应炸也不应误判 */
        eqI("极端地址 [MIN,0,MAX] → 0",
                StepInfer.infer(new long[]{Long.MIN_VALUE, 0L, Long.MAX_VALUE}), 0);
        infer("靠近 Long.MAX 的小步长 16",
                new long[]{Long.MAX_VALUE - 48, Long.MAX_VALUE - 32, Long.MAX_VALUE - 16}, 16);
        infer("负地址等差 8", new long[]{-0x100, -0xF8, -0xF0, -0xE8}, 8);
    }

    public static void main(String[] args) {
        testBasicSteps();
        testUnsorted();
        testDegenerate();
        testTies();
        testNoiseAndDuplicates();
        testPure();

        System.out.println("StepInfer 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
