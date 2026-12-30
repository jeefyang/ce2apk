package com.ce2apk.m0;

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

    private void parse() {
        if (u16(src, 0) != TYPE_XML) throw new IllegalArgumentException("不是 AXML（type=0x" + Integer.toHexString(u16(src, 0)) + "）");
        int off = u16(src, 2);
        while (off < src.length) {
            int type = u16(src, off);
            int size = u32(src, off + 4);
            if (size <= 0) break;
            if (type == TYPE_STRING_POOL) {
                poolOff = off; poolSize = size;
                strCount = u32(src, off + 8);
                styleCount = u32(src, off + 12);
                poolFlags = u32(src, off + 16);
                stringsStart = u32(src, off + 20);
                stylesStart = u32(src, off + 24);
                utf8 = (poolFlags & 0x100) != 0;
                strOffsets = new int[strCount];
                for (int i = 0; i < strCount; i++) strOffsets[i] = u32(src, off + 28 + i * 4);
                loadStrings();
            } else if (type == TYPE_RESOURCE_MAP) {
                resMapOff = off;
                resMapCount = (size - 8) / 4;
                resIds = new int[resMapCount];
                for (int i = 0; i < resMapCount; i++) resIds[i] = u32(src, off + 8 + i * 4);
            } else if (type == TYPE_START_ELEMENT && appElem < 0) {
                int nameIdx = u32(src, off + 20);
                if ("manifest".equals(getString(nameIdx)) && manElem < 0) {
                    manElem = off;
                    manAttrOff = off + 16 + u16(src, off + 24);
                    manAttrSize = u16(src, off + 26);
                    manAttrCount = u16(src, off + 28);
                }
                if ("application".equals(getString(nameIdx))) {
                    appElem = off;
                    appAttrOff = off + 16 + u16(src, off + 24);
                    appAttrSize = u16(src, off + 26);
                    appAttrCount = u16(src, off + 28);
                }
            }
            off += size;
        }
        if (poolOff < 0) throw new IllegalArgumentException("找不到字符串池");
        if (appElem < 0) throw new IllegalArgumentException("找不到 <application> 元素");
        if (styleCount > 0) throw new IllegalArgumentException("字符串池带 style（styleCount=" + styleCount + "），暂不支持");
        if (!utf8 && styleCount > 0) throw new IllegalArgumentException("不支持的字符串池形态");
    }

    private void loadStrings() {
        strings.clear();
        for (int i = 0; i < strCount; i++) {
            int p = poolOff + stringsStart + strOffsets[i];
            strings.add(utf8 ? decode8(p) : decode16(p));
        }
    }

    /** UTF-8 池：[utf16 长度 varint][utf8 字节长度 varint][字节][0] */
    private String decode8(int p) {
        int u16len = src[p] & 0xFF;
        if ((u16len & 0x80) != 0) { u16len = ((u16len & 0x7F) << 8) | (src[p + 1] & 0xFF); p += 2; } else p += 1;
        int byteLen = src[p] & 0xFF;
        if ((byteLen & 0x80) != 0) { byteLen = ((byteLen & 0x7F) << 8) | (src[p + 1] & 0xFF); p += 2; } else p += 1;
        return new String(src, p, byteLen, StandardCharsets.UTF_8);
    }

    private String decode16(int p) {
        int len = u16(src, p); p += 2;
        if ((len & 0x8000) != 0) { len = ((len & 0x7FFF) << 16) | u16(src, p); p += 2; }
        char[] cs = new char[len];
        for (int i = 0; i < len; i++) cs[i] = (char) u16(src, p + i * 2);
        return new String(cs);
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
        if (idx < 0 || idx >= strings.size()) return null;
        return strings.get(idx);
    }

    /** 追加一个字符串（若已存在则复用），返回索引 */
    public int addString(String s) {
        for (int i = 0; i < strings.size(); i++) if (s.equals(strings.get(i))) return i;
        int idx = strings.size();
        appended.add(utf8 ? enc8(s) : enc16(s));
        strings.add(s);
        return idx;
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

    /**
     * 读 <application android:name>：
     *   - 属性不存在 → null + APP_NAME_ABSENT
     *   - 读到值 → 值 + APP_NAME_OK
     *   - 属性在但读不出（rawValue 是 -1 且 typedValue 也不是字符串）→ null + APP_NAME_UNREADABLE
     */
    /** 所有「name」且 resource map 里是 0x01010003 的字符串索引 */
    private List<Integer> nameAttrIndexes() {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < strings.size(); i++) {
            if ("name".equals(strings.get(i)) && resourceIdOf(i) == ID_ANDROID_NAME) out.add(i);
        }
        return out;
    }

    /** <manifest package="..."> —— 用于把 .App / App 这种相对名补成全限定名 */
    public String getPackage() {
        if (manElem < 0) return null;
        for (int i = 0; i < manAttrCount; i++) {
            int p = manAttrOff + i * manAttrSize;
            int nm = u32(src, p + 4);
            if ("package".equals(getString(nm)) && u32(src, p) == -1) {
                int raw = u32(src, p + 8);
                if (raw != -1) return getString(raw);
            }
        }
        return null;
    }

    public String getApplicationName() {
        List<Integer> nameIdx = nameAttrIndexes();
        int nsIdx = findString(ANDROID_NS);
        if (nameIdx.isEmpty() || nsIdx < 0) { appNameState = APP_NAME_ABSENT; return null; }
        for (int i = 0; i < appAttrCount; i++) {
            int p = appAttrOff + i * appAttrSize;
            if (u32(src, p) == nsIdx && nameIdx.contains(u32(src, p + 4))) {
                int raw = u32(src, p + 8);
                if (raw != -1 && getString(raw) != null) { appNameState = APP_NAME_OK; return getString(raw); }
                int dataType = src[p + 15] & 0xFF;
                int data = u32(src, p + 16);
                if (dataType == TYPE_STRING && getString(data) != null) { appNameState = APP_NAME_OK; return getString(data); }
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
            if (u32(src, p) == nsIdx && u32(src, p + 4) == nameIdx) {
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
            if (v != 0 && v >= insertAtPos) put16(e, off, v + 1);
        }
        return e;
    }
}
