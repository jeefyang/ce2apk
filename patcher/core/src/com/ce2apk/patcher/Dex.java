package com.ce2apk.patcher;

import java.io.*;
import java.util.*;
import static com.ce2apk.patcher.Axml.put32;
import static com.ce2apk.patcher.Axml.u16;
import static com.ce2apk.patcher.Axml.u32;

/**
 * 解析 DEX class_def / class_data_item，并支持原地清除类级及方法级
 * （onCreate()V、attachBaseContext(Landroid/content/Context;)V）的 ACC_FINAL (0x10)。
 */
final class Dex {
    static final int ACC_FINAL = 0x10;
    private static final String CTX_DESC = "Landroid/content/Context;";

    final int flags;
    final String parent;
    final boolean finalOnCreate;
    final boolean finalAttachBase;

    private Dex(int flags, String parent, boolean finalOnCreate, boolean finalAttachBase) {
        this.flags = flags;
        this.parent = parent;
        this.finalOnCreate = finalOnCreate;
        this.finalAttachBase = finalAttachBase;
    }

    boolean hasBlockingFinal() {
        return (flags & ACC_FINAL) != 0 || finalOnCreate || finalAttachBase;
    }

    static String descriptorToClassName(String desc) {
        if (desc == null || desc.length() < 3 || desc.charAt(0) != 'L' || desc.charAt(desc.length() - 1) != ';') {
            return null;
        }
        return desc.substring(1, desc.length() - 1).replace('/', '.');
    }

    private static void validateHeader(byte[] data) throws IOException {
        if (data == null || data.length < 112 || u32(data, 0) != 0x0a786564
                || u32(data, 32) != data.length || u32(data, 36) != 112 || u32(data, 40) != 0x12345678)
            throw new IOException("bad dex");
        int count = u32(data, 96), offset = u32(data, 100);
        if (count < 0 || (count > 0 && (offset < 112 || offset + 32L * count > data.length)))
            throw new IOException("bad class_defs");
    }

    private static int findClassDefOffset(byte[] data, String name) throws IOException {
        validateHeader(data);
        int count = u32(data, 96), offset = u32(data, 100);
        String target = "L" + name.replace('.', '/') + ";";
        for (int i = 0; i < count; i++, offset += 32) {
            if (target.equals(type(data, u32(data, offset)))) return offset;
        }
        return -1;
    }

    static Dex find(byte[] data, String name) throws IOException {
        int offset = findClassDefOffset(data, name);
        if (offset < 0) return null;
        int flags = u32(data, offset + 4);
        int parentIdx = u32(data, offset + 8);
        String parent = parentIdx == -1 ? null : type(data, parentIdx);
        boolean[] finalMethods = new boolean[2]; // [0]=onCreate, [1]=attachBaseContext
        scanVirtualFinalMethods(data, u32(data, offset + 24), finalMethods, null);
        return new Dex(flags, parent, finalMethods[0], finalMethods[1]);
    }

    /**
     * 清除单个类的类级与方法级（onCreate()V / attachBaseContext(Context)V）ACC_FINAL，并重算 SHA-1 与 Adler32。
     * 未找到该类或无任何上述 final 标志时返回 null（不修改原数组）。
     */
    static byte[] definal(byte[] dexData, String className) throws IOException {
        if (className == null) return null;
        return definal(dexData, Collections.singleton(className));
    }

