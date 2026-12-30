package com.ce2apk.core;

/**
 * RuleSet 主机自测（纯 Java，不碰 JNI：Native 只用到编译期常量，不会加载 libutil.so）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `RuleSet 自测：N 通过 / 0 失败`。
 */
public final class RuleSetTest {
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

    private static void eqS(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    private static void eqI(String name, int got, int exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    private static void eqL(String name, long got, long exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " (0x"
                + Long.toHexString(exp) + ") 实际=" + got + " (0x" + Long.toHexString(got) + ")");
        check(name, ok);
    }

    private static void nil(String name, Object got) {
        boolean ok = got == null;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=null 实际=" + got);
        check(name, ok);
    }

    /** 一整条规则逐字段断言 */
    private static void rule(String name, RuleSet.Rule r,
                             String expName, String expAnchor, String expValue,
                             int expType, long expOffset) {
        if (r == null) {
            System.out.println("[FAIL] " + name + "  规则为 null");
            check(name, false);
            return;
        }
        eqS(name + ".name", r.name, expName);
        eqS(name + ".anchor", r.anchor, expAnchor);
        eqS(name + ".value", r.value, expValue);
        eqI(name + ".type", r.type, expType);
        eqL(name + ".offset", r.offset, expOffset);
    }

    /** 解析「只有一行」的文本，必须得到 1 条规则 */
    private static RuleSet.Rule one(String line) {
        RuleSet rs = RuleSet.parse(line);
        if (rs == null || rs.size() != 1) return null;
        return rs.get(0);
    }

    /** 解析「只有一行」的文本，必须非法（返回 null） */
    private static void badLine(String name, String line) {
        nil(name + " 行非法 [" + line + "]", RuleSet.parse(line));
    }

    /** 解析「只有一行」的文本，断言 offset（解析失败算 FAIL，不 NPE） */
    private static void off(String name, String line, long exp) {
        RuleSet.Rule r = one(line);
        if (r == null) {
            System.out.println("[FAIL] " + name + "  解析失败 [" + line + "]");
            check(name, false);
            return;
        }
        eqL(name, r.offset, exp);
    }

    /* ---------------- 1. 正常行 ---------------- */

    private static void testBasic() {
        /* 文档里的样板行 */
        RuleSet rs = RuleSet.parse(
                "name=金币;anchor=region;value=[anon:dalvik-main space];type=i32;offset=0x1A4");
        check("样板行 能解析", rs != null);
        if (rs == null) return;
        eqI("样板行 size", rs.size(), 1);
        rule("样板行", rs.get(0),
                "金币", "region", "[anon:dalvik-main space]", T_I32, 0x1A4L);
        eqL("样板行 offset=420", rs.get(0).offset, 420L);

        /* module 锚点 */
        rule("module 行",
                one("name=玩家HP;anchor=module;value=libil2cpp.so;type=i64;offset=0x18"),
                "玩家HP", "module", "libil2cpp.so", T_I64, 0x18L);

        /* fingerprint 锚点 */
        rule("fingerprint 行",
                one("name=特征;anchor=fingerprint;value=DEADBEEFCAFEBABE;type=f32;offset=0x40"),
                "特征", "fingerprint", "DEADBEEFCAFEBABE", T_F32, 0x40L);

        /* manual 锚点，十进制 offset */
        rule("manual 行（十进制 offset）",
                one("name=固定;anchor=manual;value=0x70000000;type=i8;offset=12"),
                "固定", "manual", "0x70000000", T_I8, 12L);

        /* 六种 type 全部能解析，且等于 Native.T_* */
        String[] typeNames = {"i8", "i16", "i32", "i64", "f32", "f64"};
        int[] typeIds = {T_I8, T_I16, T_I32, T_I64, T_F32, T_F64};
        for (int i = 0; i < typeNames.length; i++) {
            RuleSet.Rule r = one("name=t;anchor=manual;value=0x1000;type=" + typeNames[i] + ";offset=0");
            rule("type=" + typeNames[i], r, "t", "manual", "0x1000", typeIds[i], 0L);
        }

        /* 名字里带空格 / 中文 / 符号都原样保留（trim 两端） */
        rule("name 两端有空白被 trim",
                one("  name=  我的 金币  ;anchor=manual;value=0x1000;type=i32;offset=0  "),
                "我的 金币", "manual", "0x1000", T_I32, 0L);

        /* value 里允许空格 */
        rule("value 中间空格保留",
                one("name=a;anchor=region;value=[anon:dalvik-main space];type=i32;offset=0"),
                "a", "region", "[anon:dalvik-main space]", T_I32, 0L);
        rule("value 含等号",
                one("name=a;anchor=manual;value=x=y;type=i32;offset=0"),
                "a", "manual", "x=y", T_I32, 0L);

        /* 无 offset 键 → 默认 0 */
        rule("缺 offset 默认 0",
                one("name=a;anchor=manual;value=0x1000;type=i32"),
                "a", "manual", "0x1000", T_I32, 0L);

        /* 段顺序任意 */
        rule("段顺序任意",
                one("type=i16;offset=0x20;value=libfoo.so;anchor=module;name=乱序"),
                "乱序", "module", "libfoo.so", T_I16, 0x20L);

        /* 未知 key 忽略；无 '=' 的段忽略 */
        rule("未知 key 忽略",
                one("name=a;foo=bar;anchor=manual;value=0x1000;type=i32;offset=0;zzz"),
                "a", "manual", "0x1000", T_I32, 0L);

        /* 同名 key 后来居上 */
        rule("同名 key 后来居上",
                one("name=old;name=new;anchor=manual;value=0x1000;type=i32;offset=0"),
                "new", "manual", "0x1000", T_I32, 0L);
    }

    /* ---------------- 2. 注释 / 空行 ---------------- */

    private static void testCommentsAndBlank() {
        String text = "\n# 这是注释\n   # 缩进的注释\n\n"
                + "name=a;anchor=manual;value=0x1000;type=i32;offset=0x10\r\n"
                + "\r\n"
                + "  \t  \n"
                + "name=b;anchor=module;value=libx.so;type=i16;offset=-4\n";
        RuleSet rs = RuleSet.parse(text);
        check("注释/空行/CRLF 能解析", rs != null);
        if (rs != null) {
            eqI("注释与空行被跳过 → 2 条", rs.size(), 2);
            rule("第一条", rs.get(0), "a", "manual", "0x1000", T_I32, 16L);
            rule("第二条", rs.get(1), "b", "module", "libx.so", T_I16, -4L);
        }
        nil("只有注释 → null", RuleSet.parse("# c1\n# c2\n   # c3"));
        nil("只有空行 → null", RuleSet.parse("\n\n  \n\t\n\r\n"));
        nil("空串 → null", RuleSet.parse(""));
        nil("只有空白 → null", RuleSet.parse("   "));
        nil("null → null", RuleSet.parse(null));
    }

    /* ---------------- 3. 缺项 / 非法 anchor / 非法 type ---------------- */

    private static void testInvalidLines() {
        /* 缺四必填项之一 */
        badLine("缺 name", "anchor=manual;value=0x1000;type=i32;offset=0");
        badLine("缺 anchor", "name=a;value=0x1000;type=i32;offset=0");
        badLine("缺 value", "name=a;anchor=manual;type=i32;offset=0");
        badLine("缺 type", "name=a;anchor=manual;value=0x1000;offset=0");

        /* 空值等同缺项 */
        badLine("name 为空", "name=;anchor=manual;value=0x1000;type=i32;offset=0");
        badLine("anchor 为空", "name=a;anchor=;value=0x1000;type=i32;offset=0");
        badLine("value 为空", "name=a;anchor=manual;value=;type=i32;offset=0");
        badLine("type 为空", "name=a;anchor=manual;value=0x1000;type=;offset=0");

        /* 非法 anchor */
        badLine("anchor=bogus", "name=a;anchor=bogus;value=0x1000;type=i32;offset=0");
        badLine("anchor=Region 的前缀", "name=a;anchor=regio;value=0x1000;type=i32;offset=0");
        badLine("anchor=regions 多后缀", "name=a;anchor=regions;value=0x1000;type=i32;offset=0");
        badLine("anchor 含空格", "name=a;anchor=region x;value=0x1000;type=i32;offset=0");

        /* 非法 type */
        badLine("type=u32", "name=a;anchor=manual;value=0x1000;type=u32;offset=0");
        badLine("type=int32", "name=a;anchor=manual;value=0x1000;type=int32;offset=0");
        badLine("type=i128", "name=a;anchor=manual;value=0x1000;type=i128;offset=0");
        badLine("type=byte", "name=a;anchor=manual;value=0x1000;type=byte;offset=0");
        badLine("type=0", "name=a;anchor=manual;value=0x1000;type=0;offset=0");
        badLine("type=f16", "name=a;anchor=manual;value=0x1000;type=f16;offset=0");

        /* 完全不是 k=v 的垃圾行 */
        badLine("垃圾行", "hello world");
        badLine("只有分号", ";;;;");
        nil("全部非法行 → null", RuleSet.parse(
                "anchor=bogus;name=a\nname=b;type=u32\nfoo=bar"));
    }

    /* ---------------- 4. offset：十进制 / 十六进制 / 负数 / 大数 / 非法 ---------------- */

    private static void testOffsets() {
        off("offset=0x1A4", "name=a;anchor=manual;value=v;type=i32;offset=0x1A4", 0x1A4L);
        off("offset=0x1a4 小写", "name=a;anchor=manual;value=v;type=i32;offset=0x1a4", 0x1A4L);
        off("offset=0X1A4 大写前缀", "name=a;anchor=manual;value=v;type=i32;offset=0X1A4", 0x1A4L);
        off("offset=0", "name=a;anchor=manual;value=v;type=i32;offset=0", 0L);
        off("offset=0x0", "name=a;anchor=manual;value=v;type=i32;offset=0x0", 0L);
        off("offset=420 十进制", "name=a;anchor=manual;value=v;type=i32;offset=420", 420L);
        off("offset=-16 十进制", "name=a;anchor=manual;value=v;type=i32;offset=-16", -16L);
        off("offset=-0x10 负十六进制", "name=a;anchor=manual;value=v;type=i32;offset=-0x10", -16L);
        off("offset=-0X10 大写前缀", "name=a;anchor=manual;value=v;type=i32;offset=-0X10", -16L);
        off("offset=-0", "name=a;anchor=manual;value=v;type=i32;offset=-0", 0L);
        off("offset=-0x0", "name=a;anchor=manual;value=v;type=i32;offset=-0x0", 0L);
        off("offset=0xFF 255", "name=a;anchor=manual;value=v;type=i32;offset=0xFF", 255L);
        off("offset=0x0000000000000001 前导零",
                "name=a;anchor=manual;value=v;type=i32;offset=0x0000000000000001", 1L);
        off("offset 两端空白被 trim", "name=a;anchor=manual;value=v;type=i32;offset=  0x10  ", 16L);

        /* 大 offset */
        off("offset=0x7FFFFFFF", "name=a;anchor=manual;value=v;type=i32;offset=0x7FFFFFFF", 0x7FFFFFFFL);
        off("offset=0x80000000", "name=a;anchor=manual;value=v;type=i32;offset=0x80000000", 0x80000000L);
        off("offset=0x100000000", "name=a;anchor=manual;value=v;type=i32;offset=0x100000000", 0x100000000L);
        off("offset=0x7FFFFFFFFFFFFFFF",
                "name=a;anchor=manual;value=v;type=i32;offset=0x7FFFFFFFFFFFFFFF", Long.MAX_VALUE);
        off("offset=9223372036854775807",
                "name=a;anchor=manual;value=v;type=i32;offset=9223372036854775807", Long.MAX_VALUE);
        off("offset=-0x8000000000000000",
                "name=a;anchor=manual;value=v;type=i32;offset=-0x8000000000000000", Long.MIN_VALUE);
        off("offset=-9223372036854775808",
                "name=a;anchor=manual;value=v;type=i32;offset=-9223372036854775808", Long.MIN_VALUE);
        off("offset=-0x7FFFFFFFFFFFFFFF",
                "name=a;anchor=manual;value=v;type=i32;offset=-0x7FFFFFFFFFFFFFFF", -Long.MAX_VALUE);

        /* 非法 offset → 整行非法 */
        String[] badOffsets = {
                "0x", "0X", "-", "-0x", "abc", "0xG", "0xZZ", "1.5", "-1.5", "--1", "+5",
                "1_000", "12 34", "1e3", "0b101", "0x10000000000000000",
                "0x8000000000000000", "9223372036854775808", "-9223372036854775809",
                "-0x8000000000000001", "0x1 2"
        };
        for (String b : badOffsets) {
            badLine("非法 offset", "name=a;anchor=manual;value=v;type=i32;offset=" + b);
        }
    }

    /* ---------------- 5. key / anchor / type 大小写 ---------------- */

    private static void testCaseInsensitive() {
        RuleSet.Rule r = one("Name=HP;ANCHOR=Region;VALUE=[anon:dalvik-main space];Type=I32;Offset=0x10");
        rule("key/value 大小写混写", r, "HP", "region", "[anon:dalvik-main space]", T_I32, 16L);

        rule("anchor=MODULE 规范小写", one("name=a;anchor=MODULE;value=libx.so;type=i32;offset=0"),
                "a", "module", "libx.so", T_I32, 0L);
        rule("anchor=Fingerprint 规范小写", one("name=a;anchor=Fingerprint;value=AB;type=i32;offset=0"),
                "a", "fingerprint", "AB", T_I32, 0L);
        rule("anchor=MANUAL 规范小写", one("name=a;anchor=MANUAL;value=0x1;type=i32;offset=0"),
                "a", "manual", "0x1", T_I32, 0L);

        rule("type=I8", one("name=a;anchor=manual;value=v;type=I8;offset=0"),
                "a", "manual", "v", T_I8, 0L);
        rule("type=F64", one("name=a;anchor=manual;value=v;type=F64;offset=0"),
                "a", "manual", "v", T_F64, 0L);

        /* value 大小写保留（region 名要区分大小写匹配） */
        rule("value 大小写保留",
                one("name=a;anchor=region;value=[ANON:foo Bar];type=i32;offset=0"),
                "a", "region", "[ANON:foo Bar]", T_I32, 0L);
    }

    /* ---------------- 6. 多条混合 ---------------- */

    private static final String MIXED =
            "# 规则集\n"
            + "\n"
            + "name=金币;anchor=region;value=[anon:dalvik-main space];type=i32;offset=0x1A4\n"
            + "name=坏行1;anchor=bogus;value=x;type=i32;offset=0\n"
            + "name=HP;anchor=module;value=libil2cpp.so;type=i32;offset=-0x10\n"
            + "name=坏行2;anchor=manual;value=x;type=u16;offset=0\n"
            + "name=坏行3;anchor=manual;value=x;type=i32;offset=abc\n"
            + "   \n"
            + "name=特征;anchor=fingerprint;value=CAFEBABE;type=f32;offset=0x40\n"
            + "name=固定;anchor=manual;value=0x70000000;type=i8;offset=12\n"
            + "name=坏行4;value=x;type=i32;offset=0\n"
            + "name=坏行5;anchor=manual;type=i32;offset=0\n";

    private static void testMixed() {
        RuleSet rs = RuleSet.parse(MIXED);
        check("混合文本能解析", rs != null);
        if (rs == null) return;
        eqI("混合文本 合法 4 条 / 非法 5 条", rs.size(), 4);
        rule("混合[0]", rs.get(0), "金币", "region", "[anon:dalvik-main space]", T_I32, 0x1A4L);
        rule("混合[1]", rs.get(1), "HP", "module", "libil2cpp.so", T_I32, -0x10L);
        rule("混合[2]", rs.get(2), "特征", "fingerprint", "CAFEBABE", T_F32, 0x40L);
        rule("混合[3]", rs.get(3), "固定", "manual", "0x70000000", T_I8, 12L);
        nil("混合里没有坏行1", rs.find("坏行1"));
        nil("混合里没有坏行2", rs.find("坏行2"));
        check("混合里 金币 在首位", rs.find("金币") == rs.get(0));
        check("混合里 HP 能被 find", rs.find("HP") == rs.get(1));
        nil("find(null) → null", rs.find(null));
        nil("find 不存在的名字 → null", rs.find("不存在"));
        check("find 区分大小写（hp 找不到）", rs.find("hp") == null);
    }

    /* ---------------- 7. toText → parse 往返 ---------------- */

    private static void testRoundTrip() {
        RuleSet rs = RuleSet.parse(MIXED);
        check("往返：源能解析", rs != null);
        if (rs == null) return;
        String out = rs.toText();
        check("往返：toText 非空", out != null && !out.isEmpty());
        RuleSet back = RuleSet.parse(out);
        check("往返：导出的文本能再次解析", back != null);
        if (back == null) return;
        eqI("往返：条数一致", back.size(), rs.size());
        for (int i = 0; i < rs.size(); i++) {
            RuleSet.Rule a = rs.get(i), b = back.get(i);
            eqS("往返[" + i + "].name", b.name, a.name);
            eqS("往返[" + i + "].anchor", b.anchor, a.anchor);
            eqS("往返[" + i + "].value", b.value, a.value);
            eqI("往返[" + i + "].type", b.type, a.type);
            eqL("往返[" + i + "].offset", b.offset, a.offset);
        }
        eqS("往返：toText 幂等", back.toText(), out);

        /* 精确文本格式：键顺序固定 name;anchor;value;type;offset */
        RuleSet one = RuleSet.parse(
                "name=金币;anchor=region;value=[anon:dalvik-main space];type=i32;offset=0x1A4");
        eqS("toText 精确格式（样板行）", one.toText(),
                "name=金币;anchor=region;value=[anon:dalvik-main space];type=i32;offset=0x1A4");
        /* 小写 hex / 大写 type 输入 → 规范化输出仍能读回 */
        eqS("toText 规范化为大写 hex + 小写 type",
                RuleSet.parse("name=a;anchor=MANUAL;value=v;type=I32;offset=0x1a4").toText(),
                "name=a;anchor=manual;value=v;type=i32;offset=0x1A4");
        eqS("toText offset=0 写成 0x0", RuleSet.parse("name=a;anchor=manual;value=v;type=i32;offset=0").toText(),
                "name=a;anchor=manual;value=v;type=i32;offset=0x0");
        eqS("toText 负 offset 写成 -0x10",
                RuleSet.parse("name=a;anchor=manual;value=v;type=i32;offset=-16").toText(),
                "name=a;anchor=manual;value=v;type=i32;offset=-0x10");
        eqS("toText 多条用 \\n 分隔", RuleSet.parse(
                "name=a;anchor=manual;value=v;type=i8;offset=0\nname=b;anchor=module;value=m;type=f64;offset=-0x8").toText(),
                "name=a;anchor=manual;value=v;type=i8;offset=0x0\n"
                        + "name=b;anchor=module;value=m;type=f64;offset=-0x8");

        /* 极端 offset 往返 */
        RuleSet ext = RuleSet.parse(
                "name=max;anchor=manual;value=v;type=i64;offset=0x7FFFFFFFFFFFFFFF\n"
                        + "name=min;anchor=manual;value=v;type=i64;offset=-0x8000000000000000\n"
                        + "name=neg;anchor=manual;value=v;type=i64;offset=-1\n"
                        + "name=big;anchor=manual;value=v;type=f32;offset=0x100000000");
        check("极端 offset 能解析", ext != null);
        if (ext != null) {
            eqS("极端 offset 导出", ext.toText(),
                    "name=max;anchor=manual;value=v;type=i64;offset=0x7FFFFFFFFFFFFFFF\n"
                            + "name=min;anchor=manual;value=v;type=i64;offset=-0x8000000000000000\n"
                            + "name=neg;anchor=manual;value=v;type=i64;offset=-0x1\n"
                            + "name=big;anchor=manual;value=v;type=f32;offset=0x100000000");
            RuleSet extBack = RuleSet.parse(ext.toText());
            check("极端 offset 往返能解析", extBack != null);
            if (extBack != null) {
                eqI("极端 offset 往返条数", extBack.size(), 4);
                eqL("极端 offset 往返 MAX", extBack.get(0).offset, Long.MAX_VALUE);
                eqL("极端 offset 往返 MIN", extBack.get(1).offset, Long.MIN_VALUE);
                eqL("极端 offset 往返 -1", extBack.get(2).offset, -1L);
                eqL("极端 offset 往返 0x100000000", extBack.get(3).offset, 0x100000000L);
            }
        }
    }

    /* ---------------- 8. resolve：各种锚点 ---------------- */

    private static void testResolve() {
        RuleSet rs = RuleSet.parse(MIXED);
        check("resolve：规则集能解析", rs != null);
        if (rs == null) return;
        RuleSet.Rule region = rs.find("金币");
        RuleSet.Rule module = rs.find("HP");
        RuleSet.Rule fp = rs.find("特征");
        RuleSet.Rule manual = rs.find("固定");

        /* region：匹配 */
        eqL("region 匹配 → base+0x1A4", rs.resolve(region, "[anon:dalvik-main space]", 0x70000000L),
                0x700001A4L);
        eqL("region 匹配 base=0 → offset", rs.resolve(region, "[anon:dalvik-main space]", 0L), 0x1A4L);
        eqL("region 匹配 大 base", rs.resolve(region, "[anon:dalvik-main space]", 0x7F0000000000L),
                0x7F00000001A4L);
        /* region：不匹配 / null / base<0 */
        eqL("region 名字不匹配 → -1", rs.resolve(region, "[anon:dalvik-main-space]", 0x70000000L), -1L);
        eqL("region 名字大小写不同 → -1", rs.resolve(region, "[ANON:DALVIK-MAIN SPACE]", 0x70000000L), -1L);
        eqL("region 名字前缀不同 → -1", rs.resolve(region, "[anon:dalvik-main space]x", 0x70000000L), -1L);
        eqL("region regionName=null → -1", rs.resolve(region, null, 0x70000000L), -1L);
        eqL("region 空串 → -1", rs.resolve(region, "", 0x70000000L), -1L);
        eqL("region base=-1 → -1", rs.resolve(region, "[anon:dalvik-main space]", -1L), -1L);
        eqL("region base=-2 → -1", rs.resolve(region, "[anon:dalvik-main space]", -2L), -1L);
        eqL("region base=Long.MIN_VALUE → -1", rs.resolve(region, "[anon:dalvik-main space]", Long.MIN_VALUE), -1L);

        /* module */
        eqL("module 匹配 base → base-0x10", rs.resolve(module, null, 0x1000L), 0xFF0L);
        eqL("module 带 regionName 传进来也不影响", rs.resolve(module, "随便什么", 0x1000L), 0xFF0L);
        eqL("module base=-1 → -1", rs.resolve(module, null, -1L), -1L);
        eqL("module base=Long.MIN_VALUE → -1", rs.resolve(module, null, Long.MIN_VALUE), -1L);
        eqL("module base=0 → -16（算术正常，不特判）", rs.resolve(module, null, 0L), -16L);

        /* fingerprint */
        eqL("fingerprint base=0x7F0000000 → +0x40", rs.resolve(fp, null, 0x7F0000000L), 0x7F0000040L);
        eqL("fingerprint base=-1 → -1", rs.resolve(fp, null, -1L), -1L);

        /* manual */
        eqL("manual base=0x70000000 → +12", rs.resolve(manual, null, 0x70000000L), 0x7000000CL);
        eqL("manual base=0 → 12", rs.resolve(manual, null, 0L), 12L);
        eqL("manual base=-1 → -1", rs.resolve(manual, null, -1L), -1L);
        eqL("manual base=-5 → -1", rs.resolve(manual, "x", -5L), -1L);

        /* 手工构造的规则：未知锚点 / null / 溢出 */
        eqL("未知锚点 → -1", rs.resolve(new RuleSet.Rule("x", "bogus", "v", T_I32, 0L), "v", 0x1000L), -1L);
        eqL("null 规则 → -1", rs.resolve(null, "[anon:dalvik-main space]", 0x70000000L), -1L);
        eqL("offset=0 → base 原样", rs.resolve(new RuleSet.Rule("x", "manual", "v", T_I32, 0L), null, 0x123456L), 0x123456L);
        eqL("Long.MAX_VALUE + 1 溢出拒绝",
                rs.resolve(new RuleSet.Rule("x", "manual", "v", T_I64, Long.MAX_VALUE), null, 1L),
                -1L);
        eqL("base = Long.MAX_VALUE + offset 1 溢出拒绝",
                rs.resolve(new RuleSet.Rule("x", "region", "v", T_I64, 1L), "v", Long.MAX_VALUE),
                -1L);
        eqL("base=0x7F0000000000 + offset=0x7FFFFFFFFFFFFFFF 溢出拒绝",
                rs.resolve(new RuleSet.Rule("x", "module", "v", T_I64, Long.MAX_VALUE), null, 0x7F0000000000L),
                -1L);
        eqL("负 offset 使结果为负值（不特判）",
                rs.resolve(new RuleSet.Rule("x", "manual", "v", T_I32, -0x1000L), null, 0x800L), -0x800L);
    }

    /* ---------------- 9. size / get / 边界 ---------------- */

    private static void testSizeGet() {
        RuleSet rs = RuleSet.parse(MIXED);
        check("size/get：规则集能解析", rs != null);
        if (rs == null) return;
        eqI("size() == 4", rs.size(), 4);
        eqI("get(0) 是 金币", "金币".equals(rs.get(0).name) ? 0 : -1, 0);
        eqI("get(2) 是 特征", "特征".equals(rs.get(2).name) ? 0 : -1, 0);
        eqI("get(3) 是 固定", "固定".equals(rs.get(3).name) ? 0 : -1, 0);

        boolean oobLow = false;
        try {
            rs.get(-1);
        } catch (IndexOutOfBoundsException e) {
            oobLow = true;
        } catch (Throwable t) {
            System.out.println("[FAIL] get(-1) 期望 IndexOutOfBoundsException，实际 " + t);
        }
        check("get(-1) 抛 IndexOutOfBoundsException", oobLow);

        boolean oobHigh = false;
        try {
            rs.get(4);
        } catch (IndexOutOfBoundsException e) {
            oobHigh = true;
        } catch (Throwable t) {
            System.out.println("[FAIL] get(4) 期望 IndexOutOfBoundsException，实际 " + t);
        }
        check("get(size) 抛 IndexOutOfBoundsException", oobHigh);

        /* typeName 辅助方法 */
        eqS("typeName(T_I8)", RuleSet.typeName(T_I8), "i8");
        eqS("typeName(T_I64)", RuleSet.typeName(T_I64), "i64");
        eqS("typeName(T_F64)", RuleSet.typeName(T_F64), "f64");
        boolean iae = false;
        try {
            RuleSet.typeName(9);
        } catch (IllegalArgumentException e) {
            iae = true;
        } catch (Throwable t) {
            System.out.println("[FAIL] typeName(9) 期望 IllegalArgumentException，实际 " + t);
        }
        check("typeName(9) 抛 IllegalArgumentException", iae);

        /* 单条规则集 */
        RuleSet single = RuleSet.parse("name=solo;anchor=manual;value=0x1000;type=i32;offset=0x8");
        check("单条规则集非 null", single != null);
        if (single != null) {
            eqI("单条规则集 size=1", single.size(), 1);
            eqL("单条规则集 resolve", single.resolve(single.get(0), null, 0x1000L), 0x1008L);
        }
    }

    public static void main(String[] args) {
        testBasic();
        testCommentsAndBlank();
        testInvalidLines();
        testOffsets();
        testCaseInsensitive();
        testMixed();
        testRoundTrip();
        testResolve();
        testSizeGet();

        System.out.println("RuleSet 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
