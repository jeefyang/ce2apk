package com.ce2apk.patcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 反校验指纹扫描（M7 / F-901，P2，只做「检测 + 提示」，不自动 patch）。
 * 在 dex / so 的字节里检索签名校验、APK 自哈希、调试器 / 模拟器检测、TracerPid 等特征字符串。
 */
public final class TamperScan {
    private TamperScan() {}

    /** 一条命中（kind 是类别，keyword 是命中的特征串，count 是出现次数） */
    public static final class Hit {
        public final String kind;
        public final String keyword;
        public final int count;
        public Hit(String kind, String keyword, int count) {
            this.kind = kind; this.keyword = keyword; this.count = count;
        }
    }

    /** 类别常量（与 docs/02 的 F-901 建议一致） */
    private static final String KIND_SIGNATURE = "SIGNATURE";
    private static final String KIND_HASH = "HASH";
    private static final String KIND_DEBUG = "DEBUG";
    private static final String KIND_EMULATOR = "EMULATOR";
    private static final String KIND_HOOK = "HOOK";
    private static final String KIND_ROOT = "ROOT";

    /**
     * 关键词表：{kind, keyword}。全部长度 >= 4，避免 "su"、"APK" 这类过短串大量误报。
     * 匹配大小写不敏感，所以 "signature" / "Signature" 只留一条。
     */
    private static final String[][] KEYWORDS = {
            // 签名校验
            {KIND_SIGNATURE, "getPackageInfo"},
            {KIND_SIGNATURE, "GET_SIGNATURES"},
            {KIND_SIGNATURE, "GET_SIGNING_CERTIFICATES"},
            {KIND_SIGNATURE, "signature"},
            {KIND_SIGNATURE, "signingInfo"},
            // APK 自哈希 / 安装来源
            {KIND_HASH, "MessageDigest"},
            {KIND_HASH, "SHA-256"},
            {KIND_HASH, "getInstallerPackageName"},
            {KIND_HASH, "CRC32"},
            {KIND_HASH, "sourceDir"},
            // 调试器检测
            {KIND_DEBUG, "isDebuggerConnected"},
            {KIND_DEBUG, "waitingForDebugger"},
            {KIND_DEBUG, "TracerPid"},
            {KIND_DEBUG, "ro.debuggable"},
            {KIND_DEBUG, "android.os.Debug"},
            // 模拟器检测
            {KIND_EMULATOR, "goldfish"},
            {KIND_EMULATOR, "ranchu"},
            {KIND_EMULATOR, "qemu"},
            {KIND_EMULATOR, "ro.kernel.qemu"},
            {KIND_EMULATOR, "Build.FINGERPRINT"},
            {KIND_EMULATOR, "generic_x86"},
            // Hook 检测
            {KIND_HOOK, "de.robv.android.xposed"},
            {KIND_HOOK, "XposedBridge"},
            {KIND_HOOK, "frida"},
            {KIND_HOOK, "frida-gadget"},
            {KIND_HOOK, "re.frida.server"},
            // root 检测
            {KIND_ROOT, "RootBeer"},
            {KIND_ROOT, "test-keys"},
            {KIND_ROOT, "magisk"},
            {KIND_ROOT, "superuser"},
            {KIND_ROOT, "busybox"},
    };

    /** 预计算的小写 ASCII 关键词字节，避免每次扫描重复转换。 */
    private static final byte[][] KEYWORD_LOWER = new byte[KEYWORDS.length][];

    static {
        for (int i = 0; i < KEYWORDS.length; i++) {
            KEYWORD_LOWER[i] = lowerAscii(KEYWORDS[i][1]);
        }
    }

    /** 中间候选：多记一个 first（首次出现位置），排序后不暴露到 Hit 里。 */
    private static final class Cand {
        final String kind;
        final String keyword;
        final int count;
        final int first;
        Cand(String kind, String keyword, int count, int first) {
            this.kind = kind;
            this.keyword = keyword;
            this.count = count;
            this.first = first;
        }
    }

