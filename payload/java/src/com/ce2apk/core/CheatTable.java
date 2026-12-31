package com.ce2apk.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 地址表（Cheat Table）纯 Java JSON 序列化/反序列化（零第三方依赖，minSdk=24 兼容）。
 */
public final class CheatTable {
    private CheatTable() {}

    public static final class Entry {
        public String label = "";
        public long address;
        public String type = "i32";
        public boolean frozen;
        public int freezeMode;
        public double freezeValue;
        public long freezeLongValue;
        public boolean freezeIsInt;
        public boolean xorActive;
        public long xorKey;
        public byte[] anchorPre;
        public byte[] anchorPost;
        public long anchorRegionStart;
        public long anchorRegionEnd;
        public boolean pointerBound;
        public long pointerAddr;
        public long pointerOffset;
    }

    /** 序列化为标准可读 JSON（带 version=1 与 packageName 字段）。 */
    public static String toJson(String packageName, List<Entry> entries) {
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        sb.append("  \"version\": 1,\n");
        sb.append("  \"packageName\": ");
        appendJsonString(sb, packageName == null ? "" : packageName);
        sb.append(",\n");
        sb.append("  \"entries\": [");
        if (entries != null && !entries.isEmpty()) {
            sb.append('\n');
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (e == null) e = new Entry();
                sb.append("    {\n");
                appendFieldStr(sb, "label", e.label == null ? "" : e.label, true);
                appendFieldStr(sb, "address", HexCodec.formatAddr(e.address), true);
                appendFieldStr(sb, "type", e.type == null ? "i32" : e.type, true);
                appendFieldBool(sb, "frozen", e.frozen, true);
                appendFieldLong(sb, "freezeMode", e.freezeMode, true);
                double fv = (Double.isNaN(e.freezeValue) || Double.isInfinite(e.freezeValue)) ? 0.0 : e.freezeValue;
                appendFieldRaw(sb, "freezeValue", Double.toString(fv), true);
                appendFieldLong(sb, "freezeLongValue", e.freezeLongValue, true);
                appendFieldBool(sb, "freezeIsInt", e.freezeIsInt, true);
                appendFieldBool(sb, "xorActive", e.xorActive, true);
                appendFieldStr(sb, "xorKey", HexCodec.formatAddr(e.xorKey), true);
                appendFieldStr(sb, "anchorPre",
                        (e.anchorPre != null && e.anchorPre.length > 0)
                                ? HexCodec.toHex(e.anchorPre, 0, e.anchorPre.length) : "", true);
                appendFieldStr(sb, "anchorPost",
                        (e.anchorPost != null && e.anchorPost.length > 0)
                                ? HexCodec.toHex(e.anchorPost, 0, e.anchorPost.length) : "", true);
                appendFieldStr(sb, "anchorRegionStart", HexCodec.formatAddr(e.anchorRegionStart), true);
                appendFieldStr(sb, "anchorRegionEnd", HexCodec.formatAddr(e.anchorRegionEnd), true);
                appendFieldBool(sb, "pointerBound", e.pointerBound, true);
                appendFieldStr(sb, "pointerAddr", HexCodec.formatAddr(e.pointerAddr), true);
                appendFieldLong(sb, "pointerOffset", e.pointerOffset, false);
                sb.append("    }");
                if (i + 1 < entries.size()) sb.append(',');
                sb.append('\n');
            }
            sb.append("  ]");
        } else {
            sb.append(']');
        }
        sb.append("\n}\n");
        return sb.toString();
    }

    /** 反序列化 JSON；非法/损坏返回 null（不抛未捕获异常）。 */
    public static List<Entry> fromJson(String json) {
        if (json == null) return null;
        try {
            Parser p = new Parser(json);
            Object rootObj = p.parseRoot();
            if (!(rootObj instanceof Map)) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) rootObj;
            Object verObj = root.get("version");
            if (verObj != null) {
                if (!(verObj instanceof JsonNum)) return null;
                Long v = ((JsonNum) verObj).asLong();
                if (v == null || v.longValue() < 1L) return null;
            }
            Object entriesObj = root.get("entries");
            if (!(entriesObj instanceof List)) return null;
            @SuppressWarnings("unchecked")
            List<Object> rawList = (List<Object>) entriesObj;
            List<Entry> out = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                if (!(item instanceof Map)) return null;
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) item;
                Entry e = decodeEntry(m);
                if (e == null) return null;
                out.add(e);
            }
            return out;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static Entry decodeEntry(Map<String, Object> m) {
        Entry e = new Entry();
        Object o;

        o = m.get("label");
        if (o != null) {
            if (!(o instanceof String)) return null;
            e.label = (String) o;
        }
        Long addr = parseAddrField(m.get("address"), false);
        if (addr == null) return null;
        e.address = addr.longValue();

        o = m.get("type");
        if (o != null) {
            if (!(o instanceof String)) return null;
            e.type = (String) o;
        }

        Boolean frozen = parseBoolField(m.get("frozen"));
        if (frozen == null) return null;
        e.frozen = frozen.booleanValue();

        Long fmode = parseLongField(m.get("freezeMode"));
        if (fmode == null) return null;
        e.freezeMode = (int) fmode.longValue();

        Double fval = parseDoubleField(m.get("freezeValue"));
        if (fval == null) return null;
        e.freezeValue = fval.doubleValue();

        Long flong = parseLongField(m.get("freezeLongValue"));
        if (flong == null) return null;
        e.freezeLongValue = flong.longValue();

        Boolean fisint = parseBoolField(m.get("freezeIsInt"));
        if (fisint == null) return null;
        e.freezeIsInt = fisint.booleanValue();

        Boolean xorAct = parseBoolField(m.get("xorActive"));
        if (xorAct == null) return null;
        e.xorActive = xorAct.booleanValue();

        Long xorKey = parseAddrField(m.get("xorKey"), true);
        if (xorKey == null) return null;
        e.xorKey = xorKey.longValue();

        byte[] pre = parseHexBytesField(m.get("anchorPre"));
        if (pre == INVALID_BYTES) return null;
        e.anchorPre = pre;

        byte[] post = parseHexBytesField(m.get("anchorPost"));
        if (post == INVALID_BYTES) return null;
        e.anchorPost = post;

        Long rStart = parseAddrField(m.get("anchorRegionStart"), true);
        if (rStart == null) return null;
        e.anchorRegionStart = rStart.longValue();

        Long rEnd = parseAddrField(m.get("anchorRegionEnd"), true);
        if (rEnd == null) return null;
        e.anchorRegionEnd = rEnd.longValue();

        Boolean ptrBound = parseBoolField(m.get("pointerBound"));
        if (ptrBound == null) return null;
        e.pointerBound = ptrBound.booleanValue();

        Long ptrAddr = parseAddrField(m.get("pointerAddr"), true);
        if (ptrAddr == null) return null;
        e.pointerAddr = ptrAddr.longValue();

        Long ptrOff = parseLongField(m.get("pointerOffset"));
        if (ptrOff == null) return null;
        e.pointerOffset = ptrOff.longValue();

        return e;
    }

    private static final byte[] INVALID_BYTES = new byte[0];

    private static byte[] parseHexBytesField(Object o) {
        if (o == null) return null;
        if (!(o instanceof String)) return INVALID_BYTES;
        String s = ((String) o).trim();
        if (s.isEmpty()) return null;
        byte[] b = HexCodec.parseHex(s);
        return b == null ? INVALID_BYTES : b;
    }

    private static Boolean parseBoolField(Object o) {
        if (o == null) return Boolean.FALSE;
        if (o instanceof Boolean) return (Boolean) o;
        return null;
    }

    private static Long parseLongField(Object o) {
        if (o == null) return Long.valueOf(0L);
        if (o instanceof JsonNum) return ((JsonNum) o).asLong();
        if (o instanceof String) {
            String s = ((String) o).trim();
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return ValueFormat.parseUnsignedHexLong(s.substring(2));
            }
            try {
                return Long.valueOf(Long.parseLong(s));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static Double parseDoubleField(Object o) {
        if (o == null) return Double.valueOf(0.0);
        if (o instanceof JsonNum) return ((JsonNum) o).asDouble();
        return null;
    }

    private static Long parseAddrField(Object o, boolean allowMissing) {
        if (o == null) return allowMissing ? Long.valueOf(0L) : null;
        if (o instanceof JsonNum) return ((JsonNum) o).asLong();
        if (o instanceof String) {
            String s = ((String) o).trim();
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return ValueFormat.parseUnsignedHexLong(s.substring(2));
            }
            if (s.startsWith("-")) {
                try {
                    return Long.valueOf(Long.parseLong(s));
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            return ValueFormat.parseUnsignedHexLong(s);
        }
        return null;
    }

    private static void appendFieldStr(StringBuilder sb, String key, String val, boolean comma) {
        sb.append("      \"").append(key).append("\": ");
        appendJsonString(sb, val);
        sb.append(comma ? ",\n" : "\n");
    }

    private static void appendFieldBool(StringBuilder sb, String key, boolean val, boolean comma) {
        sb.append("      \"").append(key).append("\": ").append(val ? "true" : "false").append(comma ? ",\n" : "\n");
    }

    private static void appendFieldLong(StringBuilder sb, String key, long val, boolean comma) {
        sb.append("      \"").append(key).append("\": ").append(val).append(comma ? ",\n" : "\n");
    }

    private static void appendFieldRaw(StringBuilder sb, String key, String raw, boolean comma) {
        sb.append("      \"").append(key).append("\": ").append(raw).append(comma ? ",\n" : "\n");
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append("\\u00").append(HEX[(c >>> 4) & 0xF]).append(HEX[c & 0xF]);
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append('"');
    }

    /* ---------------- 零依赖 RFC 8259 递归下降 JSON 解析器 ---------------- */

    private static final class JsonNum {
        final String raw;
        JsonNum(String raw) { this.raw = raw; }

        Long asLong() {
            if (raw.indexOf('.') >= 0 || raw.indexOf('e') >= 0 || raw.indexOf('E') >= 0) {
                return null;
            }
            try {
                return Long.valueOf(Long.parseLong(raw));
            } catch (NumberFormatException e) {
                return null;
            }
        }

        Double asDouble() {
            try {
                double d = Double.parseDouble(raw);
                if (Double.isNaN(d) || Double.isInfinite(d)) return null;
                return Double.valueOf(d);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }

    private static final class Parser {
        private static final int MAX_DEPTH = 32;
        private final String s;
        private final int n;
        private int pos;
        private int depth;

        Parser(String s) {
            this.s = s;
            this.n = s.length();
        }

        Object parseRoot() {
            skipWs();
            Object v = parseValue();
            skipWs();
            if (pos != n) throw new IllegalArgumentException("trailing");
            return v;
        }

        private void skipWs() {
            while (pos < n) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private Object parseValue() {
            if (pos >= n) throw new IllegalArgumentException("eof");
            char c = s.charAt(pos);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't') return parseLiteral("true", Boolean.TRUE);
            if (c == 'f') return parseLiteral("false", Boolean.FALSE);
            if (c == 'n') return parseLiteral("null", null);
            if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
            throw new IllegalArgumentException("unexpected char");
        }

        private Map<String, Object> parseObject() {
            if (++depth > MAX_DEPTH) throw new IllegalArgumentException("depth");
            pos++; // '{'
            Map<String, Object> map = new LinkedHashMap<>();
            skipWs();
            if (pos < n && s.charAt(pos) == '}') {
                pos++;
                depth--;
                return map;
            }
            for (;;) {
                skipWs();
                if (pos >= n || s.charAt(pos) != '"') throw new IllegalArgumentException("key");
                String key = parseString();
                skipWs();
                if (pos >= n || s.charAt(pos) != ':') throw new IllegalArgumentException("colon");
                pos++;
                skipWs();
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (pos >= n) throw new IllegalArgumentException("obj eof");
                char sep = s.charAt(pos++);
                if (sep == '}') break;
                if (sep != ',') throw new IllegalArgumentException("obj sep");
            }
            depth--;
            return map;
        }

        private List<Object> parseArray() {
            if (++depth > MAX_DEPTH) throw new IllegalArgumentException("depth");
            pos++; // '['
            List<Object> list = new ArrayList<>();
            skipWs();
            if (pos < n && s.charAt(pos) == ']') {
                pos++;
                depth--;
                return list;
            }
            for (;;) {
                skipWs();
                list.add(parseValue());
                skipWs();
                if (pos >= n) throw new IllegalArgumentException("arr eof");
                char sep = s.charAt(pos++);
                if (sep == ']') break;
                if (sep != ',') throw new IllegalArgumentException("arr sep");
            }
            depth--;
            return list;
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < n) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new IllegalArgumentException("ctrl");
                if (c == '\\') {
                    if (pos >= n) throw new IllegalArgumentException("esc eof");
                    char e = s.charAt(pos++);
                    switch (e) {
                        case '"':  sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/':  sb.append('/'); break;
                        case 'b':  sb.append('\b'); break;
                        case 'f':  sb.append('\f'); break;
                        case 'n':  sb.append('\n'); break;
                        case 'r':  sb.append('\r'); break;
                        case 't':  sb.append('\t'); break;
                        case 'u': {
                            if (pos + 4 > n) throw new IllegalArgumentException("u eof");
                            int code = 0;
                            for (int k = 0; k < 4; k++) {
                                int d = hexDigit(s.charAt(pos++));
                                if (d < 0) throw new IllegalArgumentException("u hex");
                                code = (code << 4) | d;
                            }
                            sb.append((char) code);
                            break;
                        }
                        default: throw new IllegalArgumentException("bad esc");
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        private Object parseLiteral(String lit, Object val) {
            if (pos + lit.length() > n || !s.regionMatches(pos, lit, 0, lit.length())) {
                throw new IllegalArgumentException("literal");
            }
            pos += lit.length();
            return val;
        }

        private JsonNum parseNumber() {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            if (pos >= n) throw new IllegalArgumentException("num");
            if (s.charAt(pos) == '0') {
                pos++;
            } else if (s.charAt(pos) >= '1' && s.charAt(pos) <= '9') {
                while (pos < n && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            } else {
                throw new IllegalArgumentException("num digit");
            }
            if (pos < n && s.charAt(pos) == '.') {
                pos++;
                if (pos >= n || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IllegalArgumentException("frac");
                }
                while (pos < n && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            if (pos < n && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                pos++;
                if (pos < n && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (pos >= n || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IllegalArgumentException("exp");
                }
                while (pos < n && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            return new JsonNum(s.substring(start, pos));
        }

        private static int hexDigit(char c) {
            if (c >= '0' && c <= '9') return c - '0';
            if (c >= 'a' && c <= 'f') return c - 'a' + 10;
            if (c >= 'A' && c <= 'F') return c - 'A' + 10;
            return -1;
        }
    }
}
