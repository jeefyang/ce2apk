package com.ce2apk.patcher;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.zip.Adler32;

import static com.ce2apk.patcher.Axml.put16;
import static com.ce2apk.patcher.Axml.put32;

/**
 * 零依赖纯 Java 微型 DEX v035 合成器：在手机端无 javac/d8 环境下生成单类 DEX，定义：
 *
 *   package com.ce2apk;
 *   public class DynBoot extends <superClassName> {
 *       public DynBoot() { super(); }
 *       @Override public void attachBaseContext(android.content.Context base) {
 *           com.ce2apk.Boot.beforeAttach();
 *           super.attachBaseContext(base);
 *           com.ce2apk.Boot.afterAttach();
 *       }
 *       @Override public void onCreate() {
 *           super.onCreate();
 *           com.ce2apk.Boot.afterCreate(this);
 *       }
 *   }
 */
final class DynBootDex {
    private DynBootDex() {}

    private static final String APP_DESC = "Landroid/app/Application;";
    private static final String CTX_DESC = "Landroid/content/Context;";
    private static final String BOOT_DESC = "Lcom/ce2apk/Boot;";
    private static final String DYN_DESC = "Lcom/ce2apk/DynBoot;";
    private static final String VOID_DESC = "V";
    private static final String SHORTY_V = "V";
    private static final String SHORTY_VL = "VL";
    private static final String SOURCE_FILE = "DynBoot.java";

    private static final String M_INIT = "<init>";
    private static final String M_BEFORE_ATTACH = "beforeAttach";
    private static final String M_AFTER_ATTACH = "afterAttach";
    private static final String M_AFTER_CREATE = "afterCreate";
    private static final String M_ATTACH_BASE = "attachBaseContext";
    private static final String M_ON_CREATE = "onCreate";

    private static final int ACC_PUBLIC = 0x0001;
    private static final int ACC_CONSTRUCTOR = 0x10000;

    private static final int TYPE_HEADER_ITEM = 0x0000;
    private static final int TYPE_STRING_ID_ITEM = 0x0001;
    private static final int TYPE_TYPE_ID_ITEM = 0x0002;
    private static final int TYPE_PROTO_ID_ITEM = 0x0003;
    private static final int TYPE_METHOD_ID_ITEM = 0x0005;
    private static final int TYPE_CLASS_DEF_ITEM = 0x0006;
    private static final int TYPE_MAP_LIST = 0x1000;
    private static final int TYPE_TYPE_LIST = 0x1001;
    private static final int TYPE_CLASS_DATA_ITEM = 0x2000;
    private static final int TYPE_CODE_ITEM = 0x2001;
    private static final int TYPE_STRING_DATA_ITEM = 0x2002;

    private static boolean isIllegalDexChar(char c) {
        return Character.isISOControl(c)
                || Character.isIdentifierIgnorable(c)
                || (c >= 0x2000 && c <= 0x200F)
                || (c >= 0x2028 && c <= 0x202F)
                || (c >= 0xFFF0 && c <= 0xFFFF);
    }

    static boolean isValidSuperClassName(String name) {
        if (name == null || name.isEmpty() || name.length() > 1024) return false;
        if (Patcher.BOOT.equals(name) || Patcher.DYN_BOOT.equals(name)) return false;
        String[] parts = name.split("\\.", -1);
        if (parts.length < 2) return false;
        for (String part : parts) {
            if (part.isEmpty()) return false;
            char first = part.charAt(0);
            if (!Character.isJavaIdentifierStart(first) || isIllegalDexChar(first)) return false;
            for (int i = 1; i < part.length(); i++) {
                char c = part.charAt(i);
                if (!Character.isJavaIdentifierPart(c) || isIllegalDexChar(c)) return false;
            }
        }
        return true;
    }

    private static final class Proto implements Comparable<Proto> {
        final String key;
        final int shortyIdx;
        final int returnTypeIdx;
        final int[] params;
        int paramsOff;

        Proto(String key, int shortyIdx, int returnTypeIdx, int[] params) {
            this.key = key;
            this.shortyIdx = shortyIdx;
            this.returnTypeIdx = returnTypeIdx;
            this.params = params;
        }

