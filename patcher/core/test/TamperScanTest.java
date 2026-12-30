package com.ce2apk.patcher;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * TamperScan 主机自测（纯 Java，不碰 Android API）。
 * 跑法：bash patcher/core/test_tamper.sh
 * 全部通过时打印 `TamperScan 自测：N 通过 / 0 失败`；有失败时先打印 [FAIL] 明细并以 exit 1 结束。
 *
 * 排序约定（与 TamperScan.scan 一致）：count 降序 → 首次出现位置升序 → keyword 字典序升序。
 * 计数约定：非重叠匹配（命中后按关键词长度前进）。
 * summary 约定：每个 kind 取 count 最高的一条，按 hits 顺序最多列 3 个 kind，用 " · " 连接。
 */
public final class TamperScanTest {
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

    private static void eq(String name, Object got, Object exp) {
        boolean ok = exp == null ? got == null : exp.equals(got);
        if (!ok) System.out.println("[FAIL] " + name + "  期望=[" + exp + "] 实际=[" + got + "]");
        check(name, ok);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int off = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, off, p.length);
            off += p.length;
        }
        return out;
    }

    private static TamperScan.Hit find(TamperScan.Hit[] hits, String keyword) {
        for (TamperScan.Hit h : hits) {
            if (h.keyword.equals(keyword)) return h;
        }
        return null;
    }

    private static boolean has(TamperScan.Hit[] hits, String keyword) {
        return find(hits, keyword) != null;
    }

    /* ---------------- 关键词表（与实现绑死的镜像） ---------------- */

    private static final String[][] KEYWORDS = {
            {"SIGNATURE", "getPackageInfo"},
            {"SIGNATURE", "GET_SIGNATURES"},
            {"SIGNATURE", "GET_SIGNING_CERTIFICATES"},
            {"SIGNATURE", "signature"},
            {"SIGNATURE", "signingInfo"},
            {"HASH", "MessageDigest"},
            {"HASH", "SHA-256"},
            {"HASH", "getInstallerPackageName"},
            {"HASH", "CRC32"},
            {"HASH", "sourceDir"},
            {"DEBUG", "isDebuggerConnected"},
            {"DEBUG", "waitingForDebugger"},
            {"DEBUG", "TracerPid"},
            {"DEBUG", "ro.debuggable"},
            {"DEBUG", "android.os.Debug"},
            {"EMULATOR", "goldfish"},
            {"EMULATOR", "ranchu"},
            {"EMULATOR", "qemu"},
            {"EMULATOR", "ro.kernel.qemu"},
            {"EMULATOR", "Build.FINGERPRINT"},
            {"EMULATOR", "generic_x86"},
            {"HOOK", "de.robv.android.xposed"},
            {"HOOK", "XposedBridge"},
            {"HOOK", "frida"},
            {"HOOK", "frida-gadget"},
            {"HOOK", "re.frida.server"},
            {"ROOT", "RootBeer"},
            {"ROOT", "test-keys"},
            {"ROOT", "magisk"},
            {"ROOT", "superuser"},
            {"ROOT", "busybox"},
    };

    private static String upper(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            sb.append(c >= 'a' && c <= 'z' ? (char) (c - 32) : c);
        }
        return sb.toString();
    }

    private static String alternate(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean up = (i % 2 == 0);
            if (c >= 'a' && c <= 'z' && up) c = (char) (c - 32);
            else if (c >= 'A' && c <= 'Z' && !up) c = (char) (c + 32);
            sb.append(c);
        }
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        String repoRoot = args.length > 0 ? args[0] : ".";
        testEmptyAndNull();
        testKeywordTableSanity();
        testEachKeywordAndCase();
        testCounts();
        testSorting();
        testSplitDoesNotMatch();
        testSummary();
        testRealDex(repoRoot);

        System.out.println();
        System.out.println("TamperScan 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail != 0) System.exit(1);
    }

    /* ---------------- 空 / 无命中 ---------------- */

    private static void testEmptyAndNull() {
        eq("null blob → 长度 0", TamperScan.scan(null).length, 0);
        eq("空 blob → 长度 0", TamperScan.scan(new byte[0]).length, 0);
        eq("无命中 blob → 长度 0",
                TamperScan.scan(bytes("hello world, nothing to see here 1234567890")).length, 0);
        eq("全 0xFF 二进制 → 长度 0", TamperScan.scan(new byte[]{-1, -2, 0, -1, 65, 66}).length, 0);
        // 过短的串不应被当成关键词
        eq("孤立的 \"su\" 不命中", TamperScan.scan(bytes("path=/system/xbin/su\n")).length, 0);
        eq("孤立的 \"APK\" 不命中", TamperScan.scan(bytes("APK")).length, 0);
    }

    /* ---------------- 关键词表本身 ---------------- */

    private static void testKeywordTableSanity() {
        int tooShort = 0;
        int dup = 0;
        List<String> seen = new ArrayList<String>();
        for (String[] kv : KEYWORDS) {
            if (kv[1].length() < 4) {
                tooShort++;
                System.out.println("[FAIL] 关键词过短: " + kv[1]);
            }
            String lower = kv[1].toLowerCase(java.util.Locale.ROOT);
            if (seen.contains(lower)) {
                dup++;
                System.out.println("[FAIL] 关键词重复: " + kv[1]);
            }
            seen.add(lower);
        }
        eq("关键词全部长度 >= 4", tooShort, 0);
        eq("关键词无大小写重复", dup, 0);
        eq("关键词总数 31", KEYWORDS.length, 31);
        int kinds = 0;
        for (String k : new String[]{"SIGNATURE", "HASH", "DEBUG", "EMULATOR", "HOOK", "ROOT"}) {
            for (String[] kv : KEYWORDS) if (kv[0].equals(k)) { kinds++; break; }
        }
        eq("覆盖 6 个类别", kinds, 6);
    }

    /* ---------------- 每条关键词 + 大小写混合 ---------------- */

    private static void testEachKeywordAndCase() {
        for (String[] kv : KEYWORDS) {
            String kind = kv[0];
            String kw = kv[1];

            // 原样
            TamperScan.Hit[] h1 = TamperScan.scan(concat(bytes("xxx"), bytes(kw), bytes("yyy")));
            TamperScan.Hit hit1 = find(h1, kw);
            check("命中 " + kw + " [原样]", hit1 != null && kind.equals(hit1.kind));

            // 全小写
            String lo = kw.toLowerCase(java.util.Locale.ROOT);
            TamperScan.Hit[] h2 = TamperScan.scan(concat(bytes("\u0001"), bytes(lo), bytes("\u0002")));
            TamperScan.Hit hit2 = find(h2, kw);
            check("命中 " + kw + " [全小写]", hit2 != null && kind.equals(hit2.kind));

            // 全大写
            String up = upper(kw);
            TamperScan.Hit[] h3 = TamperScan.scan(concat(bytes("\u0003"), bytes(up), bytes("\u0004")));
            TamperScan.Hit hit3 = find(h3, kw);
            check("命中 " + kw + " [全大写]", hit3 != null && kind.equals(hit3.kind));

            // 大小写交替
            String alt = alternate(kw);
            TamperScan.Hit[] h4 = TamperScan.scan(concat(bytes("[]"), bytes(alt), bytes("{}")));
            TamperScan.Hit hit4 = find(h4, kw);
            check("命中 " + kw + " [交替大小写]", hit4 != null && kind.equals(hit4.kind));

            // 紧贴边界（位于 blob 末尾）
            TamperScan.Hit[] h5 = TamperScan.scan(bytes(kw));
            check("命中 " + kw + " [独占 blob]", has(h5, kw));
        }
    }

    /* ---------------- 出现次数 ---------------- */

    private static void testCounts() {
        TamperScan.Hit[] h = TamperScan.scan(
                bytes("frida....frida....frida"));
        TamperScan.Hit f = find(h, "frida");
        check("frida 出现 3 次", f != null && f.count == 3);
        eq("frida 只保留一条 Hit", h.length, 1);

        TamperScan.Hit[] h2 = TamperScan.scan(bytes(
                "TracerPid=0;TracerPid=1;FrIdA;tracerpid"));
        TamperScan.Hit tp = find(h2, "TracerPid");
        check("TracerPid 大小写混合共 3 次", tp != null && tp.count == 3);
        TamperScan.Hit fr = find(h2, "frida");
        check("frida 大小写混合 1 次", fr != null && fr.count == 1);

        // 非重叠计数：关键词 "frida" 在 "fridafrida" 里算 2 次
        TamperScan.Hit[] h3 = TamperScan.scan(bytes("fridafrida"));
        TamperScan.Hit f3 = find(h3, "frida");
        check("紧邻重复按非重叠计 2 次", f3 != null && f3.count == 2);

        // 更长的关键词 "frida-gadget" 的出现不应导致 "frida" 被漏记
        TamperScan.Hit[] h4 = TamperScan.scan(bytes("frida-gadget and ryserver"));
        TamperScan.Hit fg = find(h4, "frida-gadget");
        check("frida-gadget 1 次", fg != null && fg.count == 1);
        TamperScan.Hit f4 = find(h4, "frida");
        check("frida-gadget 内的 frida 也被记 1 次", f4 != null && f4.count == 1);

        // 重复 5 次
        TamperScan.Hit[] h5 = TamperScan.scan(bytes(
                "magisk magisk magisk magisk magisk"));
        TamperScan.Hit mg = find(h5, "magisk");
        check("magisk 5 次", mg != null && mg.count == 5);
    }

    /* ---------------- 排序 ---------------- */

    private static void testSorting() {
        // count 降序
        TamperScan.Hit[] h = TamperScan.scan(bytes(
                "goldfish goldfish goldfish goldfish goldfish"
                        + " TracerPid TracerPid TracerPid"
                        + " magisk"));
        eq("3 条命中", h.length, 3);
        eq("排序[0] = goldfish", h[0].keyword, "goldfish");
        eq("排序[0].count = 5", h[0].count, 5);
        eq("排序[1] = TracerPid", h[1].keyword, "TracerPid");
        eq("排序[1].count = 3", h[1].count, 3);
        eq("排序[2] = magisk", h[2].keyword, "magisk");
        eq("排序[2].count = 1", h[2].count, 1);
        check("count 单调不增", h[0].count >= h[1].count && h[1].count >= h[2].count);

        // 同 count 时按首次出现位置升序
        TamperScan.Hit[] h2 = TamperScan.scan(bytes(
                "TracerPid .... magisk .... qemu .... busybox"));
        eq("同 count 4 条", h2.length, 4);
        eq("同 count 位置[0] = TracerPid", h2[0].keyword, "TracerPid");
        eq("同 count 位置[1] = magisk", h2[1].keyword, "magisk");
        eq("同 count 位置[2] = qemu", h2[2].keyword, "qemu");
        eq("同 count 位置[3] = busybox", h2[3].keyword, "busybox");

        // 同 count 同位置不可能发生（一个位置只属于一个关键词），字典序只作兜底
        // 乱序大 blob 仍然保持 count 降序
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) sb.append("busybox ");
        sb.append("XposedBridge XposedBridge XposedBridge ");
        for (int i = 0; i < 7; i++) sb.append("getPackageInfo ");
        TamperScan.Hit[] h3 = TamperScan.scan(bytes(sb.toString()));
        eq("大 blob 3 条", h3.length, 3);
        eq("大 blob[0] = getPackageInfo×7", h3[0].keyword + "×" + h3[0].count, "getPackageInfo×7");
        eq("大 blob[1] = busybox×4", h3[1].keyword + "×" + h3[1].count, "busybox×4");
        eq("大 blob[2] = XposedBridge×3", h3[2].keyword + "×" + h3[2].count, "XposedBridge×3");
        check("大 blob kind 正确",
                "SIGNATURE".equals(h3[0].kind)
                        && "ROOT".equals(h3[1].kind)
                        && "HOOK".equals(h3[2].kind));
    }

    /* ---------------- 关键词不能被拆开匹配 ---------------- */

    private static void testSplitDoesNotMatch() {
        for (String[] kv : KEYWORDS) {
            String kw = kv[1];
            int mid = kw.length() / 2;
            String first = kw.substring(0, mid);
            String second = kw.substring(mid);
            byte[] blob = concat(bytes(first), new byte[]{0}, bytes(second));
            TamperScan.Hit[] h = TamperScan.scan(blob);
            check("拆开不命中 " + kw + " (" + first + "|" + second + ")", !has(h, kw));

            // 用空格分隔
            byte[] blob2 = concat(bytes(first), new byte[]{' '}, bytes(second));
            TamperScan.Hit[] h2 = TamperScan.scan(blob2);
            check("空格拆开不命中 " + kw, !has(h2, kw));
        }

        // 明确例子：fri + da 不算 frida
        check("\"fri\"+\"da\" 不算 frida",
                !has(TamperScan.scan(bytes("fri\0da")), "frida"));
        // 中间隔着别的字符也不算
        check("\"frida\" 中间插字符不算",
                !has(TamperScan.scan(bytes("friXda")), "frida"));
        // 前后截断不算（frida 的 rida 只有 4 字节）
        check("\"rida\" 不算 frida", !has(TamperScan.scan(bytes("rida")), "frida"));
        // 全部关键词拼在一起但每个都被 0 字节隔开 → 不命中任何关键词
        byte[] parts = new byte[0];
        for (String[] kv : KEYWORDS) {
            parts = concat(parts, new byte[]{0}, bytes(kv[1]), new byte[]{0});
        }
        // 这里每个关键词本身是完整的（被 0 隔开），应当全部命中，检查数量 = 关键词数
        eq("NUL 分隔的完整关键词全部命中", TamperScan.scan(parts).length, KEYWORDS.length);
    }

    /* ---------------- summary ---------------- */

    private static void testSummary() {
        eq("summary(null) = \"\"", TamperScan.summary(null), "");
        eq("summary(空数组) = \"\"", TamperScan.summary(new TamperScan.Hit[0]), "");
        eq("summary(无命中 blob) = \"\"", TamperScan.summary(TamperScan.scan(bytes("plain text"))), "");

        TamperScan.Hit[] h = TamperScan.scan(bytes("getPackageInfo getPackageInfo getPackageInfo TracerPid"));
        String s = TamperScan.summary(h);
        check("summary 含 签名校验", s.contains("签名校验"));
        check("summary 含 getPackageInfo×3", s.contains("getPackageInfo×3"));
        check("summary 含 调试检测", s.contains("调试检测"));
        check("summary 含 TracerPid×1", s.contains("TracerPid×1"));
        eq("summary 两条用 · 连接", s, "签名校验(getPackageInfo×3) · 调试检测(TracerPid×1)");

        // 各 kind 中文名
        eq("SIGNATURE 中文名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("SIGNATURE", "getPackageInfo", 2)}),
                "签名校验(getPackageInfo×2)");
        eq("HASH 中文名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("HASH", "MessageDigest", 1)}),
                "APK 自哈希(MessageDigest×1)");
        eq("DEBUG 中文名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("DEBUG", "TracerPid", 1)}),
                "调试检测(TracerPid×1)");
        eq("EMULATOR 中文名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("EMULATOR", "qemu", 1)}),
                "模拟器检测(qemu×1)");
        eq("HOOK 中文名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("HOOK", "frida", 1)}),
                "Hook 检测(frida×1)");
        eq("ROOT 中文名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("ROOT", "magisk", 1)}),
                "root 检测(magisk×1)");
        eq("未知 kind 用原名", TamperScan.summary(new TamperScan.Hit[]{new TamperScan.Hit("WEIRD", "abc", 1)}),
                "WEIRD(abc×1)");

        // >3 类时最多 3 个
        TamperScan.Hit[] many = TamperScan.scan(bytes(
                "getPackageInfo getPackageInfo MessageDigest TracerPid qemu frida magisk"));
        check("多类 blob 命中 >= 6 条", many.length >= 6);
        String ms = TamperScan.summary(many);
        eq("summary 最多 3 个 kind", ms.split(" · ").length, 3);
        check("summary 前 3 个 kind 顺序：签名校验/APK 自哈希/调试检测",
                ms.startsWith("签名校验(") && ms.contains("APK 自哈希(") && ms.contains("调试检测("));
        check("summary 不包含第 4 个 kind", !ms.contains("模拟器检测"));

        // 同一 kind 多条时只列 count 最高的那条
        TamperScan.Hit[] same = TamperScan.scan(bytes("frida frida frida magisk"));
        String sameSum = TamperScan.summary(same);
        eq("同 kind 只列最高", sameSum, "Hook 检测(frida×3) · root 检测(magisk×1)");
    }

    /* ---------------- 真实 dex ---------------- */

    private static void testRealDex(String repoRoot) {
        File dex = new File(repoRoot, "tools/m0/build/payload.dex");
        if (!dex.isFile()) {
            System.out.println("[SKIP] 未找到 " + dex.getPath() + "，跳过真实 dex 扫描");
            check("真实 dex 缺失时跳过", true);
            return;
        }
        byte[] blob;
        try {
            blob = readAll(dex);
        } catch (IOException e) {
            System.out.println("[FAIL] 读取真实 dex 失败: " + e);
            check("真实 dex 可读", false);
            return;
        }
        check("真实 dex 非空 (size=" + blob.length + ")", blob.length > 0);
        TamperScan.Hit[] hits = null;
        boolean threw = false;
        try {
            hits = TamperScan.scan(blob);
        } catch (RuntimeException e) {
            threw = true;
            System.out.println("[FAIL] 真实 dex scan 抛异常: " + e);
        }
        check("真实 dex scan 不抛异常", !threw && hits != null);
        String sum = null;
        boolean threw2 = false;
        try {
            sum = TamperScan.summary(hits);
        } catch (RuntimeException e) {
            threw2 = true;
            System.out.println("[FAIL] 真实 dex summary 抛异常: " + e);
        }
        check("真实 dex summary 不抛异常", !threw2 && sum != null);
        System.out.println("真实 dex 扫描：命中 " + hits.length + " 条"
                + (hits.length == 0 ? "" : "，summary=[" + sum + "]"));
        for (TamperScan.Hit h : hits) {
            System.out.println("  - " + h.kind + " / " + h.keyword + " ×" + h.count);
        }
        // 排序在真实数据上也必须成立
        boolean sorted = true;
        for (int i = 1; i < hits.length; i++) {
            if (hits[i - 1].count < hits[i].count) sorted = false;
        }
        check("真实 dex 命中按 count 降序", sorted);
    }

    private static byte[] readAll(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        try {
            long len = f.length();
            if (len > Integer.MAX_VALUE) throw new IOException("too large");
            byte[] buf = new byte[(int) len];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            if (off == buf.length) return buf;
            byte[] out = new byte[off];
            System.arraycopy(buf, 0, out, 0, off);
            return out;
        } finally {
            in.close();
        }
    }
}
