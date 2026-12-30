package com.ce2apk.core;

import java.util.Arrays;
import java.util.Locale;

/**
 * 结构体视图的纯 Java 辅助（M8）：从一段连续的记录块里猜「哪些偏移是真正的字段」。
 *
 * 输入：一个 byte[] 块，里面连续放了 count 条记录，每条 stride 字节（小端）。
 * 规则：
 *   - 候选偏移：0, typeSize, 2*typeSize, ... 直到 < stride
 *   - 对每个候选偏移，读 count 条记录里该位置的值（按 type 解释）：
 *       全部相同 → 常量（可能是填充/静态值）→ 不算字段
 *       有不同   → 变化（是真字段）→ 算字段
 *   - 返回全部「变化」的偏移（升序）；没有 → 长度 0 的数组
 *   - 参数非法（block 太短、stride<=0、count<=0、type 非法）→ 长度 0 的数组
 *
 * <h3>实现细节（契约，测试按此断言）</h3>
 * <ul>
 *   <li>type 字节数：i8=1、i16=2、i32=4、i64=8、f32=4、f64=8（下标即 {@link Native#T_I8}..{@link Native#T_F64}，0..5）。
 *       其它 type 一律非法，返回长度 0 的数组（不抛异常）。</li>
 *   <li>「读一条记录某偏移的值」= 按小端取该记录内 {@code off..off+size} 的字节，得到按位宽截断的无符号位模式；
 *       比较用的是<b>原始位模式</b>（不是 double）——f32/f64 的 -0.0 与 +0.0、不同的 NaN 位模式都算「不同」。</li>
 *   <li><b>跨记录的候选偏移不算字段</b>：只有 {@code off + size <= stride} 的候选才会被求值。
 *       例如 stride=6、type=i32（size=4）：候选列表本来是 0、4，但 off=4 需要字节 4..7，
 *       而一条记录只有 6 字节（读到记录外，最后一条还会越过块的末尾），所以 off=4 直接跳过，只评估 off=0。
 *       这条规则保证永远不会读越界（既不越出记录，也不越出 block）。</li>
 *   <li>块比 {@code stride*count} 长时，多出来的尾巴被忽略（只读 count 条记录）。</li>
 *   <li>{@code (long)stride*count > Integer.MAX_VALUE}（即 int 溢出）→ 长度 0 的数组，且不做任何大数组分配
 *       （count=Integer.MAX_VALUE 也不会 OOM）。</li>
 * </ul>
 *
 * <h3>describeRecord 的格式</h3>
 * 把一条记录按 type 的字节数切成字段，从左到右每个字段写成 {@code 0xOFF=值}，字段之间一个空格：
 * <pre>
 *   0x00=1 0x04=123
 * </pre>
 * <ul>
 *   <li>{@code OFF} = 该字段在记录内的字节偏移，十六进制大写、至少 2 位、带 {@code 0x} 前缀（偏移 ≥ 256 时自然变长，如 {@code 0x100}）。</li>
 *   <li>{@code 值} = {@link ValueFormat#format(long, int, boolean)} 在 hexMode=false 下的十进制结果：
 *       整数是有符号十进制（i8 的 0xFF 显示 {@code -1}），f32/f64 用 {@code Float.toString} / {@code Double.toString}
 *       （0.1f 显示 {@code 0.1}；NaN 显示 {@code NaN}）。</li>
 *   <li>末尾不足一个字段的零头字节忽略（如 i32 的 6 字节记录只输出一个字段）。</li>
 *   <li>{@code record == null}、{@code record.length < size}、type 非法（不在 0..5）、record 为空数组 → 返回 {@code ""}。</li>
 * </ul>
 */
public final class StructLayout {
    private StructLayout() {}

    /** 共享的空结果（不可变用途；调用方改不到长度，别往里写东西即可） */
    private static final int[] NO_OFFSETS = new int[0];

    /** 候选结果缓冲的初始容量 */
    private static final int INITIAL_CAP = 16;

    /** 类型的字节数；非法 type 返回 0 */
    private static int sizeOf(int type) {
        switch (type) {
            case Native.T_I8:  return 1;
            case Native.T_I16: return 2;
            case Native.T_I32: return 4;
            case Native.T_I64: return 8;
            case Native.T_F32: return 4;
            case Native.T_F64: return 8;
            default:           return 0;   // 非法 type
        }
    }

    /** 小端读 size 字节（size ∈ 1/2/4/8），返回按位宽截断的无符号位模式（不做符号扩展） */
    private static long readLE(byte[] buf, int at, int size) {
        long v = 0L;
        for (int i = size - 1; i >= 0; i--) {
            v = (v << 8) | (buf[at + i] & 0xFFL);
        }
        return v;
    }

    /** 把偏移写成至少 2 位的大写十六进制（带 0x） */
    private static void appendOffset(StringBuilder sb, int off) {
        String h = Integer.toHexString(off).toUpperCase(Locale.ROOT);
        sb.append("0x");
        if (h.length() < 2) sb.append('0');
        sb.append(h);
    }

    /**
     * 猜哪些偏移是「真字段」（值随记录变化）。
     *
     * @param block 连续记录块（小端）
     * @param stride 每条记录的字节数
     * @param count  记录条数
     * @param type   字段类型（{@link Native#T_I8}..{@link Native#T_F64}，0..5）
     * @return 升序的「变化」偏移数组；参数非法 / 无变化 → 长度 0 的数组（从不返回 null）
     */
    public static int[] guessFieldOffsets(byte[] block, int stride, int count, int type) {
        if (block == null || stride <= 0 || count <= 0) return NO_OFFSETS;
        final int size = sizeOf(type);
        if (size == 0) return NO_OFFSETS;

        /* stride*count 用 long 算：溢出 int（超过任何 byte[] 长度）直接判非法，不分配任何东西 */
        final long total = (long) stride * (long) count;
        if (total > Integer.MAX_VALUE) return NO_OFFSETS;
        if ((long) block.length < total) return NO_OFFSETS;

        /* 候选 off = k*size，且要求 off+size <= stride（不跨记录）→ k < stride/size */
        final int maxCand = stride / size;
        int[] out = new int[Math.min(maxCand, INITIAL_CAP)];
        int n = 0;

        for (int k = 0; k < maxCand; k++) {
            final int off = k * size;
            final long first = readLE(block, off, size);
            boolean varies = false;
            for (int r = 1; r < count; r++) {
                /* r*stride < total <= Integer.MAX_VALUE，不会溢出 int */
                if (readLE(block, r * stride + off, size) != first) {
                    varies = true;
                    break;
                }
            }
            if (varies) {
                if (n == out.length) out = Arrays.copyOf(out, out.length * 2);
                out[n++] = off;
            }
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    /**
     * 把一条记录格式化成 {@code "0x00=1 0x04=123"} 这种字段串（给结构体视图用）；非法返回 ""。
     *
     * @param record 单条记录的字节
     * @param type   字段类型（{@link Native#T_I8}..{@link Native#T_F64}，0..5）
     * @return 字段串；record 为 null / 太短 / 空、或 type 非法 → {@code ""}
     */
    public static String describeRecord(byte[] record, int type) {
        final int size = sizeOf(type);
        if (record == null || size == 0 || record.length < size) return "";

        final int fields = record.length / size;
        final StringBuilder sb = new StringBuilder(fields * 12);
        for (int i = 0; i < fields; i++) {
            final int off = i * size;
            if (i > 0) sb.append(' ');
            appendOffset(sb, off);
            sb.append('=');
            sb.append(ValueFormat.format(readLE(record, off, size), type, false));
        }
        return sb.toString();
    }
}
