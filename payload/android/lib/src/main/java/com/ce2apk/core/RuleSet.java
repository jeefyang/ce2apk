package com.ce2apk.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 规则系统（M8 / F-1001）：把「地址」写成「锚点 + 偏移」的规则，可导入导出、可定位。
 *
 * 文本格式（一行一条规则，`k=v` 用 `;` 分隔，`#` 开头是注释）：
 *   name=金币;anchor=region;value=[anon:dalvik-main space];type=i32;offset=0x1A4
 * anchor 取值：
 *   region     value 是 /proc/self/maps 的区域名（如 "[anon:dalvik-main space]"）
 *   module     value 是模块文件名（如 "libil2cpp.so"）
 *   fingerprint value 是十六进制指纹串（比如一段特征字节）
 *   manual     value 是十六进制绝对地址（基址就写死）
 * type 用 i8/i16/i32/i64/f32/f64（同 ValueFormat.typeName 的写法）
 * offset 支持 0x 十六进制与十进制、可为负（"-0x10"）
 *
 * <h3>实际实现细节（契约补充）</h3>
 * <ul>
 *   <li>行首尾空白忽略；空行、`#` 开头的行（含只带前导空白的 `#`）跳过。</li>
 *   <li>一行按 `;` 切成若干段，每段按<b>第一个</b> `=` 切成 key / value；没有 `=` 的段忽略。</li>
 *   <li>key 大小写不敏感（{@code Name} / {@code ANCHOR} 都认），输出统一小写。</li>
 *   <li>value 两端空白被 trim，<b>中间的空格保留</b>（{@code [anon:dalvik-main space]} 原样），
 *       可包含 `=`；但不能包含 `;`（会把段切断）。</li>
 *   <li>anchor 的取值也大小写不敏感，规范化为小写后存进 {@link Rule#anchor}；
 *       {@link Rule#value} 保留原样，region 匹配时区分大小写。</li>
 *   <li>type 取值大小写不敏感，规范化为小写后映射到 {@link Native#T_I8} 等常量。</li>
 *   <li>必填项：name / anchor / value / type（非空）；缺任一项 → 该行非法，跳过。</li>
 *   <li>offset 可选，缺省为 0；写了但解析不出（如 {@code 0x} / {@code abc} / {@code 1.5} /
 *       {@code +5} / {@code --1}）→ 该行非法，跳过。</li>
 *   <li>offset 语法：可选 `-` + （{@code 0x}/{@code 0X} 十六进制 | 纯十进制数字）；
 *       非负时最大 {@code 0x7FFFFFFFFFFFFFFF} / {@code 9223372036854775807}；
 *       负时最小 {@code -0x8000000000000000} / {@code -9223372036854775808}；越界 → 非法行。</li>
 *   <li>未知 key 忽略（宽容）。同名 key 后出现的覆盖先出现的。</li>
 *   <li>整份文本里一条合法规则都没有（含 null / 空串 / 只有注释 / 只有非法行）→ {@link #parse} 返回 null。</li>
 * </ul>
 */
public final class RuleSet {

    public static final String ANCHOR_REGION = "region";
    public static final String ANCHOR_MODULE = "module";
    public static final String ANCHOR_FINGERPRINT = "fingerprint";
    public static final String ANCHOR_MANUAL = "manual";

    /** type 名字，下标即 Native.T_*（0..5） */
    private static final String[] TYPE_NAMES = {"i8", "i16", "i32", "i64", "f32", "f64"};
    private static final int[] TYPE_IDS = {
            Native.T_I8, Native.T_I16, Native.T_I32, Native.T_I64, Native.T_F32, Native.T_F64
    };

    public static final class Rule {
        public final String name;
        public final String anchor;
        public final String value;
        public final int type;
        public final long offset;

        public Rule(String name, String anchor, String value, int type, long offset) {
            this.name = name; this.anchor = anchor; this.value = value;
            this.type = type; this.offset = offset;
        }

        @Override
        public String toString() {
            return "Rule{name=" + name + ", anchor=" + anchor + ", value=" + value
                    + ", type=" + typeName(type) + ", offset=0x" + Long.toHexString(offset) + "}";
        }
    }

    private final List<Rule> rules;

    private RuleSet(List<Rule> rules) {
        this.rules = rules;
    }

    /** 解析整份规则文本；非法行跳过（宽容），但完全解析不出来返回 null */
    public static RuleSet parse(String text) {
        if (text == null) return null;
        List<Rule> out = new ArrayList<>();
        for (String line : text.split("\r?\n", -1)) {
            Rule r = parseLine(line);
            if (r != null) out.add(r);
        }
        if (out.isEmpty()) return null;
        return new RuleSet(out);
    }

    /** 解析单行规则；非法 / 注释 / 空行返回 null */
    public static Rule parseLine(String raw) {
        if (raw == null) return null;
        String line = raw.trim();
        if (line.isEmpty() || line.startsWith("#")) return null;

        String name = null, anchor = null, value = null, typeStr = null, offsetStr = null;
        for (String seg : line.split(";", -1)) {
            int eq = seg.indexOf('=');
            if (eq < 0) continue;                       // 没有 '=' 的段忽略
            String k = seg.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String v = seg.substring(eq + 1).trim();
            switch (k) {
                case "name":   name = v; break;
                case "anchor": anchor = v.toLowerCase(Locale.ROOT); break;
                case "value":  value = v; break;
                case "type":   typeStr = v; break;
                case "offset": offsetStr = v; break;
                default: break;                          // 未知 key 忽略
            }
        }

        if (name == null || name.isEmpty()) return null;
        if (anchor == null || !isAnchor(anchor)) return null;
        if (value == null || value.isEmpty()) return null;
        if (typeStr == null || typeStr.isEmpty()) return null;

        int type = typeId(typeStr);
        if (type < 0) return null;

        long offset = 0L;
        if (offsetStr != null) {
            Long o = parseOffset(offsetStr);
            if (o == null) return null;
            offset = o.longValue();
        }
        return new Rule(name, anchor, value, type, offset);
    }

    /** anchor 是否合法（4 个取值之一，大小写不敏感） */
    private static boolean isAnchor(String a) {
        String s = a.trim().toLowerCase(Locale.ROOT);
        return ANCHOR_REGION.equals(s) || ANCHOR_MODULE.equals(s)
                || ANCHOR_FINGERPRINT.equals(s) || ANCHOR_MANUAL.equals(s);
    }

    /** type 名 → Native.T_*；未知返回 -1（大小写不敏感） */
    private static int typeId(String s) {
        String t = s.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < TYPE_NAMES.length; i++) {
            if (TYPE_NAMES[i].equals(t)) return TYPE_IDS[i];
        }
        return -1;
    }

    /** Native.T_* → type 名；未知抛 IllegalArgumentException */
    public static String typeName(int type) {
        for (int i = 0; i < TYPE_IDS.length; i++) {
            if (TYPE_IDS[i] == type) return TYPE_NAMES[i];
        }
        throw new IllegalArgumentException("未知类型: " + type);
    }

    /**
     * offset 文本 → long：可选 '-' + （0x/0X 十六进制 | 十进制）。
     * 解析不出 / 越界返回 null。不接受 '+'、下划线、小数点、空白。
     */
    static Long parseOffset(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty()) return null;
        boolean neg = false;
        if (t.startsWith("-")) {
            neg = true;
            t = t.substring(1);
        }
        if (t.isEmpty()) return null;

        boolean hex = t.startsWith("0x") || t.startsWith("0X");
        if (hex) {
            t = t.substring(2);
            if (t.isEmpty()) return null;
            for (int i = 0; i < t.length(); i++) {
                if (hexDigit(t.charAt(i)) < 0) return null;
            }
            /* 去掉前导 0 后最多 16 位十六进制 */
            int i0 = 0;
            while (i0 < t.length() - 1 && t.charAt(i0) == '0') i0++;
            String digits = t.substring(i0);
            if (digits.length() > 16) return null;
            Long uObj = ValueFormat.parseUnsignedHexLong(digits);
            if (uObj == null) return null;
            long u = uObj.longValue();
            if (neg) {
                /* -u 必须落在一有符号 64 位范围内：u <= 2^63 */
                if (ValueFormat.compareUnsignedLong(u, 0x8000000000000000L) > 0) return null;
                return Long.valueOf(-u);                // u == 2^63 时正好是 Long.MIN_VALUE
            }
            if (u < 0) return null;                     // 无负号时 0x8000000000000000..0xFFFF.. 越界
            return Long.valueOf(u);
        }

        /* 十进制 */
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') return null;
        }
        try {
            return Long.valueOf(Long.parseLong(neg ? "-" + t : t));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int hexDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /** offset → 文本：非负 "0x1A4"，负 "-0x10"（十六进制大写，不带前导 0 补齐） */
    private static String offsetText(long o) {
        if (o < 0) {
            /* -Long.MIN_VALUE 溢出回自身，Long.toHexString 给出 "8000000000000000"，
             * 正好是 "-0x8000000000000000" 需要的数字部分 */
            return "-0x" + Long.toHexString(-o).toUpperCase(Locale.ROOT);
        }
        return "0x" + Long.toHexString(o).toUpperCase(Locale.ROOT);
    }

    /** 导出成同样的文本格式（parse 能原样读回）；顺序固定 name;anchor;value;type;offset */
    public String toText() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rules.size(); i++) {
            Rule r = rules.get(i);
            if (i > 0) sb.append('\n');
            sb.append("name=").append(r.name)
              .append(";anchor=").append(r.anchor)
              .append(";value=").append(r.value)
              .append(";type=").append(typeName(r.type))
              .append(";offset=").append(offsetText(r.offset));
        }
        return sb.toString();
    }

    /** 规则条数 */
    public int size() {
        return rules.size();
    }

    /** 取第 i 条（越界抛 IndexOutOfBoundsException） */
    public Rule get(int i) {
        return rules.get(i);
    }

    /** 按名字查第一条匹配的规则（区分大小写）；没找到返回 null */
    public Rule find(String name) {
        if (name == null) return null;
        for (Rule r : rules) {
            if (name.equals(r.name)) return r;
        }
        return null;
    }

    /**
     * 把一条规则定位到绝对地址。
     * @param regionName 若是 region 锚点，传当前 maps 里匹配的名字；其它锚点传 null 即可（由调用方先解析 base）
     * @param base       锚点解析出来的基址（锚点不可用传 -1）
     * @return 绝对地址 = base + offset；锚点不可用（base<0 或 region 不匹配）或加法溢出返回 -1
     */
    public long resolve(Rule r, String regionName, long base) {
        if (r == null || r.anchor == null) return -1L;
        if (ANCHOR_REGION.equals(r.anchor)) {
            /* region 名区分大小写；null 一律不匹配 */
            if (regionName == null || !regionName.equals(r.value)) return -1L;
            if (base < 0 || r.offset > Long.MAX_VALUE - base) return -1L;
            return base + r.offset;
        }
        if (ANCHOR_MODULE.equals(r.anchor) || ANCHOR_FINGERPRINT.equals(r.anchor)
                || ANCHOR_MANUAL.equals(r.anchor)) {
            if (base < 0 || r.offset > Long.MAX_VALUE - base) return -1L;
            return base + r.offset;
        }
        return -1L;                                     // 未知锚点（手工构造的 Rule）
    }
}
