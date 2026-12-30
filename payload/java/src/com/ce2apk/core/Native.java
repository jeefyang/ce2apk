package com.ce2apk.core;

/**
 * JNI 桥（libutil.so）。M1 契约 —— 三个子任务都按这份签名写，不要改已定签名。
 */
public final class Native {
    private Native() {}

    /* 类型编号（与 core/c 的 CE2_TYPE_* 一致） */
    public static final int T_I8 = 0, T_I16 = 1, T_I32 = 2, T_I64 = 3, T_F32 = 4, T_F64 = 5;
    /* 首次扫描模式 */
    public static final int M_EXACT = 0, M_GT = 1, M_LT = 2, M_BETWEEN = 3, M_UNKNOWN = 4;
    /* 再次扫描模式 */
    public static final int M_CHANGED = 5, M_SAME = 6, M_UP = 7, M_DOWN = 8, M_INC_BY = 9, M_DEC_BY = 10;

    public static native int ping();
    public static native String[] scannableMaps();
    public static native int selfTest();

    /* ---------- M1 扫描会话（单会话，全局一份状态） ---------- */

    /**
     * 首次扫描：扫 /proc/self/maps 里全部可扫区域（rw-p / rw-s）。
     * @return 候选数（>=0）；-1 = 出错 / 内存不够
     */
    public static native long scanFirst(int type, int align, int mode, double v1, double v2);

    /** 再次扫描：在当前候选上做 CHANGED/SAME/UP/DOWN/INC_BY/DEC_BY/EXACT。返回候选数，-1 出错 */
    public static native long scanNext(int mode, double v1);

    /** 当前候选数 */
    public static native long resultCount();

    /** 取 [from, from+count) 的候选地址（绝对地址）。返回长度 = 实际取到的数量 */
    public static native long[] resultAddrs(int from, int count);

    /** 读原始位模式（按 type 解释：整数是有符号补码，f32/f64 是 IEEE 位模式） */
    public static native long readRaw(long addr, int type);

    /** 写值：1 = 成功且回读一致；0 = 被拒（越界 / 溢出 / 整数收到小数 / 地址不可写） */
    public static native int write(long addr, int type, double value);

    /** 清空候选 */
    public static native void clear();

    /* ---------- M2：冻结 / 字节级读写 / 地址有效性 ---------- */

    /**
     * 冻结一个地址：native 后台线程周期性把它写回 value。
     * @return 1 成功；0 被拒（地址不可写 / 类型非法）
     */
    public static native int freeze(long addr, int type, double value);

    public static native int freezeLong(long addr, int type, long value);

    /** 取消一个地址的冻结：1 = 确实解掉了一条，0 = 本来就没冻 */
    public static native int unfreeze(long addr);

    /** 解掉全部冻结 */
    public static native void unfreezeAll();

    /** 当前冻结条数 */
    public static native int frozenCount();

    /**
     * 读连续字节（hex 视图用）。
     * @return 读到的字节；地址不在任何已映射区域内时返回 null（不要崩）
     */
    public static native byte[] readBytes(long addr, int len);

    /**
     * 写连续字节（hex 视图改单字节 / 改多字节用）。
     * @return 1 成功且回读一致；0 被拒（地址不可写 / len 非法）
     */
    public static native int writeBytes(long addr, byte[] data);

    /** 这个地址是不是落在当前 /proc/self/maps 的可读区域里 */
    public static native boolean isMapped(long addr);

    /* ---------- M3：探针 ---------- */

    /**
     * 启动一次探针（异步，立即返回）：
     *   读原值 → 写哨兵（原值+1，禁用 NaN/极值）→ 1ms 采样 durationMs → 尽力恢复原值。
     * @return 1 启动成功；0 失败（已有探针在跑 / 地址不可写 / 类型非法）
     */
    public static native int probeStart(long addr, int type, int durationMs);

    /** 取消正在跑的探针（会尽力恢复原值）：1 有在跑的，0 没在跑 */
    public static native int probeCancel();

    public static native boolean probeRunning();

    /**
     * 取最近一次探针的结论串；没有结果返回 null。
     * 格式（key=value，分号分隔，顺序不保证）：
     *   verdict=STABLE|REFILL_PER_FRAME|REFILL_PERIODIC|REFILL_OTHER|INSUFFICIENT|RESTORE_FAILED
     *   periodMs=<int> changes=<int> samples=<int> orig=<long> sentinel=<long> elapsedMs=<int> restore=ok|fail
     * 解析交给 com.ce2apk.core.ProbeResult.parse(String)。
     */
    public static native String probeResult();

    /* ---------- M4/M5：字节搜索 / 撤销 / 进度 / 取消 ---------- */

    /**
     * 字节序列搜索（步长 1，不分对齐）：
     *   pat.length == mask.length；mask[i]==0 表示这一字节通配（??），非 0 表示必须等于 pat[i]。
     * @return 候选数（>=0）；-1 出错（参数非法 / OOM）
     */
    public static native long scanFirstBytes(byte[] pat, byte[] mask);

    /** 撤销上一次扫描（一层）：1 成功；0 没有可撤的 */
    public static native int scanUndo();

    /** 取消正在跑的扫描：1 = 确实取消了一个，0 = 当前没在扫 */
    public static native int scanCancel();

    /** 扫描进度 0..100；当前没有扫描在跑返回 -1 */
    public static native int scanProgress();

    /* ---------- M8：精确 64 位整数传参（绕开 double 的 2^53 精度损失） ---------- */

    /** 同 scanFirst，但整数参数用 long 传（i64 精确） */
    public static native long scanFirstLong(int type, int align, int mode, long v1, long v2);

    /** 同 scanNext，整数参数用 long 传 */
    public static native long scanNextLong(int mode, long v1);

    /** 同 write，整数类型用 long 精确写 */
    public static native int writeLong(long addr, int type, long value);

    /* ---------- M8：IL2CPP 探测 / 快照 ---------- */

    /**
     * IL2CPP 探测（F-206）：dlsym 查 il2cpp_* 符号。
     * @return 找到时返回形如 "il2cpp" 或符号名拼接串（非空）；不是 Unity IL2CPP → 空串 ""
     */
    public static native String il2cppProbe();

    /**
     * 快照：把当前候选集（地址 + 原始值）写到一个文件（mmap，全零页留洞不落盘）。
     * @return 写出的条目数；失败返回 -1
     */
    public static native long snapshotSave(String path);

    /**
     * 快照：从文件载入候选集（替换当前候选），供「再次扫描」对比。
     * @return 载入条目数；失败返回 -1
     */
    public static native long snapshotLoad(String path);

    /* ---------- 安全兜底 ---------- */

    /**
     * 信号兜底（docs/03 并发铁律 4）：SIGSEGV/SIGBUS handler 是否已装好（sigaltstack + 链回原 handler）。
     * 只是状态查询，供诊断日志用。
     */
    public static native boolean sigGuard();
}
