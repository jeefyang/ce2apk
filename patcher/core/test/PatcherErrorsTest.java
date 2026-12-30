package com.ce2apk.patcher;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * PatcherErrors 主机自测（纯 Java，不碰 Android API）。
 * 跑法：bash patcher/core/test_errors.sh
 * 失败时打印 [FAIL] 明细并以 exit 1 结束；全部通过打印 `PatcherErrors 自测：N 通过 / 0 失败`。
 */
public final class PatcherErrorsTest {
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

    private static void nonEmpty(String name, String got) {
        boolean ok = got != null && !got.trim().isEmpty();
        if (!ok) System.out.println("[FAIL] " + name + "  应为非空，实际=[" + got + "]");
        check(name, ok);
    }

    /* ---------------- 显式常量清单（与实现绑死） ---------------- */

    private static final String[] CONSTANTS = {
            PatcherErrors.OK,
            PatcherErrors.ERR_NOT_APK,
            PatcherErrors.ERR_NO_MANIFEST,
            PatcherErrors.ERR_AXML_MALFORMED,
            PatcherErrors.ERR_AXML_UNSUPPORTED,
            PatcherErrors.ERR_FINAL_CLASS,
            PatcherErrors.ERR_SPLIT,
            PatcherErrors.ERR_NO_DEX,
            PatcherErrors.ERR_MIN_SDK_TOO_LOW,
            PatcherErrors.ERR_ZIP_FAILED,
            PatcherErrors.ERR_ALIGN_FAILED,
            PatcherErrors.ERR_SIGN_FAILED,
            PatcherErrors.ERR_SELFCHECK_FAILED,
            PatcherErrors.ERR_NO_PAYLOAD,
            PatcherErrors.ERR_ABI_MISMATCH,
            PatcherErrors.ERR_LIB_COLLISION,
            PatcherErrors.ERR_ZIP_LIMIT,
            PatcherErrors.ERR_IO,
    };

    private static final String ADVICE_UNKNOWN = "请把错误码反馈给开发者";

    /* ---------------- 反射：拿所有 public static final String 常量 ---------------- */

    private static List<String> reflectCodes() {
        List<String> codes = new ArrayList<String>();
        for (Field f : PatcherErrors.class.getDeclaredFields()) {
            int m = f.getModifiers();
            if (Modifier.isPublic(m) && Modifier.isStatic(m) && Modifier.isFinal(m)
                    && f.getType() == String.class) {
                try {
                    f.setAccessible(true);
                    Object v = f.get(null);
                    if (v instanceof String) codes.add((String) v);
                } catch (IllegalAccessException e) {
                    fail++;
                    System.out.println("[FAIL] 反射读取字段失败: " + f.getName() + " (" + e + ")");
                }
            }
        }
        return codes;
    }

