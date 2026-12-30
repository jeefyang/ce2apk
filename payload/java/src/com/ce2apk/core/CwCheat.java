package com.ce2apk.core;

import java.util.ArrayList;
import java.util.List;

/**
 * CWCheat 码解析与换算（M8 / F-1003，第一版只做写码 0x0 / 0x1 / 0x2）。
 * CWCheat 一行两列：`AAAAAAAA VVVVVVVV`（十六进制，可带 0x 前缀）；
 * 最高 4 位（A 的最高十六进制位）是类型：
 *   0x0_AAAAAAA  VVVVVVVV  8 位写
 *   0x1_AAAAAAA  VVVVVVVV  16 位写
 *   0x2_AAAAAAA  VVVVVVVV  32 位写
 * 其它类型（0x3/0x4/0x5/0x6/0x7/0xD…）第一版不认识 → 解析返回 null。
 * 地址是 32 位（PSP 风格）—— 换算方法是 relativeOffset = cwAddr - baseAddr（baseAddr 由调用方给）。
 *
 * <h3>实际实现细节（契约补充）</h3>
 * <ul>
 *   <li>按行处理（\r\n 与 \n 都认）；`;` 起到行尾视为注释先剥掉。</li>
 *   <li>剥注释后按空白（空格 / Tab）切 token；必须至少有 2 个 token，第三个及以后全部忽略。</li>
 *   <li>token 是十六进制（可带 0x / 0X，大小写不敏感），1..16 位十六进制数字；
 *       含非十六进制字符 / 空 / 超过 16 位 → 该行非法，跳过。</li>
 *   <li>两个 token 都按 32 位取低位（&amp; 0xFFFFFFFF，即高位截断）：
 *       codeType = 第一个 token 低 32 位的最高 4 位（&gt;&gt;&gt;28 &amp; 0xF），
 *       address  = 第一个 token &amp; 0x0FFFFFFF，
 *       value    = 第二个 token &amp; 0xFFFFFFFF。</li>
 *   <li>codeType 不是 0 / 1 / 2 → 该行跳过。</li>
 *   <li>整份文本里一条可认识的码都没有（含 null / 空串 / 只有注释 / 只有非法行）→ {@link #parse} 返回 null。</li>
 * </ul>
 */
public final class CwCheat {
    private CwCheat() {}

    public static final int CT_8BIT = 0, CT_16BIT = 1, CT_32BIT = 2;

    public static final class Code {
        public final int codeType;   // 0/1/2
        public final long address;   // 0xAAAAAAA（去掉类型位）
        public final long value;     // VVVVVVVV
        public Code(int codeType, long address, long value) {
            this.codeType = codeType; this.address = address; this.value = value;
        }

        @Override
        public String toString() {
            return "Code{type=" + codeType + ", address=0x"
                    + Long.toHexString(address).toUpperCase(java.util.Locale.ROOT)
                    + ", value=0x" + Long.toHexString(value).toUpperCase(java.util.Locale.ROOT) + "}";
        }
    }

    /** 解析一段文本里的所有写码；不认识的行跳过；全都不认识返回 null */
    public static Code[] parse(String text) {
        if (text == null) return null;
        List<Code> out = new ArrayList<>();
        for (String line : text.split("\r?\n", -1)) {
            Code c = parseLine(line);
            if (c != null) out.add(c);
        }
        if (out.isEmpty()) return null;
        return out.toArray(new Code[0]);
    }

    /** 解析单行；非法 / 空行 / 注释 / 不认识的类型返回 null */
    public static Code parseLine(String raw) {
        if (raw == null) return null;
        String line = raw;
        int sc = line.indexOf(';');
        if (sc >= 0) line = line.substring(0, sc);
        line = line.trim();
        if (line.isEmpty()) return null;

        String[] toks = line.split("\\s+");
        if (toks.length < 2) return null;

        Long a = parseHex(toks[0]);
        Long v = parseHex(toks[1]);
        if (a == null || v == null) return null;

        /* 两个 token 都按 32 位取低位：高位直接截断（& 0xFFFFFFFF 的位运算与符号无关） */
        long a32 = a.longValue() & 0xFFFFFFFFL;
        int ct = (int) ((a32 >>> 28) & 0xFL);
        if (ct > CT_32BIT) return null;                 // 只认识 0 / 1 / 2
        return new Code(ct, a32 & 0x0FFFFFFFL, v.longValue() & 0xFFFFFFFFL);
    }

    /** 十六进制 token（可带 0x/0X）=&gt; 无符号 64 位位模式（可能为负的 long）；非法返回 null */
    private static Long parseHex(String tok) {
        if (tok == null) return null;
        String t = tok;
        if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2);
        if (t.isEmpty() || t.length() > 16) return null;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean ok = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!ok) return null;
        }
        return ValueFormat.parseUnsignedHexLong(t);
    }

    /** 相对偏移 = cw 地址 - 基址（可为负）；c 为 null 返回 0，溢出抛 ArithmeticException */
    public static long relativeOffset(Code c, long baseAddr) {
        if (c == null) return 0L;
        return Math.subtractExact(c.address, baseAddr);
    }

    /** codeType → 写入字节数（0→1, 1→2, 2→4）；未知 → 0 */
    public static int byteWidth(int codeType) {
        switch (codeType) {
            case CT_8BIT:  return 1;
            case CT_16BIT: return 2;
            case CT_32BIT: return 4;
            default:       return 0;
        }
    }
}