        @Override
        public int compareTo(Proto o) {
            int cmp = Integer.compare(this.returnTypeIdx, o.returnTypeIdx);
            if (cmp != 0) return cmp;
            int n = Math.min(this.params.length, o.params.length);
            for (int i = 0; i < n; i++) {
                cmp = Integer.compare(this.params[i], o.params[i]);
                if (cmp != 0) return cmp;
            }
            return Integer.compare(this.params.length, o.params.length);
        }
    }

    private static final class MethodRef implements Comparable<MethodRef> {
        final String key;
        final int classIdx;
        final int protoIdx;
        final int nameIdx;

        MethodRef(String key, int classIdx, int protoIdx, int nameIdx) {
            this.key = key;
            this.classIdx = classIdx;
            this.protoIdx = protoIdx;
            this.nameIdx = nameIdx;
        }

        @Override
        public int compareTo(MethodRef o) {
            int cmp = Integer.compare(this.classIdx, o.classIdx);
            if (cmp != 0) return cmp;
            cmp = Integer.compare(this.nameIdx, o.nameIdx);
            if (cmp != 0) return cmp;
            return Integer.compare(this.protoIdx, o.protoIdx);
        }
    }

    static byte[] build(String superClassName) throws IOException {
        if (!isValidSuperClassName(superClassName)) {
            throw new IllegalArgumentException("Invalid superclass name: " + superClassName);
        }
        String superDesc = "L" + superClassName.replace('.', '/') + ";";

        // 1. string_ids: sorted by unsigned UTF-16 code unit order (Java String.compareTo).
        TreeSet<String> stringSet = new TreeSet<>();
        Collections.addAll(stringSet,
                APP_DESC, CTX_DESC, BOOT_DESC, DYN_DESC, superDesc, VOID_DESC,
                SHORTY_V, SHORTY_VL, SOURCE_FILE,
                M_INIT, M_BEFORE_ATTACH, M_AFTER_ATTACH, M_AFTER_CREATE, M_ATTACH_BASE, M_ON_CREATE);
        List<String> strings = new ArrayList<>(stringSet);
        Map<String, Integer> strIdx = new HashMap<>();
        for (int i = 0; i < strings.size(); i++) strIdx.put(strings.get(i), i);

        // 2. type_ids: sorted by descriptor string_idx ascending.
        TreeSet<Integer> typeStrSet = new TreeSet<>();
        for (String desc : new String[]{APP_DESC, CTX_DESC, BOOT_DESC, DYN_DESC, superDesc, VOID_DESC}) {
            typeStrSet.add(strIdx.get(desc));
        }
        List<Integer> typeStrIdxs = new ArrayList<>(typeStrSet);
        Map<String, Integer> typeIdx = new HashMap<>();
        for (int i = 0; i < typeStrIdxs.size(); i++) {
            typeIdx.put(strings.get(typeStrIdxs.get(i)), i);
        }

        // 3. proto_ids: sorted by (return_type_idx, parameters).
        int voidType = typeIdx.get(VOID_DESC);
        int appType = typeIdx.get(APP_DESC);
        int ctxType = typeIdx.get(CTX_DESC);
        List<Proto> protos = new ArrayList<>(3);
        protos.add(new Proto("()V", strIdx.get(SHORTY_V), voidType, new int[0]));
        protos.add(new Proto("(App)V", strIdx.get(SHORTY_VL), voidType, new int[]{appType}));
        protos.add(new Proto("(Ctx)V", strIdx.get(SHORTY_VL), voidType, new int[]{ctxType}));
        Collections.sort(protos);
        Map<String, Integer> protoIdx = new HashMap<>();
        for (int i = 0; i < protos.size(); i++) protoIdx.put(protos.get(i).key, i);

        // 4. method_ids: sorted by (class_idx, name_idx, proto_idx).
        int bootType = typeIdx.get(BOOT_DESC);
        int dynType = typeIdx.get(DYN_DESC);
        int superType = typeIdx.get(superDesc);
        int pV = protoIdx.get("()V");
        int pAppV = protoIdx.get("(App)V");
        int pCtxV = protoIdx.get("(Ctx)V");

        List<MethodRef> methods = new ArrayList<>(9);
        methods.add(new MethodRef("boot.beforeAttach", bootType, pV, strIdx.get(M_BEFORE_ATTACH)));
        methods.add(new MethodRef("boot.afterAttach", bootType, pV, strIdx.get(M_AFTER_ATTACH)));
        methods.add(new MethodRef("boot.afterCreate", bootType, pAppV, strIdx.get(M_AFTER_CREATE)));
        methods.add(new MethodRef("dyn.init", dynType, pV, strIdx.get(M_INIT)));
        methods.add(new MethodRef("dyn.attach", dynType, pCtxV, strIdx.get(M_ATTACH_BASE)));
        methods.add(new MethodRef("dyn.onCreate", dynType, pV, strIdx.get(M_ON_CREATE)));
        methods.add(new MethodRef("super.init", superType, pV, strIdx.get(M_INIT)));
        methods.add(new MethodRef("super.attach", superType, pCtxV, strIdx.get(M_ATTACH_BASE)));
        methods.add(new MethodRef("super.onCreate", superType, pV, strIdx.get(M_ON_CREATE)));
        Collections.sort(methods);
        Map<String, Integer> methodIdx = new HashMap<>();
        for (int i = 0; i < methods.size(); i++) methodIdx.put(methods.get(i).key, i);

        // Fixed header + ID tables layout (all sizes are multiples of 4).
        int headerSize = 112;
        int stringIdsOff = headerSize;
        int typeIdsOff = stringIdsOff + 4 * strings.size();
        int protoIdsOff = typeIdsOff + 4 * typeStrIdxs.size();
        int methodIdsOff = protoIdsOff + 12 * protos.size();
        int classDefsOff = methodIdsOff + 8 * methods.size();
        int dataOff = classDefsOff + 32;

        // 5. Build data section.
        ByteArrayOutputStream data = new ByteArrayOutputStream(512);

        // 5a. code_item section (4-byte aligned per item).
        int codeItemsOff = dataOff + data.size();

        // <init>()V: invoke-direct {p0}, <super>.<init>()V; return-void
        align4(data, dataOff);
        int codeOffInit = dataOff + data.size();
        writeCodeItem(data, 1, 1, 1, new int[]{
                0x1070, methodIdx.get("super.init"), 0x0000,
                0x000e
        });

        // attachBaseContext(Context): beforeAttach(); super.attachBaseContext(base); afterAttach(); return-void
        align4(data, dataOff);
        int codeOffAttach = dataOff + data.size();
        writeCodeItem(data, 2, 2, 2, new int[]{
                0x0071, methodIdx.get("boot.beforeAttach"), 0x0000,
                0x206f, methodIdx.get("super.attach"), 0x0010,
                0x0071, methodIdx.get("boot.afterAttach"), 0x0000,
                0x000e
        });

        // onCreate(): super.onCreate(); Boot.afterCreate(this); return-void
        align4(data, dataOff);
        int codeOffOnCreate = dataOff + data.size();
        writeCodeItem(data, 1, 1, 1, new int[]{
                0x106f, methodIdx.get("super.onCreate"), 0x0000,
                0x1071, methodIdx.get("boot.afterCreate"), 0x0000,
                0x000e
        });

        // 5b. type_list section (4-byte aligned per item; no trailing padding before 1-byte section).
        align4(data, dataOff);
        int typeListsOff = dataOff + data.size();
        int typeListCount = 0;
        for (Proto p : protos) {
            if (p.params.length == 0) {
                p.paramsOff = 0;
            } else {
                align4(data, dataOff);
                p.paramsOff = dataOff + data.size();
                writeU32(data, p.params.length);
                for (int t : p.params) writeU16(data, t);
                typeListCount++;
            }
        }

        // 5c. string_data_item section (1-byte aligned).
        int stringDataSectionOff = dataOff + data.size();
        int[] stringDataOffs = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            stringDataOffs[i] = dataOff + data.size();
            writeMutf8StringData(data, strings.get(i));
        }