    public static void main(String[] args) {
        List<String> reflected = reflectCodes();

        /* 0) 反射拿到的常量个数与显式清单一致（显式清单没漏） */
        check("反射发现常量个数 > 0", reflected.size() > 0);
        check("反射常量个数 == 显式清单长度 (" + reflected.size() + " vs " + CONSTANTS.length + ")",
                reflected.size() == CONSTANTS.length);
        for (String c : CONSTANTS) {
            check("显式清单里的 [" + c + "] 是 public static final String 常量", reflected.contains(c));
        }
        for (String c : reflected) {
            boolean inList = false;
            for (String e : CONSTANTS) {
                if (e.equals(c)) { inList = true; break; }
            }
            check("反射常量 [" + c + "] 已列入显式清单", inList);
        }

        /* 1) 每个常量：message 非空、advice 非空 */
        for (String c : CONSTANTS) {
            String msg = PatcherErrors.message(c);
            String adv = PatcherErrors.advice(c);
            nonEmpty("message(" + c + ") 非空", msg);
            nonEmpty("advice(" + c + ") 非空", adv);
            check("message(" + c + ") 不是未知错误兜底", msg != null && !msg.startsWith("未知错误"));
            check("advice(" + c + ") 不是未知兜底", !ADVICE_UNKNOWN.equals(adv));
            check("message(" + c + ") 可重复调用稳定", msg != null && msg.equals(PatcherErrors.message(c)));
            check("advice(" + c + ") 可重复调用稳定", adv != null && adv.equals(PatcherErrors.advice(c)));
        }

        /* 2) 不同 code 的 message 互不相同；advice 也互不相同 */
        Map<String, String> msgOwner = new LinkedHashMap<String, String>();
        Map<String, String> advOwner = new LinkedHashMap<String, String>();
        for (String c : CONSTANTS) {
            String msg = PatcherErrors.message(c);
            String adv = PatcherErrors.advice(c);
            String prevMsg = msgOwner.put(msg, c);
            if (prevMsg != null) {
                System.out.println("[FAIL] message 重复: [" + prevMsg + "] 与 [" + c + "] 都是 [" + msg + "]");
                fail++;
                // 不额外 pass
            } else {
                pass++;
            }
            String prevAdv = advOwner.put(adv, c);
            if (prevAdv != null) {
                System.out.println("[FAIL] advice 重复: [" + prevAdv + "] 与 [" + c + "] 都是 [" + adv + "]");
                fail++;
            } else {
                pass++;
            }
        }

        /* 3) 未知 code 行为 */
        eq("message(null) == 未知错误", PatcherErrors.message(null), "未知错误");
        eq("advice(null) == 反馈给开发者", PatcherErrors.advice(null), ADVICE_UNKNOWN);
        eq("message(\"\") == 未知错误：", PatcherErrors.message(""), "未知错误：");
        eq("advice(\"\") == 反馈给开发者", PatcherErrors.advice(""), ADVICE_UNKNOWN);
        eq("message(\"XYZ\") == 未知错误：XYZ", PatcherErrors.message("XYZ"), "未知错误：XYZ");
        eq("advice(\"XYZ\") == 反馈给开发者", PatcherErrors.advice("XYZ"), ADVICE_UNKNOWN);
        eq("message(\"err_io\") == 未知错误：err_io", PatcherErrors.message("err_io"), "未知错误：err_io");
        eq("advice(\"err_io\") == 反馈给开发者", PatcherErrors.advice("err_io"), ADVICE_UNKNOWN);
        eq("message(\" OK\") == 未知错误： OK", PatcherErrors.message(" OK"), "未知错误： OK");
        eq("advice(\" OK\") == 反馈给开发者", PatcherErrors.advice(" OK"), ADVICE_UNKNOWN);
        check("message(\"XYZ\") 以 未知错误： 开头", PatcherErrors.message("XYZ").startsWith("未知错误："));
        check("message(\"XYZ\") 还不是兜底空串", !PatcherErrors.message("XYZ").trim().isEmpty());
        nonEmpty("advice(\"这是一串很长的未知错误码\") 非空",
                PatcherErrors.advice("这是一串很长的未知错误码"));
        eq("advice(\"这是一串很长的未知错误码\") == 反馈给开发者",
                PatcherErrors.advice("这是一串很长的未知错误码"), ADVICE_UNKNOWN);

        /* 4) 反射遍历：每个 public static final String 常量都能拿到非空 message/advice */
        for (String c : reflected) {
            String msg = PatcherErrors.message(c);
            String adv = PatcherErrors.advice(c);
            nonEmpty("反射 message(" + c + ") 非空", msg);
            nonEmpty("反射 advice(" + c + ") 非空", adv);
            boolean implemented = msg != null && !msg.startsWith("未知错误");
            if (!implemented) {
                System.out.println("[FAIL] 反射常量 unmatched: " + c + " → message=[" + msg
                        + "]（新增常量忘了在 PatcherErrors 里补 message/advice）");
            }
            check("反射常量 [" + c + "] 已实现 message/advice", implemented);
        }

        /* 5) 几个关键语义（防止文案退化成泛泛而谈） */
        check("OK 的 message 含 注入", PatcherErrors.message(PatcherErrors.OK).contains("注入"));
        check("ERR_NOT_APK 的 advice 含 APK", PatcherErrors.advice(PatcherErrors.ERR_NOT_APK).contains("APK"));
        check("message 与 advice 不是同一句（OK）",
                !PatcherErrors.message(PatcherErrors.OK).equals(PatcherErrors.advice(PatcherErrors.OK)));
        check("所有常量的 message != advice（带兜底校验）", messageEqualsAdviceCount() == 0);

        System.out.println("PatcherErrors 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) System.exit(1);
    }

    private static int messageEqualsAdviceCount() {
        int same = 0;
        for (String c : CONSTANTS) {
            if (PatcherErrors.message(c).equals(PatcherErrors.advice(c))) {
                System.out.println("[FAIL] message 与 advice 相同: " + c);
                same++;
            }
        }
        return same;
    }
}