    /**
     * 一次性清除给定类集合在当前 DEX 中的类级与方法级（onCreate()V / attachBaseContext(Context)V）ACC_FINAL，
     * 并重算 SHA-1 与 Adler32。若无任何需清除的标志则返回 null（不修改原数组）。
     */
    static byte[] definal(byte[] dexData, Collection<String> classNames) throws IOException {
        validateHeader(dexData);
        if (classNames == null || classNames.isEmpty()) return null;
        Set<String> targets = new HashSet<>();
        for (String name : classNames) {
            if (name != null) targets.add("L" + name.replace('.', '/') + ";");
        }
        if (targets.isEmpty()) return null;

        List<Integer> classFlagOffsets = new ArrayList<>();
        List<Integer> methodFlagOffsets = new ArrayList<>();
        int count = u32(dexData, 96), offset = u32(dexData, 100);
        for (int i = 0; i < count; i++, offset += 32) {
            if (!targets.contains(type(dexData, u32(dexData, offset)))) continue;
            int flags = u32(dexData, offset + 4);
            if ((flags & ACC_FINAL) != 0) classFlagOffsets.add(offset + 4);
            scanVirtualFinalMethods(dexData, u32(dexData, offset + 24), null, methodFlagOffsets);
        }
        if (classFlagOffsets.isEmpty() && methodFlagOffsets.isEmpty()) return null;

        byte[] copy = dexData.clone();
        for (int flagOff : classFlagOffsets) {
            put32(copy, flagOff, u32(copy, flagOff) & ~ACC_FINAL);
        }
        for (int flagOff : methodFlagOffsets) {
            int[] beforePos = new int[]{flagOff};
            int beforeVal = readUleb128(copy, beforePos);
            int beforeLen = beforePos[0] - flagOff;
            // ACC_FINAL (0x10) is bit 4 of byte 0 (value bits 0..6); clearing it never alters ULEB128 byte length.
            copy[flagOff] = (byte) (copy[flagOff] & ~ACC_FINAL);
            int[] afterPos = new int[]{flagOff};
            int afterVal = readUleb128(copy, afterPos);
            int afterLen = afterPos[0] - flagOff;
            if (afterLen != beforeLen || afterVal != (beforeVal & ~ACC_FINAL)) {
                throw new IOException("ULEB128 length invariant violated at " + flagOff);
            }
        }
        DynBootDex.updateChecksums(copy);
        return copy;
    }

    /**
     * 扫描 class_data_item 的 virtual_methods，识别 onCreate()V 与 attachBaseContext(Context)V 的 ACC_FINAL。
     * finalFound (可选, len>=2): [0]=onCreate final, [1]=attachBaseContext final。
     * methodFlagOffsets (可选): 记录需要原地清除 ACC_FINAL 的 ULEB128 首字节偏移。
     */
    private static void scanVirtualFinalMethods(byte[] d, int classDataOff,
                                                boolean[] finalFound,
                                                List<Integer> methodFlagOffsets) throws IOException {
        if (classDataOff == 0) return;
        if (classDataOff < 112 || classDataOff >= d.length) throw new IOException("bad class_data_off");
        int[] pos = new int[]{classDataOff};
        int staticFieldsSize = readUleb128(d, pos);
        int instanceFieldsSize = readUleb128(d, pos);
        int directMethodsSize = readUleb128(d, pos);
        int virtualMethodsSize = readUleb128(d, pos);
        if (staticFieldsSize < 0 || instanceFieldsSize < 0 || directMethodsSize < 0 || virtualMethodsSize < 0)
            throw new IOException("negative class_data counts");

        for (int i = 0; i < staticFieldsSize; i++) {
            readUleb128(d, pos); // field_idx_diff
            readUleb128(d, pos); // access_flags
        }
        for (int i = 0; i < instanceFieldsSize; i++) {
            readUleb128(d, pos); // field_idx_diff
            readUleb128(d, pos); // access_flags
        }
        for (int i = 0; i < directMethodsSize; i++) {
            readUleb128(d, pos); // method_idx_diff
            readUleb128(d, pos); // access_flags
            readUleb128(d, pos); // code_off
        }

        int methodCount = u32(d, 88);
        int methodIdx = 0;
        for (int i = 0; i < virtualMethodsSize; i++) {
            int diff = readUleb128(d, pos);
            if (diff < 0 || (i > 0 && diff == 0)) throw new IOException("bad virtual method_idx_diff");
            long nextIdx = (long) methodIdx + diff;
            if (nextIdx >= methodCount) throw new IOException("virtual method_idx out of bounds");
            methodIdx = (int) nextIdx;

            int flagOff = pos[0];
            int accessFlags = readUleb128(d, pos);
            readUleb128(d, pos); // code_off

            if ((accessFlags & ACC_FINAL) == 0) continue;
            int kind = targetMethodKind(d, methodIdx);
            if (kind == 1) {
                if (finalFound != null) finalFound[0] = true;
                if (methodFlagOffsets != null) methodFlagOffsets.add(flagOff);
            } else if (kind == 2) {
                if (finalFound != null) finalFound[1] = true;
                if (methodFlagOffsets != null) methodFlagOffsets.add(flagOff);
            }
        }
    }

