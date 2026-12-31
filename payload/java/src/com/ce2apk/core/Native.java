package com.ce2apk.core;

/**
 * JNI 桥（libutil.so）。M1 契约 —— 三个子任务都按这份签名写，不要改已定签名。
 */
public final class Native {
    private Native() {}

    /* 类型编号（与 core/c 的 CE2_TYPE_* 一致） */
    public static final int T_I8 = 0, T_I16 = 1, T_I32 = 2, T_I64 = 3, T_F32 = 4, T_F64 = 5;
    /* 新增联合类型常量（首次扫描自动覆盖 i16 / i32 / f32） */
    public static final int T_ALL = 6;
    /* 首次扫描模式 */
    public static final int M_EXACT = 0, M_GT = 1, M_LT = 2, M_BETWEEN = 3, M_UNKNOWN = 4;
    /* 再次扫描模式 */
    public static final int M_CHANGED = 5, M_SAME = 6, M_UP = 7, M_DOWN = 8, M_INC_BY = 9, M_DEC_BY = 10;
    /* 新增扫描模式：XOR 异或加密精确扫描（仅支持整数类型 T_I8..T_I64） */
    public static final int M_XOR_EXACT = 11;

    /* 扫描范围模式 */
    public static final int SCOPE_ALL = 0;        // 全部可扫描区（rw-p / rw-s，原有默认行为）
    public static final int SCOPE_ANON_HEAP = 1;  // 仅匿名/堆/共享内存（排除 dalvik / WebView / .so / .dex / GPU / dmabuf / jit-cache）
    public static final int SCOPE_RANGE = 2;      // 仅扫描 [rangeStart, rangeEnd) 闭开区间（单块 Region / 模拟器 RAM）
    public static final int SCOPE_EMU_SMALL = 3;  // 仅匿名/堆/共享内存且 32KB..512KB（GBA / GBC / SFC / MD）
    public static final int SCOPE_EMU_MED = 4;    // 仅匿名/堆/共享内存且 1MB..8MB（PS1 / NDS / N64）
    public static final int SCOPE_EMU_LARGE = 5;  // 仅匿名/堆/共享内存且 16MB..64MB（DC / GC / PSP / PS2 / Wii / 3DS）

    /* 最近一次扫描错误码（lastScanError() 返回） */
    public static final int ERR_NONE = 0;
    public static final int ERR_BUSY = 1;
    public static final int ERR_HIT_LIMIT = 2;
    public static final int ERR_CANCELLED = 3;
    public static final int ERR_INVALID = 4;
    public static final int ERR_OOM = 5;
    public static final int ERR_EMPTY_RANGE = 6;

    /* 冻结比较模式 */
    public static final int FREEZE_EQ = 0;   // 锁定等于目标值（原默认行为）
    public static final int FREEZE_GTE = 1;  // 只增不减（当前值 < target 时回写 target）
    public static final int FREEZE_LTE = 2;  // 只减不增（当前值 > target 时回写 target）

    public static native int ping();
    public static native String[] scannableMaps();
    public static native int selfTest();

    /* ---------- M1 扫描会话（单会话，全局一份状态） ---------- */

    /**
     * 首次扫描：扫 /proc/self/maps 里全部可扫区域（rw-p / rw-s）。
     * @return 候选数（>=0）；-1 = 出错 / 内存不够
     */
    public static native long scanFirst(int type, int align, int mode, double v1, double v2);

    /** 再次扫描：在当前候选上做 CHANGED/SAME/UP/DOWN/INC_BY/DEC_BY/EXACT/XOR_EXACT。返回候选数，-1 出错 */
    public static native long scanNext(int mode, double v1);

    /**
     * 再次扫描范围过滤（用于浮点近似范围如 12.3 -> [12.25, 12.35]，支持单一类型及 T_ALL）。
     * @return 候选数（>=0）；-1 出错
     */
    public static native long scanNextBetween(double low, double high);

    /** 当前候选数 */
    public static native long resultCount();

    /** 取 [from, from+count) 的候选地址（绝对地址）。返回长度 = 实际取到的数量 */
    public static native long[] resultAddrs(int from, int count);

    /**
     * 返回候选集中下标 index 处的实际数值类型（T_I8..T_F64）。
     * 单一类型扫描时返回会话类型；T_ALL 联合扫描时返回该命中对应的精确类型（T_I16 / T_I32 / T_F32）。
     * 越界返回 -1。
     */
    public static native int resultTypeAt(int index);

