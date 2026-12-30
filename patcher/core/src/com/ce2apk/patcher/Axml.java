package com.ce2apk.patcher;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 最小 AXML 编辑器（Android 二进制 XML）。
 *
 * 只做两件事：
 *   1) 在字符串池尾部追加字符串（不重新编码已有字符串）
 *   2) 修改 / 插入 <application> 上的 android:name 属性
 *
 * 关键点（第一轮评审 + 第二轮评审都点过）：
 *   - 追加属性时，属性的「名字符串」必须在 resource map 里有对应资源 ID（android:name = 0x01010003），
 *     否则 PackageParser 的 TypedArray 查表根本看不到这个属性。
 *   - UTF-8 字符串池的编码是 [utf16长度][utf8字节长度][字节][0] —— 两个长度都要读对。
 *   - 带 style 的字符串池（styleCount > 0）暂不支持，直接拒绝。
 */
public class Axml {
    static final class Unsupported extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
    }

    public static final int APP_NAME_ABSENT = 0;      // 没有 android:name 属性
    public static final int APP_NAME_OK = 1;          // 解析成功
    public static final int APP_NAME_UNREADABLE = 2;  // 有属性但读不出来 → 必须阻断

    static final int TYPE_XML = 0x0003;
    static final int TYPE_STRING_POOL = 0x0001;
    static final int TYPE_RESOURCE_MAP = 0x0180;
    static final int TYPE_START_ELEMENT = 0x0102;

    static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    static final int TYPE_STRING = 0x03;
    static final int ID_ANDROID_NAME = 0x01010003;

    static int u16(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8); }
    static int u32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }
    static void put16(byte[] b, int o, int v) { b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); }
    static void put32(byte[] b, int o, int v) {
        b[o] = (byte) v; b[o + 1] = (byte) (v >> 8); b[o + 2] = (byte) (v >> 16); b[o + 3] = (byte) (v >> 24);
    }

    private final byte[] src;

    // ---- string pool ----
    private int poolOff = -1, poolSize;
    private int strCount, styleCount, poolFlags, stringsStart, stylesStart;
    private boolean utf8;
    private int[] strOffsets = new int[0];
    private final List<String> strings = new ArrayList<>();
    private final List<byte[]> appended = new ArrayList<>();   // 追加的字符串（按追加顺序）

    // ---- resource map ----
    private int resMapOff = -1, resMapCount = 0;
    private int[] resIds = new int[0];

    // ---- <application> ----
    private int appElem = -1;
    private int appAttrOff = -1;
    private int appAttrCount, appAttrSize;
    private int manElem = -1, manAttrOff = -1, manAttrCount, manAttrSize;

    // ---- 修改记录 ----
    private int appNameState = APP_NAME_ABSENT;
    private int existingAttrOff = -1;
    private byte[] insertedAttr;
    private int insertedAttrOff = -1;
    private int lastValueIndex = -1;
    private int insertAtPos = -1;      // 属性插入位置（保持资源 ID 升序）

    public Axml(byte[] data) {
        this.src = data;
        parse();
    }

    int minSdk = 1;
    boolean split;

    private void parse() {
        if (src.length < 8) throw new IllegalArgumentException();
        if (u16(src, 0) != TYPE_XML) throw new IllegalArgumentException("不是 AXML（type=0x" + Integer.toHexString(u16(src, 0)) + "）");
        int off = u16(src, 2);
        if (off != 8 || u32(src, 4) != src.length) throw new IllegalArgumentException();
        java.util.Deque<Integer> elements = new java.util.ArrayDeque<>();
        while (off < src.length) {
            if (src.length - off < 8) throw new IllegalArgumentException();
            int type = u16(src, off);
            int size = u32(src, off + 4);
            if (size < 8 || size > src.length - off) throw new IllegalArgumentException();
            if (type == TYPE_STRING_POOL) {
                if (size < 28 || u16(src, off + 2) != 28) throw new IllegalArgumentException();
                poolOff = off; poolSize = size;
                strCount = u32(src, off + 8);
                styleCount = u32(src, off + 12);
                poolFlags = u32(src, off + 16);
                stringsStart = u32(src, off + 20);
                stylesStart = u32(src, off + 24);
                utf8 = (poolFlags & 0x100) != 0;
                if (styleCount > 0) throw new Unsupported();
                if (poolOff != 8 || styleCount != 0 || strCount < 0 || strCount > 131072 || strCount > (size - 28) / 4 ||
                        stringsStart < 28 + 4 * strCount || stringsStart > size || stylesStart != 0)
                    throw new IllegalArgumentException();
                strOffsets = new int[strCount];
                for (int i = 0; i < strCount; i++) strOffsets[i] = u32(src, off + 28 + i * 4);
                loadStrings();
            } else if (type == TYPE_RESOURCE_MAP) {
                if (resMapOff >= 0 || (size & 3) != 0 || (size - 8) / 4 > strCount)
                    throw new IllegalArgumentException();
                resMapOff = off;
                resMapCount = (size - 8) / 4;
                resIds = new int[resMapCount];
                for (int i = 0; i < resMapCount; i++) resIds[i] = u32(src, off + 8 + i * 4);
            } else if (type == TYPE_START_ELEMENT) {
                if (size < 36 || elements.size() >= 1024) throw new IllegalArgumentException();
                optionalString(u32(src, off + 16));
                int nameIdx = u32(src, off + 20);
                String tag = getString(nameIdx);
                int start = 16 + u16(src, off + 24);
                int width = u16(src, off + 26), count = u16(src, off + 28);
                if (tag == null || start < 36 || width < 20 || start + (long) width * count > size)
                    throw new IllegalArgumentException();
                if (elements.isEmpty() && (!"manifest".equals(tag) || manElem >= 0))
                    throw new IllegalArgumentException();
                elements.push(nameIdx);
                if ("uses-split".equals(tag)) split = true;
                for (int i = 0; i < count; i++) {
                    int p = off + start + width * i;
                    optionalString(u32(src, p));
                    optionalString(u32(src, p + 8));
                    String key = getString(u32(src, p + 4));
                    int value = u32(src, p + 16);
                    if (key == null || (src[p + 15] == TYPE_STRING && getString(value) == null))
                        throw new IllegalArgumentException();
                    if (elements.size() == 2 && "uses-sdk".equals(tag)
                            && resourceIdOf(u32(src, p + 4)) == 0x0101020c
                            && ANDROID_NS.equals(optionalString(u32(src, p)))) {
                        int kind = src[p + 15] & 255;
                        if (kind == TYPE_STRING) {
                            String sdk = getString(value);
                            if (sdk.matches("[A-Za-z][A-Za-z0-9_.-]*")) throw new Unsupported();
                            minSdk = Integer.parseInt(sdk);
                        }
                        else if (kind == 0x10 || kind == 0x11) minSdk = value;
                        else throw new IllegalArgumentException("minSdkVersion");
                    }
                    if ("manifest".equals(tag) || "application".equals(tag)) {
                        if ("isSplitRequired".equals(key) || "isFeatureSplit".equals(key))
                            split |= src[p + 15] == TYPE_STRING ? Boolean.parseBoolean(getString(value)) : value != 0;
                        if ("split".equals(key) || "configForSplit".equals(key) || "requiredSplitTypes".equals(key))
                            split |= !"".equals(getString(value));
                    }
                }
                if ("manifest".equals(tag) && manElem < 0) {
                    manElem = off;
                    manAttrOff = off + 16 + u16(src, off + 24);
                    manAttrSize = u16(src, off + 26);
                    manAttrCount = u16(src, off + 28);
                }
                if ("application".equals(getString(nameIdx))) {
                    if (elements.size() != 2 || appElem >= 0) throw new IllegalArgumentException();
                    appElem = off;
                    appAttrOff = off + 16 + u16(src, off + 24);
                    appAttrSize = u16(src, off + 26);
                    appAttrCount = u16(src, off + 28);
                }
            } else if (type == 0x0103) {
                if (size < 24 || elements.isEmpty() || elements.pop() != u32(src, off + 20))
                    throw new IllegalArgumentException();
                optionalString(u32(src, off + 16));
            } else if (type == 0x0100 || type == 0x0101) {
                if (size < 24) throw new IllegalArgumentException();
                optionalString(u32(src, off + 16));
                getString(u32(src, off + 20));
            }
            off += size;
        }
        if (!elements.isEmpty() || getPackage() == null) throw new IllegalArgumentException();
        if (poolOff < 0) throw new IllegalArgumentException("找不到字符串池");
        if (appElem < 0) throw new IllegalArgumentException("找不到 <application> 元素");
    }

    private String optionalString(int index) {
        return index == -1 ? null : getString(index);
    }

    private long decodedBytes;

    private void loadStrings() {
        java.util.Map<Integer, String> cache = new java.util.HashMap<>();
        for (int offset : strOffsets) {
            String value = cache.get(offset);
            if (value == null) {
                long position = (long) poolOff + stringsStart + offset;
                requireRange(position, 1);
                value = utf8 ? decode8((int) position) : decode16((int) position);
                cache.put(offset, value);
            }
            strings.add(value);
        }
    }

    private void requireRange(long position, long bytes) {
        if (position < (long) poolOff + stringsStart || position + bytes > (long) poolOff + poolSize)
            throw new IllegalArgumentException("string pool bounds");
    }

    private void checkData(int p, long length, int terminator) {
        requireRange(p, length + terminator);
        int end = p + (int) length;
        if (src[end] != 0 || (terminator == 2 && src[end + 1] != 0))
            throw new IllegalArgumentException("missing string terminator");
        decodedBytes += length;
        if (decodedBytes > poolSize) throw new IllegalArgumentException("overlapping strings");
    }

    private int length8(int p) {
        requireRange(p, 1);
        int high = src[p] & 255;
        if (high < 128) return high;
        requireRange(p, 2);
        return ((high & 127) << 8) | (src[p + 1] & 255);
    }

    private String decode8(int p) {
        int chars = length8(p);
        p += src[p] < 0 ? 2 : 1;
        int bytes = length8(p);
        p += src[p] < 0 ? 2 : 1;
        checkData(p, bytes, 1);
        String value = new String(src, p, bytes, StandardCharsets.UTF_8);
        if (value.length() != chars) throw new IllegalArgumentException("UTF-8 length");
        return value;
    }

    private String decode16(int p) {
        requireRange(p, 2);
        int len = u16(src, p);
        p += 2;
        if ((len & 0x8000) != 0) {
            requireRange(p, 2);
            len = ((len & 0x7fff) << 16) | u16(src, p);
            p += 2;
        }
        checkData(p, 2L * len, 2);
        return new String(src, p, len * 2, StandardCharsets.UTF_16LE);
    }

    private static byte[] enc8(String s) {
        byte[] u8 = s.getBytes(StandardCharsets.UTF_8);
        int u16len = s.length();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        if (u16len > 0x7F) { o.write(0x80 | (u16len >> 8)); o.write(u16len & 0xFF); } else o.write(u16len);
        if (u8.length > 0x7F) { o.write(0x80 | (u8.length >> 8)); o.write(u8.length & 0xFF); } else o.write(u8.length);
        o.write(u8, 0, u8.length);
        o.write(0);
        return o.toByteArray();
    }

    private static byte[] enc16(String s) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int len = s.length();
        if (len > 0x7FFF) {
            int v = 0x8000 | (len >> 16);
            o.write(v & 0xFF); o.write((v >> 8) & 0xFF);
            o.write(len & 0xFF); o.write((len >> 8) & 0xFF);
        } else {
            o.write(len & 0xFF); o.write((len >> 8) & 0xFF);
        }
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            o.write(c & 0xFF); o.write((c >> 8) & 0xFF);
        }
        o.write(0); o.write(0);
        return o.toByteArray();
    }

    public String getString(int idx) {
        if (idx < 0 || idx >= strings.size()) throw new IllegalArgumentException("string index");
        return strings.get(idx);
    }

    /** 追加一个字符串（若已存在则复用），返回索引 */
    public int addString(String s) {
        for (int i = 0; i < strings.size(); i++) if (s.equals(strings.get(i))) return i;
        return appendString(s);
    }

    public int findString(String s) {
        for (int i = 0; i < strings.size(); i++) if (s.equals(strings.get(i))) return i;
        return -1;
    }

    /** 某个字符串索引在 resource map 里对应的资源 ID（没有则 0） */
    public int resourceIdOf(int strIndex) {
        if (resMapOff < 0 || strIndex < 0 || strIndex >= resIds.length) return 0;
        return resIds[strIndex];
    }

    public int getAppNameState() { return appNameState; }

    /** <manifest package="..."> —— 用于把 .App / App 这种相对名补成全限定名 */
    public String getPackage() {
        if (manElem < 0) return null;
        for (int i = 0; i < manAttrCount; i++) {
            int p = manAttrOff + i * manAttrSize;
            int nm = u32(src, p + 4);
            if ("package".equals(getString(nm)) && u32(src, p) == -1) {
                int raw = u32(src, p + 8);
                if (raw != -1) return getString(raw);
                if (src[p + 15] == TYPE_STRING) return getString(u32(src, p + 16));
            }
        }
        return null;
    }

    public String getApplicationName() {
        for (int i = 0; i < appAttrCount; i++) {
            int p = appAttrOff + i * appAttrSize;
            if (resourceIdOf(u32(src, p + 4)) == ID_ANDROID_NAME) {
                String name = optionalString(u32(src, p + 8));
                if (src[p + 15] == TYPE_STRING) name = getString(u32(src, p + 16));
                if (name != null && !name.isEmpty()) {
                    appNameState = APP_NAME_OK;
                    if (name.startsWith(".")) return getPackage() + name;
                    return name.contains(".") ? name : getPackage() + "." + name;
                }
                appNameState = APP_NAME_UNREADABLE;
                return null;
            }
        }
        appNameState = APP_NAME_ABSENT;
        return null;
    }

    /**
     * 设置 <application android:name="...">：有就改值，没有就插入。
     * 插入位置必须保持「属性按资源 ID 升序」——Android 的 BackTrackingAttributeFinder 遇到逆序会提前停。
     */
    public void setApplicationName(String value) {
        int valIdx = addString(value);
        lastValueIndex = valIdx;

        int nameIdx = findNameAttrIndex();
        if (nameIdx < 0) throw new IllegalStateException("字符串池 / resource map 里找不到可用的 android:name 属性名");
        int nsIdx = findString(ANDROID_NS);
        if (nsIdx < 0) throw new IllegalStateException("字符串池里没有 android 命名空间");

        for (int i = 0; i < appAttrCount; i++) {
            int p = appAttrOff + i * appAttrSize;
            if (resourceIdOf(u32(src, p + 4)) == ID_ANDROID_NAME) {
                existingAttrOff = p;
                return;
            }
        }
        byte[] a = new byte[appAttrSize];
        put32(a, 0, nsIdx);
        put32(a, 4, nameIdx);
        put32(a, 8, valIdx);
        put16(a, 12, 8);
        a[14] = 0;
        a[15] = (byte) TYPE_STRING;
        put32(a, 16, valIdx);
        insertedAttr = a;
        // 找插入点：第一个 resourceId > 0x01010003 的属性之前（没有就追加到末尾）
        int pos = appAttrCount;
        for (int i = 0; i < appAttrCount; i++) {
            int p = appAttrOff + i * appAttrSize;
            int id = resourceIdOf(u32(src, p + 4));
            if (id != 0 && id > ID_ANDROID_NAME) { pos = i; break; }
        }
        insertAtPos = pos;
        insertedAttrOff = appAttrOff + pos * appAttrSize;
    }

    /**
     * 找「name」字符串索引，且要求它在 resource map 里是 0x01010003。
     * 没有这样的索引 → 追加一个 "name" 并扩展 resource map（补 0 到该索引，再写 0x01010003）。
     */
    private int findNameAttrIndex() {
        for (int i = 0; i < strings.size(); i++) {
            if ("name".equals(strings.get(i)) && resourceIdOf(i) == ID_ANDROID_NAME) return i;
        }
        if (resMapOff < 0) throw new IllegalStateException("AXML 没有 resource map，无法新增 android:name 属性");
        int idx = appendString("name");     // 强制追加：不能复用没有资源 ID 的同名串
        resMapDirty = true;
        resMapTargetIndex = idx;
        return idx;
    }

    private int appendString(String s) {
        if (strings.size() >= 131072) throw new Unsupported();
        int idx = strings.size();
        appended.add(utf8 ? enc8(s) : enc16(s));
        strings.add(s);
        return idx;
    }

    private boolean resMapDirty = false;
    private int resMapTargetIndex = -1;

    public byte[] toBytes() {
        byte[] newPool = buildPool();
        byte[] newElem = buildAppElement();
        byte[] newResMap = resMapDirty ? buildResMap() : null;

        ByteArrayOutputStream out = new ByteArrayOutputStream(src.length + newPool.length + 64);
        byte[] head = new byte[8];
        put16(head, 0, TYPE_XML);
        put16(head, 2, 8);
        out.write(head, 0, 8);

        int off = u16(src, 2);
        while (off < src.length) {
            int type = u16(src, off);
            int size = u32(src, off + 4);
            if (size <= 0) break;
            if (off == poolOff) out.write(newPool, 0, newPool.length);
            else if (off == resMapOff && newResMap != null) out.write(newResMap, 0, newResMap.length);
            else if (off == appElem) out.write(newElem, 0, newElem.length);
            else out.write(src, off, size);
            off += size;
        }
        byte[] all = out.toByteArray();
        put32(all, 4, all.length);
        return all;
    }

    private byte[] buildResMap() {
        int newCount = Math.max(resMapCount, resMapTargetIndex + 1);
        byte[] m = new byte[8 + newCount * 4];
        put16(m, 0, TYPE_RESOURCE_MAP);
        put16(m, 2, 8);
        put32(m, 4, m.length);
        for (int i = 0; i < resMapCount; i++) put32(m, 8 + i * 4, resIds[i]);
        put32(m, 8 + resMapTargetIndex * 4, ID_ANDROID_NAME);
        return m;
    }

    private byte[] buildPool() {
        int dataStart = poolOff + stringsStart;
        int dataEnd = stylesStart != 0 ? poolOff + stylesStart : poolOff + poolSize;
        byte[] data = new byte[dataEnd - dataStart];
        System.arraycopy(src, dataStart, data, 0, data.length);

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(data, 0, data.length);

        int newCount = strCount + appended.size();
        int[] newOffsets = new int[appended.size()];
        for (int k = 0; k < appended.size(); k++) {
            newOffsets[k] = body.size();
            byte[] blob = appended.get(k);
            body.write(blob, 0, blob.length);
            while ((body.size() % 4) != 0) body.write(0);
        }
        byte[] newData = body.toByteArray();

        int newStringsStart = 28 + newCount * 4;
        int newSize = newStringsStart + newData.length;

        byte[] p = new byte[newSize];
        put16(p, 0, TYPE_STRING_POOL);
        put16(p, 2, 28);
        put32(p, 4, newSize);
        put32(p, 8, newCount);
        put32(p, 12, 0);                       // styleCount 恒为 0（构造函数已拒绝）
        put32(p, 16, appended.isEmpty() ? poolFlags : (poolFlags & ~0x01));   // 追加过 → 清 SORTED_FLAG
        put32(p, 20, newStringsStart);
        put32(p, 24, 0);
        for (int i = 0; i < strCount; i++) put32(p, 28 + i * 4, strOffsets[i]);
        for (int k = 0; k < appended.size(); k++) put32(p, 28 + (strCount + k) * 4, newOffsets[k]);
        System.arraycopy(newData, 0, p, newStringsStart, newData.length);
        return p;
    }

    private byte[] buildAppElement() {
        int oldSize = u32(src, appElem + 4);
        if (existingAttrOff >= 0) {
            byte[] e = new byte[oldSize];
            System.arraycopy(src, appElem, e, 0, oldSize);
            int rel = existingAttrOff - appElem;
            put32(e, rel + 8, lastValueIndex);
            put16(e, rel + 12, 8);
            e[rel + 15] = (byte) TYPE_STRING;
            put32(e, rel + 16, lastValueIndex);
            return e;
        }
        byte[] e = new byte[oldSize + appAttrSize];
        int rel = insertedAttrOff - appElem;
        System.arraycopy(src, appElem, e, 0, rel);
        System.arraycopy(insertedAttr, 0, e, rel, appAttrSize);
        System.arraycopy(src, insertedAttrOff, e, rel + appAttrSize, oldSize - rel);
        put32(e, 4, oldSize + appAttrSize);
        put16(e, 28, appAttrCount + 1);
        // idIndex / classIndex / styleIndex 是属性数组下标，插在它们前面时要 +1
        for (int off = 30; off <= 34; off += 2) {
            int v = u16(e, off);
            if (v != 0 && v > insertAtPos) put16(e, off, v + 1);
        }
        return e;
    }
}