        // 5d. class_data_item section (1-byte aligned).
        int classDataOff = dataOff + data.size();
        writeUleb128(data, 0); // static_fields_size
        writeUleb128(data, 0); // instance_fields_size
        writeUleb128(data, 1); // direct_methods_size
        writeUleb128(data, 2); // virtual_methods_size

        // direct_methods[0]: <init>()V
        writeUleb128(data, methodIdx.get("dyn.init"));
        writeUleb128(data, ACC_PUBLIC | ACC_CONSTRUCTOR);
        writeUleb128(data, codeOffInit);

        // virtual_methods: sorted by method_idx ascending, encoded as diffs.
        int[][] virtuals = new int[][]{
                {methodIdx.get("dyn.attach"), ACC_PUBLIC, codeOffAttach},
                {methodIdx.get("dyn.onCreate"), ACC_PUBLIC, codeOffOnCreate}
        };
        if (virtuals[0][0] > virtuals[1][0]) {
            int[] tmp = virtuals[0];
            virtuals[0] = virtuals[1];
            virtuals[1] = tmp;
        }
        int prevMethod = 0;
        for (int[] vm : virtuals) {
            writeUleb128(data, vm[0] - prevMethod);
            writeUleb128(data, vm[1]);
            writeUleb128(data, vm[2]);
            prevMethod = vm[0];
        }

