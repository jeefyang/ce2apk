package com.ce2apk.patcher;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * VersionHistory 主机自测（纯 Java，不碰 Android API）。
 * 跑法：bash patcher/core/test_version.sh
 * 覆盖：JSON 解析（乱序输入 → 按版本号倒序）、版本号比较、转义、非法输入、仓库根 CHANGELOG.json 完整性。
 */
public final class VersionHistoryTest {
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

    private static void eq(String name, String got, String exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    private static void expectThrows(String name, String json) {
        try {
            VersionHistory.parse(json);
            System.out.println("[FAIL] " + name + "  应当抛 IllegalArgumentException");
            fail++;
        } catch (IllegalArgumentException expected) {
            pass++;
        }
    }

    public static void main(String[] args) throws Exception {
        // ---- 1. 版本号比较 ----
        check("0.10.0 > 0.9.0", VersionHistory.compareVersions("0.10.0", "0.9.0") > 0);
        check("1.0.0 > 0.9.9", VersionHistory.compareVersions("1.0.0", "0.9.9") > 0);
        check("0.7.0 == 0.7", VersionHistory.compareVersions("0.7.0", "0.7") == 0);
        check("v0.7.0 == 0.7.0", VersionHistory.compareVersions("v0.7.0", "0.7.0") == 0);
        check("0.7.0 > 0.7.0-beta", VersionHistory.compareVersions("0.7.0", "0.7.0-beta") > 0);
        check("0.7.0-rc2 > 0.7.0-beta", VersionHistory.compareVersions("0.7.0-rc2", "0.7.0-beta") > 0);
        check("0.6.0 < 0.7.0", VersionHistory.compareVersions("0.6.0", "0.7.0") < 0);

        // ---- 2. 乱序输入 → 最新在前 ----
        String json = "{"
                + "\"version\":\"0.7.0\","
                + "\"versionCode\":2,"
                + "\"releases\":["
                + "  {\"version\":\"0.5.0\",\"date\":\"2026-12-01\",\"title\":\"旧版\",\"notes\":[\"a\"]},"
                + "  {\"version\":\"0.10.0\",\"date\":\"2026-12-28\",\"title\":\"最新\",\"notes\":[\"b\",\"c\"]},"
                + "  {\"version\":\"0.7.0\",\"date\":\"2026-12-30\",\"title\":\"当前\",\"notes\":[\"d\"]}"
                + "]}";
        VersionHistory.Snapshot snap = VersionHistory.parse(json);
        eq("当前版本", snap.version, "0.7.0");
        check("versionCode", snap.versionCode == 2);
        check("版本数量=3", snap.releases.size() == 3);
        eq("最新在前 #0", snap.releases.get(0).version, "0.10.0");
        eq("其次 #1", snap.releases.get(1).version, "0.7.0");
        eq("最旧 #2", snap.releases.get(2).version, "0.5.0");
        eq("notes 保留", snap.releases.get(0).notes.get(1), "c");
        eq("title 读取", snap.releases.get(1).title, "当前");
        eq("date 读取", snap.releases.get(1).date, "2026-12-30");
        eq("latest() 定位当前版本", snap.latest().version, "0.7.0");

        // ---- 3. 缺省 version 时取最新 release 的版本号 ----
        VersionHistory.Snapshot noVer = VersionHistory.parse(
                "{\"releases\":[{\"version\":\"1.2.0\"},{\"version\":\"1.10.0\"}]}");
        eq("缺省 version", noVer.version, "1.10.0");
        check("缺省 versionCode=1", noVer.versionCode == 1);
        eq("大小写/缺字段容错 title 空", noVer.releases.get(0).title, "");

        // ---- 4. 转义与换行 ----
        VersionHistory.Snapshot esc = VersionHistory.parse(
                "{\"releases\":[{\"version\":\"1.0.0\",\"title\":\"\\u66f4\\u65b0\",\"notes\":[\"line1\\nline2\\t\\\"q\\\"\"]}]}");
        eq("\\u 转义", esc.releases.get(0).title, "更新");
        eq("\\n \\t \\\" 转义", esc.releases.get(0).notes.get(0), "line1\nline2\t\"q\"");

        // ---- 5. 非法输入 ----
        expectThrows("null", null);
        expectThrows("空串", "");
        expectThrows("非对象顶层", "[1,2,3]");
        expectThrows("缺 releases", "{\"version\":\"1.0.0\"}");
        expectThrows("releases 为空", "{\"releases\":[]}");
        expectThrows("release 缺 version", "{\"releases\":[{\"title\":\"x\"}]}");
        expectThrows("JSON 截断", "{\"releases\":[{\"version\":\"1.0.0\"}");

        // ---- 6. 仓库根 CHANGELOG.json 必须合法且自洽 ----
        File root = new File(args.length > 0 ? args[0] : "CHANGELOG.json");
        if (!root.isFile()) {
            System.out.println("[FAIL] 找不到 " + root.getAbsolutePath());
            fail++;
        } else {
            String text = readFile(root);
            VersionHistory.Snapshot real = VersionHistory.parse(text);
            check("CHANGELOG 至少 2 个版本", real.releases.size() >= 2);
            eq("CHANGELOG.version == 最新 release", real.version, real.releases.get(0).version);
            check("CHANGELOG.versionCode >= 1", real.versionCode >= 1);
            boolean sorted = true;
            for (int i = 1; i < real.releases.size(); i++) {
                if (VersionHistory.compareVersions(real.releases.get(i - 1).version, real.releases.get(i).version) < 0) {
                    sorted = false;
                }
                if (real.releases.get(i).notes.isEmpty()) {
                    System.out.println("[FAIL] v" + real.releases.get(i).version + " 缺少更新描述");
                    fail++;
                }
                if (real.releases.get(i).date.isEmpty()) {
                    System.out.println("[FAIL] v" + real.releases.get(i).version + " 缺少日期");
                    fail++;
                }
            }
            check("CHANGELOG 按最新排序", sorted);
            check("最新版本有更新描述", !real.releases.get(0).notes.isEmpty());
        }

        // ---- 7. sortNewestFirst 不改动入参 ----
        List<VersionHistory.Release> input = new ArrayList<VersionHistory.Release>(Arrays.asList(
                new VersionHistory.Release("0.1.0", "", "", null),
                new VersionHistory.Release("2.0.0", "", "", null)));
        List<VersionHistory.Release> sorted = VersionHistory.sortNewestFirst(input);
        eq("排序结果最新在前", sorted.get(0).version, "2.0.0");
        eq("入参保持原序", input.get(0).version, "0.1.0");

        System.out.println("VersionHistory 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static String readFile(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        }
    }
}