    private static byte[] lowerAscii(String s) {
        byte[] out = new byte[s.length()];
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            out[i] = (byte) ((c >= 'A' && c <= 'Z') ? c + 32 : c);
        }
        return out;
    }

    /** 单字节 ASCII 小写化：只有 A-Z 折算，其余原样返回。 */
    private static int lowerByte(byte b) {
        int v = b & 0xFF;
        return (v >= 'A' && v <= 'Z') ? v + 32 : v;
    }

    /**
     * 在 blob 中按字节做大小写不敏感的 ASCII 子串检索；命中后按关键词长度前进（非重叠计数）。
     * 返回 {count, firstPos}，未命中返回 null。
     */
    private static int[] findKeyword(byte[] blob, byte[] kw) {
        int n = blob.length;
        int m = kw.length;
        if (m == 0 || m > n) return null;
        int count = 0;
        int first = -1;
        int i = 0;
        int limit = n - m;
        while (i <= limit) {
            int j = 0;
            while (j < m && lowerByte(blob[i + j]) == (kw[j] & 0xFF)) {
                j++;
            }
            if (j == m) {
                if (first < 0) first = i;
                count++;
                i += m;
            } else {
                i++;
            }
        }
        return count > 0 ? new int[]{count, first} : null;
    }

    /**
     * 扫描一段字节（dex 或 .so），返回去重后的命中（按 count 降序）；无命中返回长度 0 的数组。
     * 类别建议：SIGNATURE（签名校验）/ DEBUG（调试器检测）/ EMULATOR（模拟器检测）/
     *           HOOK（Xposed / Frida 检测）/ ROOT（root 检测）/ HASH（APK 自哈希）
     */
    public static Hit[] scan(byte[] blob) {
        if (blob == null || blob.length == 0) return new Hit[0];

        List<Cand> cands = new ArrayList<Cand>();
        for (int k = 0; k < KEYWORDS.length; k++) {
            int[] r = findKeyword(blob, KEYWORD_LOWER[k]);
            if (r != null) {
                cands.add(new Cand(KEYWORDS[k][0], KEYWORDS[k][1], r[0], r[1]));
            }
        }
        if (cands.isEmpty()) return new Hit[0];

        // 稳定顺序：count 降序 → 首次出现位置升序 → keyword 字典序升序
        java.util.Collections.sort(cands, new Comparator<Cand>() {
            @Override
            public int compare(Cand a, Cand b) {
                if (a.count != b.count) return b.count - a.count;
                if (a.first != b.first) return a.first - b.first;
                return a.keyword.compareTo(b.keyword);
            }
        });

        Hit[] out = new Hit[cands.size()];
        for (int i = 0; i < out.length; i++) {
            Cand c = cands.get(i);
            out[i] = new Hit(c.kind, c.keyword, c.count);
        }
        return out;
    }

    private static String kindName(String kind) {
        if (KIND_SIGNATURE.equals(kind)) return "签名校验";
        if (KIND_HASH.equals(kind)) return "APK 自哈希";
        if (KIND_DEBUG.equals(kind)) return "调试检测";
        if (KIND_EMULATOR.equals(kind)) return "模拟器检测";
        if (KIND_HOOK.equals(kind)) return "Hook 检测";
        if (KIND_ROOT.equals(kind)) return "root 检测";
        return kind == null ? "" : kind;
    }

    /** 一行可读文案（给体检结果/设置页用）；无命中返回 "" */
    public static String summary(Hit[] hits) {
        if (hits == null || hits.length == 0) return "";

        // 每个 kind 取 count 最高的一条（hits 已按 count 降序，首次遇到即最高），最多列 3 个 kind
        Map<String, Hit> topPerKind = new LinkedHashMap<String, Hit>();
        for (Hit h : hits) {
            if (h == null || h.kind == null || h.keyword == null) continue;
            if (!topPerKind.containsKey(h.kind)) topPerKind.put(h.kind, h);
        }
        if (topPerKind.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (Map.Entry<String, Hit> e : topPerKind.entrySet()) {
            if (n >= 3) break;
            if (n > 0) sb.append(" · ");
            Hit h = e.getValue();
            sb.append(kindName(e.getKey())).append('(').append(h.keyword).append('×').append(h.count).append(')');
            n++;
        }
        return sb.toString();
    }
}