    /**
     * 批量返回 [from, from+count) 的候选类型数组（与 resultAddrs 一一对应，供虚拟化列表整页拉取）。
     */
    public static native int[] resultTypes(int from, int count);

    /** 读原始位模式（按 type 解释：整数是有符号补码，f32/f64 是 IEEE 位模式） */
    public static native long readRaw(long addr, int type);

    /** 写值：1 = 成功且回读一致；0 = 被拒（越界 / 溢出 / 整数收到小数 / 地址不可写） */
    public static native int write(long addr, int type, double value);

    /** 清空候选 */
    public static native void clear();

    /* ---------- 扫描范围与 Region 查询 ---------- */

    /**
     * 设置后续扫描范围（线程安全，对下一次 scanFirst / scanFirstBytes 生效；
     * scanNext 遵循当前候选集地址）。
     * scope == SCOPE_RANGE 时要求 rangeStart < rangeEnd；非法参数返回 0，成功返回 1。
     */
    public static native int setScanScope(int scope, long rangeStart, long rangeEnd);

    /** 返回最近一次扫描的错误码（ERR_* 常量）。成功扫描后重置为 ERR_NONE。 */
    public static native int lastScanError();

    /**
     * 查询给定地址所在的 /proc/self/maps 区间，格式与 scannableMaps() 一致：
     * "start-end perms name"（如 "7742340000-7742380000 rw-p "）。
     * 未命中或不可扫描返回空串 ""。
     */
    public static native String regionForAddr(long addr);

    /* ---------- XOR 加密扫描会话查询 ---------- */

    /** 当前候选会话是否处于 XOR 加密扫描模式（由 M_XOR_EXACT 首次扫描建立，clear 后重置为 false）。 */
    public static native boolean scanXorActive();

    /**
     * 当前 XOR 会话最近一次输入的明文数值（用于展示/计算）。
     * 非 XOR 模式返回 0。
     */
    public static native long scanXorPlain();

    /**
     * 当前 XOR 会话已经历的再次扫描轮数（0 = 刚首次扫描，密钥尚未收窄；>=1 = 已做过 XOR 差值过滤）。
     */
    public static native int scanXorRound();

    /**
     * 返回当前候选集中下标 index 处命中的反推 XOR 密钥：
     * key = (stored_raw_at_last_match ^ scanXorPlain()) & type_mask。
     * 下标越界或非 XOR 模式返回 0。
     */
    public static native long scanXorKeyAt(int index);

    /**
     * 按地址查反推 XOR 密钥（二分查找 current.hits），便于按页加载或地址表获取；
     * 找不到或非 XOR 模式返回 0。
     */
    public static native long scanXorKeyForAddr(long addr);

    /* ---------- M2：冻结 / 字节级读写 / 地址有效性 ---------- */

    /**
     * 冻结一个地址：native 后台线程周期性把它写回 value。
     * @return 1 成功；0 被拒（地址不可写 / 类型非法）
     */
    public static native int freeze(long addr, int type, double value);

    public static native int freezeLong(long addr, int type, long value);

    /**
     * 增强冻结（整数）：
     * - mode: FREEZE_EQ / FREEZE_GTE / FREEZE_LTE
     * - xorActive: true 表示内存存的是 plain ^ xorKey（回写时写入 (plainValue ^ xorKey) & mask，
     *   比较 GTE/LTE 时先把当前内存 raw ^ xorKey 还原成有符号明文再与 plainValue 比较）。
     * @return 1 成功；0 被拒
     */
    public static native int freezeExLong(long addr, int type, long plainValue, int mode, boolean xorActive, long xorKey);

    /**
     * 增强冻结（浮点 / double）：支持 FREEZE_EQ / FREEZE_GTE / FREEZE_LTE（不支持 XOR）。
     * @return 1 成功；0 被拒
     */
    public static native int freezeExDouble(long addr, int type, double value, int mode);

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

    /* ---------- v0.8.6：地址搬家自动重追（邻域指纹）+ 1 级指针扫描 ---------- */