        // 5e. map_list section (4-byte aligned).
        align4(data, dataOff);
        int mapOff = dataOff + data.size();
        int[][] mapItems = new int[][]{
                {TYPE_HEADER_ITEM, 1, 0},
                {TYPE_STRING_ID_ITEM, strings.size(), stringIdsOff},
                {TYPE_TYPE_ID_ITEM, typeStrIdxs.size(), typeIdsOff},
                {TYPE_PROTO_ID_ITEM, protos.size(), protoIdsOff},
                {TYPE_METHOD_ID_ITEM, methods.size(), methodIdsOff},
                {TYPE_CLASS_DEF_ITEM, 1, classDefsOff},
                {TYPE_CODE_ITEM, 3, codeItemsOff},
                {TYPE_TYPE_LIST, typeListCount, typeListsOff},
                {TYPE_STRING_DATA_ITEM, strings.size(), stringDataSectionOff},
                {TYPE_CLASS_DATA_ITEM, 1, classDataOff},
                {TYPE_MAP_LIST, 1, mapOff}
        };
        writeU32(data, mapItems.length);
        for (int[] item : mapItems) {
            writeU16(data, item[0]);
            writeU16(data, 0);
            writeU32(data, item[1]);
            writeU32(data, item[2]);
        }

        byte[] dataBytes = data.toByteArray();
        int fileSize = dataOff + dataBytes.length;
        byte[] dex = new byte[fileSize];

        // 6. Write header (0..111).
        dex[0] = 'd'; dex[1] = 'e'; dex[2] = 'x'; dex[3] = '\n';
        dex[4] = '0'; dex[5] = '3'; dex[6] = '5'; dex[7] = 0;
        put32(dex, 32, fileSize);
        put32(dex, 36, headerSize);
        put32(dex, 40, 0x12345678);
        put32(dex, 44, 0); // link_size
        put32(dex, 48, 0); // link_off
        put32(dex, 52, mapOff);
        put32(dex, 56, strings.size());
        put32(dex, 60, stringIdsOff);
        put32(dex, 64, typeStrIdxs.size());
        put32(dex, 68, typeIdsOff);
        put32(dex, 72, protos.size());
        put32(dex, 76, protoIdsOff);
        put32(dex, 80, 0); // field_ids_size
        put32(dex, 84, 0); // field_ids_off
        put32(dex, 88, methods.size());
        put32(dex, 92, methodIdsOff);
        put32(dex, 96, 1); // class_defs_size
        put32(dex, 100, classDefsOff);
        put32(dex, 104, dataBytes.length);
        put32(dex, 108, dataOff);