    /** Returns 1 for onCreate()V, 2 for attachBaseContext(Landroid/content/Context;)V, 0 otherwise. */
    private static int targetMethodKind(byte[] d, int methodIdx) throws IOException {
        int methodCount = u32(d, 88), methodOff = u32(d, 92);
        if (methodIdx < 0 || methodIdx >= methodCount || methodOff < 112 || methodOff + 8L * methodCount > d.length)
            throw new IOException("bad method index");
        int mOff = methodOff + 8 * methodIdx;
        int protoIdx = u16(d, mOff + 2);
        int nameIdx = u32(d, mOff + 4);
        String name = string(d, nameIdx);
        boolean isOnCreate = "onCreate".equals(name);
        boolean isAttach = !isOnCreate && "attachBaseContext".equals(name);
        if (!isOnCreate && !isAttach) return 0;

        int protoCount = u32(d, 72), protoOff = u32(d, 76);
        if (protoIdx < 0 || protoIdx >= protoCount || protoOff < 112 || protoOff + 12L * protoCount > d.length)
            throw new IOException("bad proto index");
        int pOff = protoOff + 12 * protoIdx;
        if (!"V".equals(type(d, u32(d, pOff + 4)))) return 0;
        int paramsOff = u32(d, pOff + 8);
        if (isOnCreate) return paramsOff == 0 ? 1 : 0;

        if (paramsOff == 0) return 0;
        if (paramsOff < 112 || paramsOff + 6L > d.length) throw new IOException("bad type_list offset");
        int paramCount = u32(d, paramsOff);
        if (paramCount != 1) return 0;
        return CTX_DESC.equals(type(d, u16(d, paramsOff + 4))) ? 2 : 0;
    }

    static int readUleb128(byte[] d, int[] pos) throws IOException {
        int p = pos[0];
        int result = 0;
        int shift = 0;
        for (int i = 0; i < 5; i++) {
            if (p >= d.length) throw new IOException("truncated uleb128");
            int b = d[p++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                if (i == 4 && (b & 0xF0) != 0) throw new IOException("uleb128 overflow");
                pos[0] = p;
                return result;
            }
            shift += 7;
        }
        throw new IOException("bad uleb128");
    }

    private static String type(byte[] d, int index) throws IOException {
        int typeCount = u32(d, 64), typeOff = u32(d, 68);
        if (index < 0 || index >= typeCount || typeOff < 112 || typeOff + 4L * typeCount > d.length)
            throw new IOException("bad type index");
        return string(d, u32(d, typeOff + 4 * index));
    }

    private static String string(byte[] d, int id) throws IOException {
        int strCount = u32(d, 56), strOff = u32(d, 60);
        if (id < 0 || id >= strCount || strOff < 112 || strOff + 4L * strCount > d.length)
            throw new IOException("bad string index");
        int p = u32(d, strOff + 4 * id);
        if (p < 112 || p >= d.length) throw new IOException("bad string data offset");
        int start = p;
        while (p < d.length && d[p++] < 0) if (p - start >= 5) throw new IOException("bad uleb128");
        int end = p;
        while (end < d.length && d[end] != 0) end++;
        if (end >= d.length) throw new IOException("unterminated string");
        // DataInputStream.readUTF uses the same encoding with a two-byte byte count.
        int n = end - p;
        if (n > 65535) throw new IOException("long descriptor");
        byte[] bytes = new byte[n + 2];
        bytes[0] = (byte)(n >>> 8);
        bytes[1] = (byte)n;
        System.arraycopy(d, p, bytes, 2, n);
        return new DataInputStream(new ByteArrayInputStream(bytes)).readUTF();
    }
}