    /**
     * 在目标区间内通过前后上下文指纹重定位“搬家”后的地址（如 GBA 绿宝石 SaveBlock1 ASLR、单机动态堆重分配）。
     *
     * @param oldAddr      旧地址（绝对地址）
     * @param elemSize     目标数值宽度（1/2/4/8 字节，匹配时跳过这 elemSize 字节本身）
     * @param pre          oldAddr 之前的上下文原始字节（建议 16 字节，可为 null/空）
     * @param post         oldAddr + elemSize 之后的上下文原始字节（建议 16 字节，可为 null/空）
     * @param expectedRaw  最后一次已知的目标原始位模式（小端，用于加权匹配，如改完 88 后的密文）
     * @param hasExpected  是否启用 expectedRaw 加权
     * @param searchStart  搜索范围起始地址；若 searchStart == 0 && searchEnd == 0，
     *                     native 自动查找 oldAddr 当前所属的 /proc/self/maps 可扫描 Region（单块上限 4MB，超大块取 oldAddr ± 2MB）
     * @param searchEnd    搜索范围结束地址（不含）
     * @return 最佳匹配的新绝对地址；若 oldAddr 本身指纹完好且无更优解可返回 oldAddr；未找到高置信匹配返回 0L
     */
    public static native long relocateByAnchor(
            long oldAddr,
            int elemSize,
            byte[] pre,
            byte[] post,
            long expectedRaw,
            boolean hasExpected,
            long searchStart,
            long searchEnd
    );

    /**
     * 检查 oldAddr 当前上下文指纹是否仍然匹配（用于快速判断是否发生了“搬家/释放”，零全区扫描）。
     *
     * @return true = 上下文仍高度一致（未搬家）；false = 上下文已变化/不可读（疑似搬家或失效）
     */
    public static native boolean verifyAnchor(
            long oldAddr,
            int elemSize,
            byte[] pre,
            byte[] post
    );

    /**
     * 1 级指针扫描（服务原生 C++/Unity/Godot 单机动态地址）：
     * 扫描当前可读写匿名/堆内存，寻找 8 字节对齐的指针值 ptrVal，满足
     *   0 <= (targetAddr - ptrVal) <= maxOffset（无符号比较）。
     *
     * @param targetAddr 目标绝对地址
     * @param maxOffset  最大正偏移（如 4096，上限 65536）
     * @param maxResults 最多返回条数（如 32，上限 128）
     * @return 扁平 long[] 数组，每 2 个元素一组：[ptrAddr0, offset0, ptrAddr1, offset1, ...]；无结果或出错返回空数组
     */
    public static native long[] scanPointersTo(long targetAddr, int maxOffset, int maxResults);

    /* ---------- v0.8.6 Wave 3：大端序 + 多层撤销 + 首/上值对比 + IL2CPP 类/字段枚举 ---------- */

    /** 开关大端序模式（2B/4B/8B 整数与浮点自动字节序翻转，覆盖 MD/N64/GC/Wii 等大端模拟器）。 */
    public static native void setBigEndian(boolean enabled);

    /** 查询当前是否为大端序模式。 */
    public static native boolean isBigEndian();

    /** 返回当前可撤销的扫描层数（0..8）。 */
    public static native int scanUndoDepth();

    /**
     * 批量返回 [from, from+count) 候选的「上一轮扫描值」原始位模式（已按当前字节序解码）；
     * 无效范围返回空数组。
     */
    public static native long[] resultPrevRaws(int from, int count);

    /**
     * 批量返回 [from, from+count) 候选的「首次扫描值」原始位模式（若当前会话保留了首值）；
     * 无首值记录或越界返回空数组。
     */
    public static native long[] resultFirstRaws(int from, int count);

    /**
     * Unity IL2CPP 类与字段枚举（F-1002，纯 dlsym 动态探测，非 IL2CPP 进程安全返回空数组）：
     * 按 keyword（不区分大小写，空串列出前 maxResults 个）搜索类，每条格式：
     *   "Namespace.ClassName|fieldA:+0x10;fieldB:+0x18"
     */
    public static native String[] il2cppSearchClasses(String keyword, int maxResults);

    /* ---------- 安全兜底 ---------- */

    /**
     * 信号兜底（docs/03 并发铁律 4）：SIGSEGV/SIGBUS handler 是否已装好（sigaltstack + 链回原 handler）。
     * 只是状态查询，供诊断日志用。
     */
    public static native boolean sigGuard();
}
