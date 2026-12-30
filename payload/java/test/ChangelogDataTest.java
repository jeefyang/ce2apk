package com.ce2apk.core;

import java.util.regex.Pattern;

/**
 * ChangelogData 主机自测（纯 Java）。
 * 跑法：bash payload/java/test.sh
 * 校验生成数据自洽：数组长度一致、按版本号从新到旧、每个版本都有描述、VERSION 与最新版本一致。
 */
public final class ChangelogDataTest {
    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("[FAIL] " + name);
        }
    }

    public static void main(String[] args) {
        check("VERSION 非空", ChangelogData.VERSION != null && !ChangelogData.VERSION.isEmpty());
        check("COUNT >= 2", ChangelogData.COUNT >= 2);
        check("VERSIONS 长度 == COUNT", ChangelogData.VERSIONS.length == ChangelogData.COUNT);
        check("DATES 长度 == COUNT", ChangelogData.DATES.length == ChangelogData.COUNT);
        check("TITLES 长度 == COUNT", ChangelogData.TITLES.length == ChangelogData.COUNT);
        check("NOTES 长度 == COUNT", ChangelogData.NOTES.length == ChangelogData.COUNT);

        check("VERSION == VERSIONS[0]", ChangelogData.VERSION.equals(ChangelogData.VERSIONS[0]));

        boolean formatOk = true;
        boolean dateOk = true;
        boolean titleOk = true;
        boolean notesOk = true;
        for (int i = 0; i < ChangelogData.COUNT; i++) {
            if (!Pattern.matches("\\d+\\.\\d+\\.\\d+(-[0-9A-Za-z.-]+)?", ChangelogData.VERSIONS[i])) {
                formatOk = false;
            }
            if (!Pattern.matches("\\d{4}-\\d{2}-\\d{2}", ChangelogData.DATES[i])) {
                dateOk = false;
                System.out.println("[FAIL] 日期格式: " + ChangelogData.DATES[i]);
            }
            if (ChangelogData.TITLES[i] == null || ChangelogData.TITLES[i].isEmpty()) {
                titleOk = false;
                System.out.println("[FAIL] 缺少标题: v" + ChangelogData.VERSIONS[i]);
            }
            String[] notes = ChangelogData.NOTES[i];
            if (notes == null || notes.length == 0) {
                notesOk = false;
                System.out.println("[FAIL] 缺少更新描述: v" + ChangelogData.VERSIONS[i]);
            } else {
                for (String n : notes) {
                    if (n == null || n.trim().isEmpty()) {
                        notesOk = false;
                        System.out.println("[FAIL] 空更新描述: v" + ChangelogData.VERSIONS[i]);
                    }
                }
            }
        }
        check("版本号格式 X.Y.Z", formatOk);
        check("日期格式 YYYY-MM-DD", dateOk);
        check("每个版本都有标题", titleOk);
        check("每个版本都有更新描述", notesOk);

        boolean sorted = true;
        for (int i = 1; i < ChangelogData.COUNT; i++) {
            if (compare(ChangelogData.VERSIONS[i - 1], ChangelogData.VERSIONS[i]) < 0) {
                sorted = false;
                System.out.println("[FAIL] 不是从新到旧: " + ChangelogData.VERSIONS[i - 1] + " < " + ChangelogData.VERSIONS[i]);
            }
        }
        check("按版本号从新到旧排序", sorted);

        boolean noDup = true;
        for (int i = 0; i < ChangelogData.COUNT; i++) {
            for (int j = i + 1; j < ChangelogData.COUNT; j++) {
                if (ChangelogData.VERSIONS[i].equals(ChangelogData.VERSIONS[j])) {
                    noDup = false;
                }
            }
        }
        check("版本号无重复", noDup);

        System.out.println("ChangelogData 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) {
            System.exit(1);
        }
    }

    /** 与 Patcher 端 VersionHistory 相同口径的语义版本比较。 */
    private static int compare(String a, String b) {
        String[] pa = split(a);
        String[] pb = split(b);
        int[] na = nums(pa[0]);
        int[] nb = nums(pb[0]);
        int len = Math.max(na.length, nb.length);
        for (int i = 0; i < len; i++) {
            int x = i < na.length ? na[i] : 0;
            int y = i < nb.length ? nb[i] : 0;
            if (x != y) {
                return x < y ? -1 : 1;
            }
        }
        if (pa[1].isEmpty() && pb[1].isEmpty()) return 0;
        if (pa[1].isEmpty()) return 1;
        if (pb[1].isEmpty()) return -1;
        return pa[1].compareTo(pb[1]);
    }

    private static String[] split(String v) {
        String s = v == null ? "" : v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        int cut = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '-' || c == '+') {
                cut = i;
                break;
            }
        }
        return new String[]{s.substring(0, cut), cut < s.length() ? s.substring(cut + 1) : ""};
    }

    private static int[] nums(String core) {
        if (core.isEmpty()) return new int[0];
        String[] segs = core.split("\\.");
        int[] out = new int[segs.length];
        for (int i = 0; i < segs.length; i++) {
            try {
                out[i] = Integer.parseInt(segs[i]);
            } catch (NumberFormatException e) {
                out[i] = 0;
            }
        }
        return out;
    }
}
