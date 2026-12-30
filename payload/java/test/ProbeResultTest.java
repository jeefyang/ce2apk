package com.ce2apk.core;

import java.lang.reflect.Constructor;

/**
 * ProbeResult 主机自测（纯 Java，不碰 JNI）。
 * 跑法：bash payload/java/test.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `ProbeResult 自测：N 通过 / 0 失败`。
 */
public final class ProbeResultTest {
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

    private static void eq(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    private static void eqInt(String name, int got, int exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    private static void eqLong(String name, long got, long exp) {
        boolean ok = got == exp;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=" + exp + " 实际=" + got);
        check(name, ok);
    }

    private static void nil(String name, Object got) {
        boolean ok = got == null;
        if (!ok) System.out.println("[FAIL] " + name + "  期望=null 实际=" + got);
        check(name, ok);
    }

    private static final String GOOD =
            "verdict=REFILL_PERIODIC;periodMs=17;changes=118;samples=2001;"
            + "orig=100;sentinel=101;elapsedMs=2000;restore=ok";

    /* ---------------- 六种 verdict 全覆盖 ---------------- */

    private static void testSixVerdicts() {
        ProbeResult r = ProbeResult.parse(GOOD);
        check("REFILL_PERIODIC parse 非 null", r != null);
        eq("REFILL_PERIODIC verdict", r.verdict, "REFILL_PERIODIC");
        eqInt("REFILL_PERIODIC periodMs", r.periodMs, 17);
        eqInt("REFILL_PERIODIC changes", r.changes, 118);
        eqInt("REFILL_PERIODIC samples", r.samples, 2001);
        eqInt("REFILL_PERIODIC elapsedMs", r.elapsedMs, 2000);
        eqLong("REFILL_PERIODIC orig", r.orig, 100L);
        eqLong("REFILL_PERIODIC sentinel", r.sentinel, 101L);
        check("REFILL_PERIODIC restoreOk", r.restoreOk);
        eq("REFILL_PERIODIC describe", r.describe(), "周期性恢复：约 17 ms");
        eq("REFILL_PERIODIC action", r.suggestedAction(), "freeze");
        for (String suffix : new String[]{"", ";restore=fail"}) {
            eq("periodic unsafe " + suffix,
                    ProbeResult.parse("verdict=REFILL_PERIODIC;periodMs=17" + suffix).suggestedAction(), "remove");
        }

        r = ProbeResult.parse("verdict=STABLE;periodMs=0;changes=0;samples=5000;"
                + "orig=42;sentinel=43;elapsedMs=1000;restore=ok");
        check("STABLE parse 非 null", r != null);
        eq("STABLE verdict", r.verdict, "STABLE");
        eq("STABLE describe", r.describe(), "稳定：观测窗口内没有被改写");
        eq("STABLE action", r.suggestedAction(), "none");
        check("STABLE restoreOk", r.restoreOk);

        r = ProbeResult.parse("verdict=REFILL_PER_FRAME;periodMs=0;changes=999;samples=2000;"
                + "orig=-5;sentinel=-4;elapsedMs=2000;restore=ok");
        check("REFILL_PER_FRAME parse 非 null", r != null);
        eq("REFILL_PER_FRAME describe", r.describe(), "每帧重算：不到 20ms 就被改回原值");
        eq("REFILL_PER_FRAME action", r.suggestedAction(), "freeze");
        eqLong("REFILL_PER_FRAME orig 负数", r.orig, -5L);
        eqLong("REFILL_PER_FRAME sentinel 负数", r.sentinel, -4L);

        r = ProbeResult.parse("verdict=REFILL_OTHER;periodMs=0;changes=1;samples=1500;"
                + "orig=7;sentinel=8;elapsedMs=1500;restore=ok");
        check("REFILL_OTHER parse 非 null", r != null);
        eq("REFILL_OTHER describe", r.describe(), "被改成无关值");
        eq("REFILL_OTHER action", r.suggestedAction(), "search_restored");

        r = ProbeResult.parse("verdict=INSUFFICIENT;periodMs=0;changes=0;samples=3;"
                + "orig=7;sentinel=8;elapsedMs=10;restore=ok");
        check("INSUFFICIENT parse 非 null", r != null);
        eq("INSUFFICIENT describe", r.describe(), "证据不足（采样太少）");
        eq("INSUFFICIENT action", r.suggestedAction(), "none");

        r = ProbeResult.parse("verdict=RESTORE_FAILED;periodMs=0;changes=2;samples=500;"
                + "orig=7;sentinel=8;elapsedMs=500;restore=fail");
        check("RESTORE_FAILED parse 非 null", r != null);
        check("RESTORE_FAILED restoreOk=false", !r.restoreOk);
        eq("RESTORE_FAILED describe", r.describe(), "原值没能写回去（请手动改回）");
        eq("RESTORE_FAILED action", r.suggestedAction(), "remove");
    }

    /* ---------------- 格式容忍度 ---------------- */

    private static void testLenientFormat() {
        // 键乱序
        ProbeResult r = ProbeResult.parse(
                "restore=ok;elapsedMs=2000;sentinel=101;orig=100;samples=2001;changes=118;periodMs=17;verdict=REFILL_PERIODIC");
        check("乱序 parse 非 null", r != null);
        eq("乱序 verdict", r.verdict, "REFILL_PERIODIC");
        eqInt("乱序 periodMs", r.periodMs, 17);
        eqInt("乱序 changes", r.changes, 118);
        eqInt("乱序 samples", r.samples, 2001);
        eqInt("乱序 elapsedMs", r.elapsedMs, 2000);
        eqLong("乱序 orig", r.orig, 100L);
        eqLong("乱序 sentinel", r.sentinel, 101L);
        check("乱序 restoreOk", r.restoreOk);

        // 多空格 + 前后空白
        r = ProbeResult.parse("  verdict = REFILL_PERIODIC ;  periodMs= 33 ; changes =4;"
                + " samples= 100 ; orig = 9 ; sentinel= 10 ; elapsedMs = 777 ; restore = ok  ");
        check("多空格 parse 非 null", r != null);
        if (r != null) {
            eqInt("多空格 periodMs", r.periodMs, 33);
            eqInt("多空格 changes", r.changes, 4);
            eqInt("多空格 samples", r.samples, 100);
            eqInt("多空格 elapsedMs", r.elapsedMs, 777);
            eqLong("多空格 orig", r.orig, 9L);
            eqLong("多空格 sentinel", r.sentinel, 10L);
            check("多空格 restoreOk", r.restoreOk);
            eq("多空格 describe", r.describe(), "周期性恢复：约 33 ms");
        }

        // 只剩 verdict，全部可选键缺省
        r = ProbeResult.parse("verdict=STABLE");
        check("仅 verdict parse 非 null", r != null);
        if (r != null) {
            eqInt("缺省 periodMs=0", r.periodMs, 0);
            eqInt("缺省 changes=0", r.changes, 0);
            eqInt("缺省 samples=0", r.samples, 0);
            eqInt("缺省 elapsedMs=0", r.elapsedMs, 0);
            eqLong("缺省 orig=0", r.orig, 0L);
            eqLong("缺省 sentinel=0", r.sentinel, 0L);
            check("缺省 restore 缺失→fail", !r.restoreOk);
        }

        // restore 缺失当 fail
        r = ProbeResult.parse("verdict=REFILL_OTHER;orig=1;sentinel=2");
        check("restore 缺失 parse 非 null", r != null);
        check("restore 缺失 → restoreOk=false", r != null && !r.restoreOk);

        // restore 非 ok/fail 当 fail
        r = ProbeResult.parse("verdict=REFILL_OTHER;restore=weird");
        check("restore=weird parse 非 null", r != null);
        check("restore=weird → restoreOk=false", r != null && !r.restoreOk);
        r = ProbeResult.parse("verdict=REFILL_OTHER;restore=OK");
        check("restore=OK（大写）→ restoreOk=false", r != null && !r.restoreOk);

        // periodMs<=0 的 REFILL_PERIODIC
        r = ProbeResult.parse("verdict=REFILL_PERIODIC;periodMs=0;restore=ok");
        check("REFILL_PERIODIC periodMs=0 parse 非 null", r != null);
        eq("REFILL_PERIODIC periodMs=0 describe", r == null ? null : r.describe(), "周期性恢复");
        r = ProbeResult.parse("verdict=REFILL_PERIODIC;periodMs=-3;restore=ok");
        check("REFILL_PERIODIC periodMs=-3 parse 非 null", r != null);
        eq("REFILL_PERIODIC periodMs=-3 describe", r == null ? null : r.describe(), "周期性恢复");

        // 未知键忽略；末尾分号；空 token
        r = ProbeResult.parse("foo=bar;;verdict=STABLE;baz=1;;restore=ok;");
        check("未知键/空 token parse 非 null", r != null);
        eq("未知键 verdict", r == null ? null : r.verdict, "STABLE");
        check("未知键 restoreOk", r != null && r.restoreOk);
    }

    /* ---------------- 非法输入 → null ---------------- */

    private static void testInvalid() {
        nil("null → null", ProbeResult.parse(null));
        nil("空串 → null", ProbeResult.parse(""));
        nil("纯空白 → null", ProbeResult.parse("   \t  "));
        nil("无 '=' → null", ProbeResult.parse("verdictSTABLE"));
        nil("无 '=' 带分号 → null", ProbeResult.parse("STABLE;REFILL_PERIODIC"));
        nil("verdict 缺失 → null", ProbeResult.parse("periodMs=17;changes=1;restore=ok"));
        nil("verdict 未知 → null", ProbeResult.parse("verdict=UNKNOWN;periodMs=1;restore=ok"));
        nil("verdict 小写 → null", ProbeResult.parse("verdict=stable;restore=ok"));
        nil("verdict 空 → null", ProbeResult.parse("verdict=;restore=ok"));
        nil("verdict 前后有值但枚举错 → null", ProbeResult.parse("verdict=REFILL;restore=ok"));

        nil("periodMs 非整数 → null", ProbeResult.parse("verdict=STABLE;periodMs=abc;restore=ok"));
        nil("periodMs 小数 → null", ProbeResult.parse("verdict=STABLE;periodMs=17.5;restore=ok"));
        nil("periodMs 空 → null", ProbeResult.parse("verdict=STABLE;periodMs=;restore=ok"));
        nil("changes 非整数 → null", ProbeResult.parse("verdict=STABLE;changes=x;restore=ok"));
        nil("samples 溢出 int → null", ProbeResult.parse("verdict=STABLE;samples=99999999999;restore=ok"));
        nil("elapsedMs 非整数 → null", ProbeResult.parse("verdict=STABLE;elapsedMs=--1;restore=ok"));
        nil("orig 非整数 → null", ProbeResult.parse("verdict=STABLE;orig=abc;restore=ok"));
        nil("orig 小数 → null", ProbeResult.parse("verdict=STABLE;orig=1.5;restore=ok"));
        nil("sentinel 非整数 → null", ProbeResult.parse("verdict=STABLE;sentinel=zzz;restore=ok"));
        nil("orig 超过 Long.MAX → null",
                ProbeResult.parse("verdict=STABLE;orig=9223372036854775808;restore=ok"));
        nil("sentinel 低于 Long.MIN → null",
                ProbeResult.parse("verdict=STABLE;sentinel=-9223372036854775809;restore=ok"));
    }

    /* ---------------- long 边界 ---------------- */

    private static void testLongBoundaries() {
        ProbeResult r = ProbeResult.parse("verdict=STABLE;orig=-1;sentinel=0;restore=ok");
        check("orig=-1 parse 非 null", r != null && r.orig == -1L);
        eqLong("orig=-1 值", r == null ? 0 : r.orig, -1L);
        eqLong("sentinel=0 值", r == null ? -1 : r.sentinel, 0L);

        r = ProbeResult.parse("verdict=STABLE;orig=" + Long.MAX_VALUE + ";sentinel=" + Long.MIN_VALUE
                + ";restore=ok");
        check("MAX/MIN parse 非 null", r != null);
        eqLong("orig=Long.MAX_VALUE", r == null ? 0 : r.orig, Long.MAX_VALUE);
        eqLong("sentinel=Long.MIN_VALUE", r == null ? 0 : r.sentinel, Long.MIN_VALUE);

        r = ProbeResult.parse("verdict=REFILL_OTHER;orig=-9223372036854775808;"
                + "sentinel=9223372036854775807;restore=fail");
        check("反向 MAX/MIN parse 非 null", r != null);
        eqLong("orig=Long.MIN_VALUE", r == null ? 0 : r.orig, Long.MIN_VALUE);
        eqLong("sentinel=Long.MAX_VALUE", r == null ? 0 : r.sentinel, Long.MAX_VALUE);
        check("反向 restoreOk=false", r != null && !r.restoreOk);

        // 负的 sentinel / 负的 orig 组合
        r = ProbeResult.parse("verdict=REFILL_PER_FRAME;orig=-2147483648;sentinel=-2147483647;restore=ok");
        check("负 int 范围 long 值", r != null && r.orig == -2147483648L && r.sentinel == -2147483647L);
    }

    /* ---------------- 未知 verdict 的 describe/action（反射造实例） ---------------- */

    private static void testUnknownVerdictFallback() {
        ProbeResult weird = null;
        try {
            Constructor<ProbeResult> c = ProbeResult.class.getDeclaredConstructor(
                    String.class, int.class, int.class, int.class,
                    long.class, long.class, int.class, boolean.class);
            c.setAccessible(true);
            weird = c.newInstance("MYSTERY", 0, 0, 0, 0L, 0L, 0, true);
        } catch (Throwable t) {
            System.out.println("[FAIL] 反射构造未知 verdict 实例失败: " + t);
            fail++;
            return;
        }
        eq("未知 verdict describe", weird.describe(), "未知结论：MYSTERY");
        eq("未知 verdict action", weird.suggestedAction(), "none");
        check("未知 verdict 不在已知枚举", !ProbeResult.isKnownVerdict("MYSTERY"));
        check("已知枚举判定 STABLE", ProbeResult.isKnownVerdict("STABLE"));
        check("已知枚举判定 RESTORE_FAILED", ProbeResult.isKnownVerdict("RESTORE_FAILED"));
        check("null 非已知枚举", !ProbeResult.isKnownVerdict(null));
    }

    public static void main(String[] args) {
        testSixVerdicts();
        testLenientFormat();
        testInvalid();
        testLongBoundaries();
        testUnknownVerdictFallback();

        System.out.println("ProbeResult 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }
}