        // 7. Write string_ids.
        for (int i = 0; i < stringDataOffs.length; i++) {
            put32(dex, stringIdsOff + 4 * i, stringDataOffs[i]);
        }

        // 8. Write type_ids.
        for (int i = 0; i < typeStrIdxs.size(); i++) {
            put32(dex, typeIdsOff + 4 * i, typeStrIdxs.get(i));
        }

        // 9. Write proto_ids.
        for (int i = 0; i < protos.size(); i++) {
            Proto p = protos.get(i);
            int off = protoIdsOff + 12 * i;
            put32(dex, off, p.shortyIdx);
            put32(dex, off + 4, p.returnTypeIdx);
            put32(dex, off + 8, p.paramsOff);
        }

        // 10. Write method_ids (class_idx u16, proto_idx u16, name_idx u32).
        for (int i = 0; i < methods.size(); i++) {
            MethodRef m = methods.get(i);
            int off = methodIdsOff + 8 * i;
            put16(dex, off, m.classIdx);
            put16(dex, off + 2, m.protoIdx);
            put32(dex, off + 4, m.nameIdx);
        }

        // 11. Write class_defs[0] (Lcom/ce2apk/DynBoot;).
        put32(dex, classDefsOff, dynType);
        put32(dex, classDefsOff + 4, ACC_PUBLIC);
        put32(dex, classDefsOff + 8, superType);
        put32(dex, classDefsOff + 12, 0); // interfaces_off
        put32(dex, classDefsOff + 16, strIdx.get(SOURCE_FILE));
        put32(dex, classDefsOff + 20, 0); // annotations_off
        put32(dex, classDefsOff + 24, classDataOff);
        put32(dex, classDefsOff + 28, 0); // static_values_off

        // 12. Copy data section.
        System.arraycopy(dataBytes, 0, dex, dataOff, dataBytes.length);

        // 13. Compute SHA-1 signature (bytes 32..end -> bytes 12..31) and Adler32 checksum (bytes 12..end -> bytes 8..11).
        updateChecksums(dex);
        return dex;
    }

    static void updateChecksums(byte[] dex) throws IOException {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            sha1.update(dex, 32, dex.length - 32);
            byte[] sig = sha1.digest();
            System.arraycopy(sig, 0, dex, 12, 20);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-1 unavailable", e);
        }
        Adler32 adler = new Adler32();
        adler.update(dex, 12, dex.length - 12);
        put32(dex, 8, (int) adler.getValue());
    }

    private static void writeCodeItem(ByteArrayOutputStream out, int regs, int ins, int outs, int[] insns) {
        writeU16(out, regs);
        writeU16(out, ins);
        writeU16(out, outs);
        writeU16(out, 0); // tries_size
        writeU32(out, 0); // debug_info_off
        writeU32(out, insns.length);
        for (int unit : insns) writeU16(out, unit);
    }

    private static void align4(ByteArrayOutputStream out, int base) {
        while (((base + out.size()) & 3) != 0) out.write(0);
    }

    private static void writeU16(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream out, int v) {
        out.write(v & 0xFF);
        out.write((v >>> 8) & 0xFF);
        out.write((v >>> 16) & 0xFF);
        out.write((v >>> 24) & 0xFF);
    }

    private static void writeUleb128(ByteArrayOutputStream out, int value) {
        int v = value;
        do {
            int b = v & 0x7F;
            v >>>= 7;
            if (v != 0) b |= 0x80;
            out.write(b);
        } while (v != 0);
    }

    private static void writeMutf8StringData(ByteArrayOutputStream out, String s) {
        writeUleb128(out, s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != 0 && c <= 0x7F) {
                out.write(c);
            } else if (c <= 0x7FF) {
                out.write(0xC0 | ((c >>> 6) & 0x1F));
                out.write(0x80 | (c & 0x3F));
            } else {
                out.write(0xE0 | ((c >>> 12) & 0x0F));
                out.write(0x80 | ((c >>> 6) & 0x3F));
                out.write(0x80 | (c & 0x3F));
            }
        }
        out.write(0);
    }
}
