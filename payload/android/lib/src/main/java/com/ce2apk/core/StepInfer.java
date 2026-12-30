package com.ce2apk.core;

import java.util.Arrays;

/**
 * 结构步长推断（M5 F-407，纯函数）：
 * 给定一堆候选地址（升序或乱序都行），猜「疑似 N 字节一条的结构」。
 *
 * 规则：
 *   1) null 或长度 < 3 → 0；
 *   2) 复制一份并升序排序（不动入参），取所有相邻差 d = a[i+1] - a[i]；
 *   3) 只统计 1 <= d <= 64 的差（重复地址 d==0、跨越大块 d>64 都忽略）；
 *   4) 出现次数最多的差为候选，且出现次数必须 >= 2，否则 → 0；
 *   5) 并列时：能被 4 整除的差优先，其次取较小的差。
 */
public final class StepInfer {
    private StepInfer() {}

    /** 可统计的步长范围上限。 */
    public static final int MAX_STEP = 64;

    /**
     * @param addrs 候选地址（至少 3 个才有意义）
     * @return 推断出的步长（1..64；常见对齐值 4/8/12/16/20/24/32/64…）；推不出来返回 0
     */
    public static int infer(long[] addrs) {
        if (addrs == null || addrs.length < 3) return 0;

        long[] a = addrs.clone();
        Arrays.sort(a);

        int[] count = new int[MAX_STEP + 1];
        for (int i = 0; i + 1 < a.length; i++) {
            long d = a[i + 1] - a[i];
            if (d >= 1 && d <= MAX_STEP) count[(int) d]++;
        }

        int best = 0;
        int bestCount = 0;
        for (int d = 1; d <= MAX_STEP; d++) {
            int c = count[d];
            if (c < 2) continue;
            if (c > bestCount) {
                best = d;
                bestCount = c;
            } else if (c == bestCount && best != 0) {
                boolean dAligned = (d % 4) == 0;
                boolean bestAligned = (best % 4) == 0;
                if (dAligned && !bestAligned) best = d;
                /* 同属对齐或同属非对齐：d 升序遍历，best 已是较小者 */
            }
        }
        return best;
    }
}
