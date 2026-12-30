package com.ce2apk.patcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 版本记录（根目录 CHANGELOG.json）的解析与排序。
 *
 * 纯 Java 实现（不依赖 org.json / Android API），供 Patcher App 与 JVM 主机自测共用：
 *   - parse(json)            解析 CHANGELOG.json，返回当前版本号 + 按版本号从新到旧排好的全部版本记录；
 *   - sortNewestFirst(list)  按语义化版本号倒序（不依赖文件中的书写顺序）；
 *   - compareVersions(a, b)  版本号比较（0.10.0 > 0.9.0，正式版 > 预发布版，忽略前缀 v）。
 */
public final class VersionHistory {

    private VersionHistory() {}

    /** 单个版本的记录：版本号 + 日期 + 标题 + 更新描述列表。 */
    public static final class Release {
        public final String version;
        public final String date;
        public final String title;
        public final List<String> notes;

        public Release(String version, String date, String title, List<String> notes) {
            this.version = version == null ? "" : version.trim();
            this.date = date == null ? "" : date.trim();
            this.title = title == null ? "" : title.trim();
            this.notes = notes == null
                    ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(notes));
        }
    }

    /** 整个 CHANGELOG.json 的快照：当前版本号、versionCode 与全部版本（最新在前）。 */
    public static final class Snapshot {
        public final String version;
        public final int versionCode;
        public final List<Release> releases;

        public Snapshot(String version, int versionCode, List<Release> releases) {
            this.version = version == null ? "" : version.trim();
            this.versionCode = versionCode;
            this.releases = releases == null
                    ? Collections.<Release>emptyList()
                    : Collections.unmodifiableList(new ArrayList<Release>(releases));
        }

        /** 当前版本对应的记录（找不到返回 null）。 */
        public Release latest() {
            for (Release r : releases) {
                if (r.version.equals(version)) {
                    return r;
                }
            }
            return releases.isEmpty() ? null : releases.get(0);
        }
    }

    /**
     * 解析 CHANGELOG.json。
     * 结构：{ "version": "x.y.z", "versionCode": n, "releases": [ { "version", "date", "title", "notes": [...] } ] }
     * 任何结构错误抛 IllegalArgumentException（附带可定位的说明）。
     */
    public static Snapshot parse(String json) {
        if (json == null) {
            throw new IllegalArgumentException("CHANGELOG.json 为空");
        }
        Object rootObj = new JsonParser(json).parseDocument();
        if (!(rootObj instanceof Map)) {
            throw new IllegalArgumentException("CHANGELOG.json 顶层必须是对象");
        }
        Map<?, ?> root = (Map<?, ?>) rootObj;

        Object releasesObj = root.get("releases");
        if (!(releasesObj instanceof List)) {
            throw new IllegalArgumentException("CHANGELOG.json 缺少 releases 数组");
        }
        List<?> rawReleases = (List<?>) releasesObj;
        List<Release> releases = new ArrayList<Release>();
        for (int i = 0; i < rawReleases.size(); i++) {
            Object item = rawReleases.get(i);
            if (!(item instanceof Map)) {
                throw new IllegalArgumentException("releases[" + i + "] 必须是对象");
            }
            Map<?, ?> m = (Map<?, ?>) item;
            String ver = asString(m.get("version"), "");
            if (ver.length() == 0) {
                throw new IllegalArgumentException("releases[" + i + "] 缺少 version");
            }
            String date = asString(m.get("date"), "");
            String title = asString(m.get("title"), "");
            List<String> notes = new ArrayList<String>();
            Object notesObj = m.get("notes");
            if (notesObj instanceof List) {
                for (Object n : (List<?>) notesObj) {
                    if (n != null) {
                        notes.add(String.valueOf(n));
                    }
                }
            } else if (notesObj instanceof String) {
                notes.add((String) notesObj);
            }
            releases.add(new Release(ver, date, title, notes));
        }
        if (releases.isEmpty()) {
            throw new IllegalArgumentException("CHANGELOG.json 的 releases 为空");
        }

        List<Release> sorted = sortNewestFirst(releases);
        String version = asString(root.get("version"), "");
        if (version.length() == 0) {
            version = sorted.get(0).version;
        }
        int versionCode = 1;
        Object codeObj = root.get("versionCode");
        if (codeObj instanceof Number) {
            versionCode = ((Number) codeObj).intValue();
        } else if (codeObj instanceof String) {
            try {
                versionCode = Integer.parseInt(((String) codeObj).trim());
            } catch (NumberFormatException ignored) {
                versionCode = 1;
            }
        }
        if (versionCode < 1) {
            versionCode = 1;
        }
        return new Snapshot(version, versionCode, sorted);
    }

    /** 按版本号从新到旧排序（返回新列表，不改动入参）。 */
    public static List<Release> sortNewestFirst(List<Release> input) {
        List<Release> out = new ArrayList<Release>();
        if (input != null) {
            for (Release r : input) {
                if (r != null) {
                    out.add(r);
                }
            }
        }
        Collections.sort(out, new Comparator<Release>() {
            @Override
            public int compare(Release a, Release b) {
                int c = compareVersions(b.version, a.version);
                if (c != 0) {
                    return c;
                }
                // 版本号相同按日期倒序兜底
                return b.date.compareTo(a.date);
            }
        });
        return out;
    }

    /** 比较两个版本号：a 比 b 新返回 >0，相同返回 0，旧返回 <0。 */
    public static int compareVersions(String a, String b) {
        String[] pa = splitVersion(a);
        String[] pb = splitVersion(b);
        int[] na = numericParts(pa[0]);
        int[] nb = numericParts(pb[0]);
        int len = Math.max(na.length, nb.length);
        for (int i = 0; i < len; i++) {
            int x = i < na.length ? na[i] : 0;
            int y = i < nb.length ? nb[i] : 0;
            if (x != y) {
                return x < y ? -1 : 1;
            }
        }
        String sa = pa[1];
        String sb = pb[1];
        if (sa.length() == 0 && sb.length() == 0) {
            return 0;
        }
        if (sa.length() == 0) {
            return 1; // 正式版 > 预发布版
        }
        if (sb.length() == 0) {
            return -1;
        }
        return sa.compareTo(sb);
    }

    private static String[] splitVersion(String v) {
        String s = v == null ? "" : v.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1);
        }
        int cut = s.length();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '-' || c == '+') {
                cut = i;
                break;
            }
        }
        String core = s.substring(0, cut);
        String suffix = cut < s.length() ? s.substring(cut + 1) : "";
        return new String[]{core, suffix};
    }

    private static int[] numericParts(String core) {
        if (core.length() == 0) {
            return new int[0];
        }
        String[] segs = core.split("\\.");
        int[] out = new int[segs.length];
        for (int i = 0; i < segs.length; i++) {
            String seg = segs[i].trim();
            int end = 0;
            while (end < seg.length() && Character.isDigit(seg.charAt(end))) {
                end++;
            }
            int value = 0;
            if (end > 0) {
                try {
                    value = Integer.parseInt(seg.substring(0, end));
                } catch (NumberFormatException ignored) {
                    value = Integer.MAX_VALUE;
                }
            }
            out[i] = value;
        }
        return out;
    }

    private static String asString(Object o, String fallback) {
        return o == null ? fallback : String.valueOf(o).trim();
    }

    /** 极简 JSON 解析器：对象→LinkedHashMap，数组→ArrayList，字符串/数字/布尔/null 原样。 */
    private static final class JsonParser {
        private final String s;
        private int i;

        JsonParser(String s) {
            this.s = s;
        }

        Object parseDocument() {
            skipWs();
            Object v = parseValue();
            skipWs();
            if (i < s.length()) {
                throw error("JSON 尾部有多余内容");
            }
            return v;
        }

        private Object parseValue() {
            skipWs();
            if (i >= s.length()) {
                throw error("JSON 意外结束");
            }
            char c = s.charAt(i);
            switch (c) {
                case '{':
                    return parseObject();
                case '[':
                    return parseArray();
                case '"':
                    return parseString();
                case 't':
                    expect("true");
                    return Boolean.TRUE;
                case 'f':
                    expect("false");
                    return Boolean.FALSE;
                case 'n':
                    expect("null");
                    return null;
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) {
                        return parseNumber();
                    }
                    throw error("无法识别的字符 '" + c + "'");
            }
        }

        private Map<String, Object> parseObject() {
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            i++; // '{'
            skipWs();
            if (peek('}')) {
                i++;
                return map;
            }
            while (true) {
                skipWs();
                if (!peek('"')) {
                    throw error("对象键必须是字符串");
                }
                String key = parseString();
                skipWs();
                if (!peek(':')) {
                    throw error("缺少 ':'");
                }
                i++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (peek(',')) {
                    i++;
                    continue;
                }
                if (peek('}')) {
                    i++;
                    return map;
                }
                throw error("对象缺少 ',' 或 '}'");
            }
        }

        private List<Object> parseArray() {
            List<Object> list = new ArrayList<Object>();
            i++; // '['
            skipWs();
            if (peek(']')) {
                i++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWs();
                if (peek(',')) {
                    i++;
                    continue;
                }
                if (peek(']')) {
                    i++;
                    return list;
                }
                throw error("数组缺少 ',' 或 ']'");
            }
        }

        private String parseString() {
            StringBuilder sb = new StringBuilder();
            i++; // '"'
            while (i < s.length()) {
                char c = s.charAt(i++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (i >= s.length()) {
                        throw error("字符串转义不完整");
                    }
                    char e = s.charAt(i++);
                    switch (e) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (i + 4 > s.length()) {
                                throw error("\\u 转义不完整");
                            }
                            try {
                                sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                            } catch (NumberFormatException ex) {
                                throw error("\\u 转义非法");
                            }
                            i += 4;
                            break;
                        default:
                            throw error("未知转义 \\" + e);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw error("字符串未闭合");
        }

        private Number parseNumber() {
            int start = i;
            if (peek('-')) {
                i++;
            }
            while (i < s.length() && isNumberChar(s.charAt(i))) {
                i++;
            }
            String num = s.substring(start, i);
            try {
                if (num.indexOf('.') >= 0 || num.indexOf('e') >= 0 || num.indexOf('E') >= 0) {
                    return Double.valueOf(num);
                }
                return Long.valueOf(num);
            } catch (NumberFormatException ex) {
                throw error("非法数字 " + num);
            }
        }

        private static boolean isNumberChar(char c) {
            return (c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-';
        }

        private void expect(String word) {
            if (!s.startsWith(word, i)) {
                throw error("期望 " + word);
            }
            i += word.length();
        }

        private boolean peek(char c) {
            return i < s.length() && s.charAt(i) == c;
        }

        private void skipWs() {
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\ufeff') {
                    i++;
                } else {
                    break;
                }
            }
        }

        private IllegalArgumentException error(String msg) {
            return new IllegalArgumentException("CHANGELOG.json 解析失败（位置 " + i + "）：" + msg);
        }
    }
}
