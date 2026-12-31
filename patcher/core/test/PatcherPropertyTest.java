package com.ce2apk.patcher;

import java.io.*;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;
import static com.ce2apk.patcher.Axml.*;
import static com.ce2apk.patcher.ApkZip.*;
import static com.ce2apk.patcher.PatcherErrors.*;
import static com.ce2apk.patcher.VersionHistory.compareVersions;

public final class PatcherPropertyTest {
    static final Random rng = new Random(20261230L);
    static int checks;
    static File apk, so, output;
    static byte[] xml;

    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label + " at check " + checks);
        checks++;
    }

    static void reject(Runnable parse, String label) {
        try {
            parse.run();
            throw new AssertionError(label);
        } catch (IllegalArgumentException expected) { checks++; }
    }

    static byte[] field(byte[] src, int p, int value) {
        byte[] b = src.clone();
        put32(b, p, value);
        return b;
    }

    // round9: expand the actual offset table, sharing string zero for padding.
    static byte[] pool(int count) {
        int cut = 36 + 4 * u32(xml, 16), extra = 36 + 4 * count - cut;
        byte[] b = Arrays.copyOf(xml, xml.length + extra);
        Arrays.fill(b, cut, cut + extra, (byte)0);
        System.arraycopy(xml, cut, b, cut + extra, xml.length - cut);
        put32(b, 4, b.length);
        put32(b, 12, u32(xml, 12) + extra);
        put32(b, 16, count);
        put32(b, 28, u32(xml, 28) + extra);
        return b;
    }

    // round9: surround uses-sdk with matched, attribute-free elements.
    static byte[] nested(int sdk, int depth) {
        int end = sdk + u32(xml, sdk + 4);
        check(u16(xml, end) == 0x103, "sdk end");
        int after = end + u32(xml, end + 4);
        byte[] b = Arrays.copyOf(xml, xml.length + 60 * depth);
        int p = sdk;
        for (int i = 0; i < depth; i++, p += 36) {
            System.arraycopy(xml, sdk, b, p, 36);
            put32(b, p + 4, 36);
            put16(b, p + 28, 0);
        }
        System.arraycopy(xml, sdk, b, p, after - sdk);
        p += after - sdk;
        for (int i = 0; i < depth; i++, p += 24)
            System.arraycopy(xml, end, b, p, 24);
        System.arraycopy(xml, after, b, p, xml.length - after);
        put32(b, 4, b.length);
        return b;
    }

    // round9/11: pool arithmetic, unsupported styles and controlled parse failures.
    static void axmlBounds() throws IOException {
        expect(manifestArchive(field(xml, 20, 1), "classes.dex"), null, ERR_AXML_UNSUPPORTED);
        expect(manifestArchive(field(xml, 36, Integer.MAX_VALUE), "classes.dex"), null, ERR_AXML_MALFORMED);
        for (int n : new int[]{131071, 131072, 131073, 131100}) {
            if (n > 131072) reject(() -> new Axml(pool(n)), "oversized pool");
            else {
                Axml a = new Axml(pool(n));
                if (n < 131072) a.addString("padding");
                reject(() -> a.addString("overflow"), "append limit");
            }
        }
        for (int i = 0; i < 500; i++) {
            int slot = 36 + 4 * rng.nextInt(u32(xml, 16));
            for (int off : new int[]{-1, u32(xml, 12), Integer.MAX_VALUE - i, Integer.MIN_VALUE + i})
                reject(() -> new Axml(field(xml, slot, off)), "offset " + off);
            try {
                new Axml(field(xml, 20, 1 + rng.nextInt(10000)));
                throw new AssertionError("styles");
            } catch (Axml.Unsupported expected) { checks++; }
            byte[] cut = Arrays.copyOf(xml, rng.nextInt(xml.length));
            reject(() -> new Axml(cut), "truncated " + cut.length);
            if (cut.length >= 8 && cut.length < 8 + u32(xml, 12)) {
                put32(cut, 4, cut.length);
                reject(() -> new Axml(cut), "truncated pool");
            }
            byte[] flip = xml.clone();
            flip[rng.nextInt(flip.length)] ^= 1 << rng.nextInt(8);
            try { new Axml(flip).getApplicationName(); }
            catch (IllegalArgumentException allowed) { /* some flips remain valid */ }
            checks++;
        }
    }

    // round9 + minSdk=21 threshold: direct child + Android namespace + framework resource ID.
    static void sdkScope() throws IOException {
        Axml a = new Axml(xml);
        int key = a.findString("minSdkVersion"), map = 8 + u32(xml, 12);
        int id = map + 8 + key * 4;
        check(u32(xml, id) == 0x0101020c, "framework id");
        int sdk = 8;
        while (sdk < xml.length && !(u16(xml, sdk) == TYPE_START_ELEMENT &&
                u32(xml, sdk + 20) == a.findString("uses-sdk"))) sdk += u32(xml, sdk + 4);
        check(sdk < xml.length, "sdk");
        int attr = sdk + 36;
        while (attr < sdk + u32(xml, sdk + 4) && u32(xml, attr + 4) != key) attr += 20;
        check(attr < sdk + u32(xml, sdk + 4), "minSdk attr");
        for (int i = 0; i < 32; i++) {
            int level = 2 + rng.nextInt(100);
            byte[] b = field(xml, attr + 16, level);
            check(new Axml(b).minSdk == level, "direct");
            check(new Axml(field(b, attr, -1)).minSdk == 1, "namespace");
            check(new Axml(field(b, id, 0x0101020d + i)).minSdk == 1, "id");
        }
        // Exhaustive minSdk boundary property across API 1..35: <21 rejected, >=21 accepted.
        for (int level = 1; level <= 35; level++) {
            byte[] b = field(xml, attr + 16, level);
            expect(manifestArchive(b, "classes.dex"), null, level < 21 ? ERR_MIN_SDK_TOO_LOW : OK);
        }
        for (int d : new int[]{1, 5, 1022, 1023, 1024}) {
            byte[] b = nested(sdk, d);
            if (d <= 1022) check(new Axml(b).minSdk == 1, "nested sdk");
            else reject(() -> new Axml(b), "depth");
        }
    }

    static byte[] archive(String... names) throws IOException {
        return manifestArchive(xml, names);
    }

    static byte[] manifestArchive(byte[] manifest, String... names) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(buf)) {
            out.putNextEntry(new ZipEntry(MANIFEST));
            out.write(manifest);
            for (String name : names) out.putNextEntry(new ZipEntry(name));
        }
        return buf.toByteArray();
    }

    static void expect(byte[] bytes, File lib, String code) throws IOException {
        Files.write(apk.toPath(), bytes);
        Patcher.Inspect r = Patcher.inspect(apk, lib);
        check(code.equals(r.code) && r.injectable == OK.equals(code)
                && message(code).equals(r.message) && advice(code).equals(r.advice), code + " got " + r.code);
        if (!r.injectable) {
            Patcher.PatchResult p = Patcher.patch(apk, output, apk, lib, null);
            check(!p.ok && p.outApk == null && !output.exists() && code.equals(p.code)
                    && r.message.equals(p.message) && r.advice.equals(p.advice), "patch " + code + " got " + p.code);
        }
    }

    // round9/11: only permutations of 1..N, unique safe paths.
    static void dexAndPaths() throws IOException {
        for (int i = 0; i < 20; i++) {
            List<String> names = new ArrayList<>();
            names.add("classes.dex");
            int n = 2 + rng.nextInt(10);
            for (int j = 2; j <= n; j++) names.add("classes" + j + ".dex");
            Collections.shuffle(names, rng);
            expect(archive(names.toArray(new String[0])), null, OK);
            names.remove("classes" + n + ".dex");
            for (String suffix : new String[]{"0", "1", "0" + n, "" + (n + 1), "2147483648" + n}) {
                names.add("classes" + suffix + ".dex");
                expect(archive(names.toArray(new String[0])), null, ERR_NOT_APK);
                names.remove(names.size() - 1);
            }
            for (String prefix : new String[]{"../", "a/../", "/", "C:/", "a\\"})
                expect(archive("classes.dex", prefix + i), null, ERR_NOT_APK);
            // ZipOutputStream rejects duplicates, so rename both local and central records.
            byte[] dup = archive("classes.dex", "classes2.dex", "classes3.dex", "asset" + i);
            byte[] name = "classes3.dex".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            int renamed = 0;
            for (int p = 0; p <= dup.length - name.length; p++) {
                if (dup[p] == 'c' && Arrays.equals(name, Arrays.copyOfRange(dup, p, p + name.length))) {
                    dup[p + 7] = '2';
                    renamed++;
                }
            }
            check(renamed == 2, "duplicate fixture");
            expect(dup, null, ERR_NOT_APK);
        }
    }

    // round9/11 + 2GiB/512MiB limits: exercise declared budgets without inflating large files.
    static void zipBudgets() throws IOException {
        byte[] base = archive("classes.dex", "a", "b", "c", "d", "e");
        int end = base.length - 22;
        int[] sizes = new int[7];
        int p = u32(base, end + 16);
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = p + 24;
            p += 46 + u16(base, p + 28) + u16(base, p + 30) + u16(base, p + 32);
        }
        for (int delta : new int[]{1, 17, 999}) {
            byte[] count = base.clone();
            put16(count, end + 10, 50000 + delta);
            expect(count, null, ERR_ZIP_LIMIT);
            expect(field(base, end + 12, (32 << 20) + delta), null, ERR_ZIP_LIMIT);
            int[] caps = {4, 64, 512};
            for (int i = 0; i < caps.length; i++)
                expect(field(base, sizes[i], (caps[i] << 20) + delta), null, ERR_ZIP_LIMIT);
            byte[] total = base.clone();
            for (int i = 2; i <= 5; i++) put32(total, sizes[i], 512 << 20);
            put32(total, sizes[5], (512 << 20) - xml.length);
            expect(total, null, OK);
            expect(field(total, sizes[6], delta), null, ERR_ZIP_LIMIT);

            BudgetOutput out = new BudgetOutput(new ByteArrayOutputStream());
            ZipEntry e = new ZipEntry("名");
            e.setExtra(new byte[delta + 4]);
            out.directory = (32L << 20) - 46 - 3 - e.getExtra().length;
            out.reserve(e);
            check(out.directory == (32L << 20), "UTF8 + extra");
            try { out.reserve(e); throw new AssertionError("directory"); }
            catch (LimitExceeded expected) { checks++; }
            out.position = MAX_OUTPUT - delta;
            out.write(new byte[delta]);
            try { out.write(0); throw new AssertionError("single"); }
            catch (LimitExceeded expected) { checks++; }
            try { out.write(new byte[delta]); throw new AssertionError("bulk"); }
            catch (LimitExceeded expected) { checks++; }
        }
    }

    static byte[] syntheticElf(int machine) {
        boolean wide = machine != 40 && machine != 3;
        int h = wide ? 64 : 52, stride = wide ? 56 : 32, ph = wide ? 32 : 28;
        byte[] elf = new byte[h + stride];
        put32(elf, 0, 0x464c457f);
        elf[4] = (byte)(wide ? 2 : 1);
        elf[5] = 1;
        put16(elf, 16, 3);
        put16(elf, 18, machine);
        put32(elf, ph, h);
        put16(elf, h - 12, h);
        put16(elf, h - 10, stride);
        put16(elf, h - 8, 1);
        return elf;
    }

    // round9/11/13 + 4-ABI/x86: each real ABI must be covered, and ELF headers must agree.
    static void abiCoverage(File workDir) throws IOException {
        String[] abis = {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"};
        int[] machines = {183, 40, 3, 62};
        File[] soFiles = new File[4];
        for (int i = 0; i < 4; i++) {
            boolean wide = machines[i] != 40 && machines[i] != 3;
            int h = wide ? 64 : 52, ph = wide ? 32 : 28;
            byte[] elf = syntheticElf(machines[i]);
            soFiles[i] = new File(workDir, "lib-" + abis[i] + ".so");
            Files.write(soFiles[i].toPath(), elf);
            Files.write(so.toPath(), elf);
            String dir = "lib/" + abis[i] + "/", other = "lib/" + abis[(i + 1) % 4] + "/";
            check(library(elf).equals(dir + "libutil.so"), "ABI " + abis[i]);
            byte[] valid = archive("classes.dex", dir + "a.so", other);
            expect(valid, so, OK);
            expect(archive("classes.dex", dir + "a.so", other + "b.so"), so, ERR_ABI_MISMATCH);
            expect(archive("classes.dex", dir + "libutil.so"), so, ERR_LIB_COLLISION);
            for (int pos : new int[]{0, 4, 5, 16, 18, ph, h - 12, h - 10, h - 8, wide ? 36 : ph}) {
                byte[] bad = elf.clone();
                bad[pos] ^= 3;
                Files.write(so.toPath(), bad);
                expect(valid, so, ERR_NO_PAYLOAD);
            }
            for (int len = 0; len < elf.length; len++) {
                byte[] cut = Arrays.copyOf(elf, len);
                reject(() -> library(cut), "ELF truncation");
            }
        }
        // Multi-ABI subset coverage property across all 15 non-empty subsets of the 4 ABIs.
        List<File> allFour = Arrays.asList(soFiles);
        for (int mask = 1; mask < 16; mask++) {
            List<String> entries = new ArrayList<>();
            entries.add("classes.dex");
            List<File> matchingSos = new ArrayList<>();
            for (int bit = 0; bit < 4; bit++) {
                if ((mask & (1 << bit)) != 0) {
                    entries.add("lib/" + abis[bit] + "/libgame.so");
                    matchingSos.add(soFiles[bit]);
                }
            }
            Files.write(apk.toPath(), archive(entries.toArray(new String[0])));
            check(OK.equals(Patcher.inspect(apk, allFour).code), "full set covers mask " + mask);
            check(OK.equals(Patcher.inspect(apk, matchingSos).code), "exact set covers mask " + mask);
            if (matchingSos.size() > 1) {
                List<File> missingOne = matchingSos.subList(0, matchingSos.size() - 1);
                check(ERR_ABI_MISMATCH.equals(Patcher.inspect(apk, missingOne).code), "missing one fails mask " + mask);
            }
        }
    }

    // Helper: decode DEX string_id i to Java String via MUTF-8.
    private static String decodeDexString(byte[] dex, int strIdx) throws IOException {
        int strOff = u32(dex, 60);
        int p = u32(dex, strOff + 4 * strIdx);
        int shift = 0, utf16Len = 0;
        while (true) {
            int b = dex[p++] & 0xFF;
            utf16Len |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) break;
            shift += 7;
        }
        int end = p;
        while (dex[end] != 0) end++;
        int n = end - p;
        byte[] framed = new byte[n + 2];
        framed[0] = (byte)(n >>> 8);
        framed[1] = (byte)n;
        System.arraycopy(dex, p, framed, 2, n);
        String decoded = new DataInputStream(new ByteArrayInputStream(framed)).readUTF();
        check(decoded.length() == utf16Len, "utf16Len matches");
        return decoded;
    }

    private static void verifyDexChecksums(byte[] dex, String label) throws Exception {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        sha1.update(dex, 32, dex.length - 32);
        byte[] wantSig = sha1.digest();
        check(Arrays.equals(wantSig, Arrays.copyOfRange(dex, 12, 32)), label + " sha1");
        Adler32 adler = new Adler32();
        adler.update(dex, 12, dex.length - 12);
        check((int) adler.getValue() == u32(dex, 8), label + " adler32");
    }

    private static void verifyDynBootDex(String superClassName) throws Exception {
        byte[] dex = DynBootDex.build(superClassName);
        // Header invariants.
        check(dex.length >= 112 && (dex.length & 3) == 0, "dex size aligned");
        check(u32(dex, 0) == 0x0a786564 && u32(dex, 4) == 0x00353330, "dex035 magic");
        check(u32(dex, 32) == dex.length && u32(dex, 36) == 112 && u32(dex, 40) == 0x12345678, "header fields");
        int dataSize = u32(dex, 104), dataOff = u32(dex, 108);
        check((dataOff & 3) == 0 && dataOff + dataSize == dex.length, "data bounds");
        verifyDexChecksums(dex, "DynBoot(" + superClassName + ")");

        // string_ids strictly ascending.
        int strCount = u32(dex, 56);
        String[] strings = new String[strCount];
        for (int i = 0; i < strCount; i++) {
            strings[i] = decodeDexString(dex, i);
            if (i > 0) check(strings[i - 1].compareTo(strings[i]) < 0, "string_ids sorted");
        }

        // type_ids strictly ascending by string_idx.
        int typeCount = u32(dex, 64), typeOff = u32(dex, 68);
        int prevType = -1;
        for (int i = 0; i < typeCount; i++) {
            int sIdx = u32(dex, typeOff + 4 * i);
            check(sIdx > prevType && sIdx < strCount, "type_ids sorted");
            prevType = sIdx;
        }

        // proto_ids strictly ascending by (return_type_idx, param type_ids).
        int protoCount = u32(dex, 72), protoOff = u32(dex, 76);
        int prevRet = -1;
        int[] prevParams = null;
        for (int i = 0; i < protoCount; i++) {
            int off = protoOff + 12 * i;
            int ret = u32(dex, off + 4);
            int pOff = u32(dex, off + 8);
            int[] params;
            if (pOff == 0) {
                params = new int[0];
            } else {
                check((pOff & 3) == 0 && pOff >= dataOff && pOff < dex.length, "type_list aligned");
                int pLen = u32(dex, pOff);
                params = new int[pLen];
                for (int j = 0; j < pLen; j++) params[j] = u16(dex, pOff + 4 + 2 * j);
            }
            if (i > 0) {
                int cmp = Integer.compare(prevRet, ret);
                if (cmp == 0) {
                    int m = Math.min(prevParams.length, params.length);
                    for (int j = 0; j < m && cmp == 0; j++) cmp = Integer.compare(prevParams[j], params[j]);
                    if (cmp == 0) cmp = Integer.compare(prevParams.length, params.length);
                }
                check(cmp < 0, "proto_ids sorted");
            }
            prevRet = ret;
            prevParams = params;
        }

        // method_ids strictly ascending by (class_idx, name_idx, proto_idx).
        int methodCount = u32(dex, 88), methodOff = u32(dex, 92);
        int pCls = -1, pName = -1, pProto = -1;
        for (int i = 0; i < methodCount; i++) {
            int off = methodOff + 8 * i;
            int cls = u16(dex, off);
            int proto = u16(dex, off + 2);
            int name = u32(dex, off + 4);
            if (i > 0) {
                int cmp = Integer.compare(pCls, cls);
                if (cmp == 0) cmp = Integer.compare(pName, name);
                if (cmp == 0) cmp = Integer.compare(pProto, proto);
                check(cmp < 0, "method_ids sorted");
            }
            pCls = cls; pName = name; pProto = proto;
        }

        // map_list aligned and offsets strictly increasing.
        int mapOff = u32(dex, 52);
        check((mapOff & 3) == 0 && mapOff >= dataOff && mapOff < dex.length, "map_list aligned");
        int mapCount = u32(dex, mapOff);
        int prevMapOff = -1;
        for (int i = 0; i < mapCount; i++) {
            int itemOff = u32(dex, mapOff + 4 + i * 12 + 8);
            check(itemOff > prevMapOff, "map_list offsets increasing");
            prevMapOff = itemOff;
        }

        // Dex.find resolves DynBoot -> exact superclass descriptor.
        Dex found = Dex.find(dex, Patcher.DYN_BOOT);
        String wantParent = "L" + superClassName.replace('.', '/') + ";";
        check(found != null && found.flags == 0x01 && wantParent.equals(found.parent), "Dex.find DynBoot parent");
        check(!found.finalOnCreate && !found.finalAttachBase, "DynBoot methods not final");

        // Verify attachBaseContext and onCreate in class_data_item are both ACC_PUBLIC (0x0001).
        int classDataOff = u32(dex, u32(dex, 100) + 24);
        int[] cdPos = new int[]{classDataOff};
        check(Dex.readUleb128(dex, cdPos) == 0, "static_fields=0");
        check(Dex.readUleb128(dex, cdPos) == 0, "instance_fields=0");
        int directCnt = Dex.readUleb128(dex, cdPos);
        int virtualCnt = Dex.readUleb128(dex, cdPos);
        check(directCnt == 1 && virtualCnt == 2, "method counts");
        for (int i = 0; i < directCnt; i++) {
            Dex.readUleb128(dex, cdPos); Dex.readUleb128(dex, cdPos); Dex.readUleb128(dex, cdPos);
        }
        for (int i = 0; i < virtualCnt; i++) {
            Dex.readUleb128(dex, cdPos);
            int vFlags = Dex.readUleb128(dex, cdPos);
            Dex.readUleb128(dex, cdPos);
            check(vFlags == 0x0001, "DynBoot virtual method ACC_PUBLIC (0x0001), got 0x" + Integer.toHexString(vFlags));
        }
    }

    // Property test: DynBootDex across invalid names (incl. ignorable/DEX-illegal Unicode), boundary names, and 100 random class names.
    static void dynBootDexProperties() throws Exception {
        for (String bad : new String[]{
                null, "", " ", "NoDot", ".a.B", "a.B.", "a..B", "a/b.C", "a;b.C", "a b.C",
                "1.App", "a.1App", "a.b-c", "com.ce2apk.Boot", "com.ce2apk.DynBoot", "a.\0b",
                "com.example.App\u200C", "com.example.App\u200D", "com.example.App\u200E",
                "com.example.App\u202E", "com.example.\u2000App", "com.example.App\u2028",
                "com.example.App\uFFF0", "com.example.App\uFEFF"
        }) {
            check(!DynBootDex.isValidSuperClassName(bad), "isValidSuperClassName rejects " + bad);
            reject(() -> {
                try { DynBootDex.build(bad); }
                catch (IOException e) { throw new AssertionError(e); }
            }, "invalid superclass " + bad);
        }

        // Verify Patcher.inspect rejects ignorable/illegal Unicode Application names with ERR_AXML_MALFORMED.
        for (String badApp : new String[]{
                "com.example.App\u200C", "com.example.App\u200D", "com.example.App\u200E",
                "com.example.App\u202E", "com.example.App\uFEFF", "com.ce2apk.Boot", "com.ce2apk.DynBoot"
        }) {
            Axml edit = new Axml(xml);
            edit.setApplicationName(badApp);
            expect(manifestArchive(edit.toBytes(), "classes.dex"), null, ERR_AXML_MALFORMED);
        }

        String[] boundaryNames = {
                "a.B", "a.a", "z.Z",
                "a.b.c.d.e.f.g.h.DeepApp",
                "com.example.Outer$Inner",
                "com.example.Outer$1$_Inner$Deep",
                "aa.App",
                "android.app.Application",
                "android.app.App2",
                "android.app.ZApp",
                "android.content.ContextWrapper",
                "android.zzz.App",
                "com.ce2apk.Boos",
                "com.ce2apk.Boou",
                "com.ce2apk.DynBoos",
                "com.ce2apk.DynBoou",
                "zzz.zzz.ZzzApp"
        };
        for (String name : boundaryNames) verifyDynBootDex(name);

        String startChars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_$";
        String partChars = startChars + "0123456789";
        for (int i = 0; i < 100; i++) {
            int depth = 2 + rng.nextInt(5);
            StringBuilder sb = new StringBuilder();
            for (int d = 0; d < depth; d++) {
                if (d > 0) sb.append('.');
                int len = 1 + rng.nextInt(10);
                sb.append(startChars.charAt(rng.nextInt(startChars.length())));
                for (int k = 1; k < len; k++) {
                    sb.append(partChars.charAt(rng.nextInt(partChars.length())));
                }
            }
            String candidate = sb.toString();
            if (Patcher.BOOT.equals(candidate) || Patcher.DYN_BOOT.equals(candidate)) continue;
            verifyDynBootDex(candidate);
        }
    }

    // Helper: synthesize a minimal valid DEX v035 defining `className extends superClassName`
    // with configurable class flags and optional virtual onCreate()V / attachBaseContext(Context)V flags.
    private static byte[] synthAppDex(String className, String superClassName,
                                      int classFlags, Integer onCreateFlags, Integer attachFlags) throws Exception {
        String clsDesc = "L" + className.replace('.', '/') + ";";
        String supDesc = "L" + superClassName.replace('.', '/') + ";";
        String ctxDesc = "Landroid/content/Context;";
        TreeSet<String> sSet = new TreeSet<>(Arrays.asList(clsDesc, supDesc, "V"));
        if (onCreateFlags != null) sSet.add("onCreate");
        if (attachFlags != null) { sSet.add(ctxDesc); sSet.add("VL"); sSet.add("attachBaseContext"); }
        List<String> strs = new ArrayList<>(sSet);
        Map<String, Integer> sIdx = new HashMap<>();
        for (int i = 0; i < strs.size(); i++) sIdx.put(strs.get(i), i);

        TreeSet<Integer> tSet = new TreeSet<>();
        tSet.add(sIdx.get(clsDesc)); tSet.add(sIdx.get(supDesc)); tSet.add(sIdx.get("V"));
        if (attachFlags != null) tSet.add(sIdx.get(ctxDesc));
        List<Integer> tStrs = new ArrayList<>(tSet);
        Map<String, Integer> tIdx = new HashMap<>();
        for (int i = 0; i < tStrs.size(); i++) tIdx.put(strs.get(tStrs.get(i)), i);

        List<int[]> protos = new ArrayList<>(); // {shortyIdx, retTypeIdx, paramTypeIdx (-1 if none), key}
        if (onCreateFlags != null) protos.add(new int[]{sIdx.get("V"), tIdx.get("V"), -1, 0});
        if (attachFlags != null) protos.add(new int[]{sIdx.get("VL"), tIdx.get("V"), tIdx.get(ctxDesc), 1});
        protos.sort((a, b) -> {
            int c = Integer.compare(a[1], b[1]);
            if (c != 0) return c;
            return Integer.compare(a[2], b[2]);
        });
        int pOnCreate = -1, pAttach = -1;
        for (int i = 0; i < protos.size(); i++) {
            if (protos.get(i)[3] == 0) pOnCreate = i;
            if (protos.get(i)[3] == 1) pAttach = i;
        }

        List<int[]> methods = new ArrayList<>(); // {clsIdx, protoIdx, nameIdx, flags}
        if (onCreateFlags != null) methods.add(new int[]{tIdx.get(clsDesc), pOnCreate, sIdx.get("onCreate"), onCreateFlags});
        if (attachFlags != null) methods.add(new int[]{tIdx.get(clsDesc), pAttach, sIdx.get("attachBaseContext"), attachFlags});
        methods.sort((a, b) -> {
            int c = Integer.compare(a[0], b[0]);
            if (c != 0) return c;
            c = Integer.compare(a[2], b[2]);
            return c != 0 ? c : Integer.compare(a[1], b[1]);
        });

        int strIdsOff = 112;
        int typeIdsOff = strIdsOff + 4 * strs.size();
        int protoIdsOff = typeIdsOff + 4 * tStrs.size();
        int methodIdsOff = protoIdsOff + 12 * protos.size();
        int classDefsOff = methodIdsOff + 8 * methods.size();
        int dataOff = classDefsOff + 32;

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int typeListOff = 0;
        if (attachFlags != null) {
            typeListOff = dataOff + data.size();
            data.write(1); data.write(0); data.write(0); data.write(0);
            int ct = tIdx.get(ctxDesc);
            data.write(ct & 0xFF); data.write((ct >>> 8) & 0xFF);
        }
        int[] strOffs = new int[strs.size()];
        for (int i = 0; i < strs.size(); i++) {
            strOffs[i] = dataOff + data.size();
            String s = strs.get(i);
            int len = s.length();
            do { int b = len & 0x7F; len >>>= 7; if (len != 0) b |= 0x80; data.write(b); } while (len != 0);
            byte[] u8 = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            data.write(u8, 0, u8.length);
            data.write(0);
        }
        int classDataOff = 0;
        if (!methods.isEmpty()) {
            classDataOff = dataOff + data.size();
            data.write(0); data.write(0); data.write(0); data.write(methods.size());
            int prev = 0;
            for (int i = 0; i < methods.size(); i++) {
                int diff = i - prev;
                data.write(diff);
                int f = methods.get(i)[3];
                do { int b = f & 0x7F; f >>>= 7; if (f != 0) b |= 0x80; data.write(b); } while (f != 0);
                data.write(0); // code_off = 0 (abstract/stub)
                prev = i;
            }
        }
        while (((dataOff + data.size()) & 3) != 0) data.write(0);
        byte[] dataBytes = data.toByteArray();
        byte[] dex = new byte[dataOff + dataBytes.length];
        dex[0] = 'd'; dex[1] = 'e'; dex[2] = 'x'; dex[3] = '\n'; dex[4] = '0'; dex[5] = '3'; dex[6] = '5'; dex[7] = 0;
        put32(dex, 32, dex.length); put32(dex, 36, 112); put32(dex, 40, 0x12345678);
        put32(dex, 56, strs.size()); put32(dex, 60, strIdsOff);
        put32(dex, 64, tStrs.size()); put32(dex, 68, typeIdsOff);
        put32(dex, 72, protos.size()); put32(dex, 76, protos.isEmpty() ? 0 : protoIdsOff);
        put32(dex, 88, methods.size()); put32(dex, 92, methods.isEmpty() ? 0 : methodIdsOff);
        put32(dex, 96, 1); put32(dex, 100, classDefsOff);
        put32(dex, 104, dataBytes.length); put32(dex, 108, dataOff);
        for (int i = 0; i < strs.size(); i++) put32(dex, strIdsOff + 4 * i, strOffs[i]);
        for (int i = 0; i < tStrs.size(); i++) put32(dex, typeIdsOff + 4 * i, tStrs.get(i));
        for (int i = 0; i < protos.size(); i++) {
            int[] pr = protos.get(i);
            put32(dex, protoIdsOff + 12 * i, pr[0]);
            put32(dex, protoIdsOff + 12 * i + 4, pr[1]);
            put32(dex, protoIdsOff + 12 * i + 8, pr[2] < 0 ? 0 : typeListOff);
        }
        for (int i = 0; i < methods.size(); i++) {
            int[] m = methods.get(i);
            put16(dex, methodIdsOff + 8 * i, m[0]);
            put16(dex, methodIdsOff + 8 * i + 2, m[1]);
            put32(dex, methodIdsOff + 8 * i + 4, m[2]);
        }
        put32(dex, classDefsOff, tIdx.get(clsDesc));
        put32(dex, classDefsOff + 4, classFlags);
        put32(dex, classDefsOff + 8, tIdx.get(supDesc));
        put32(dex, classDefsOff + 24, classDataOff);
        System.arraycopy(dataBytes, 0, dex, dataOff, dataBytes.length);
        DynBootDex.updateChecksums(dex);
        return dex;
    }

    // Property test: Dex.definal clears class-level & method-level ACC_FINAL (including multi-byte ULEB128 flags
    // and cross-DEX ancestor chains), preserves all other bits & ULEB128 length, recomputes hashes, is idempotent.
    static void dexDefinalProperties(File workDir) throws Exception {
        // 1) Class-level random flag masks
        byte[] baseDex = DynBootDex.build("com.example.FinalBase");
        int classDefsOff = u32(baseDex, 100);
        int[] flagPool = {0x0001, 0x0002, 0x0004, 0x0008, 0x0020, 0x0400, 0x1000};
        for (int i = 0; i < 50; i++) {
            int otherBits = 0;
            for (int bit : flagPool) {
                if (rng.nextBoolean()) otherBits |= bit;
            }
            byte[] finalDex = baseDex.clone();
            put32(finalDex, classDefsOff + 4, otherBits | Dex.ACC_FINAL);
            DynBootDex.updateChecksums(finalDex);
            byte[] snapshot = finalDex.clone();

            byte[] cleared = Dex.definal(finalDex, Patcher.DYN_BOOT);
            check(Arrays.equals(finalDex, snapshot), "definal does not mutate input");
            check(cleared != null && cleared.length == finalDex.length, "definal produced copy");
            Dex info = Dex.find(cleared, Patcher.DYN_BOOT);
            check(info != null && info.flags == otherBits, "definal cleared only ACC_FINAL");
            verifyDexChecksums(cleared, "definal #" + i);
            check(Dex.definal(cleared, Patcher.DYN_BOOT) == null, "definal idempotent");
            check(Dex.definal(finalDex, "com.nonexistent.App") == null, "definal missing class");
        }

        // 2) Non-final class with final onCreate()V and/or final attachBaseContext(Context)V,
        //    including 1-byte, 2-byte (0x1000), and 3-byte (0x20000) ULEB128 access_flags!
        int[] extraMethodMasks = {0x0001, 0x0004, 0x0021, 0x1001, 0x1041, 0x20001, 0x21044};
        for (int mask : extraMethodMasks) {
            for (int mode = 1; mode <= 3; mode++) {
                Integer onCreateF = (mode & 1) != 0 ? (mask | Dex.ACC_FINAL) : mask;
                Integer attachF = (mode & 2) != 0 ? (mask | Dex.ACC_FINAL) : mask;
                byte[] dex = synthAppDex("com.prop.MethodFinalApp", "android.app.Application", 0x0001, onCreateF, attachF);
                Dex before = Dex.find(dex, "com.prop.MethodFinalApp");
                check(before != null && (before.flags & Dex.ACC_FINAL) == 0, "class itself non-final");
                check(before.finalOnCreate == ((mode & 1) != 0), "detect final onCreate mode=" + mode);
                check(before.finalAttachBase == ((mode & 2) != 0), "detect final attachBaseContext mode=" + mode);
                check(before.hasBlockingFinal(), "hasBlockingFinal true");

                byte[] snapshot = dex.clone();
                byte[] cleared = Dex.definal(dex, "com.prop.MethodFinalApp");
                check(Arrays.equals(dex, snapshot), "method definal does not mutate input");
                check(cleared != null && cleared.length == dex.length, "method definal preserves length");
                verifyDexChecksums(cleared, "method definal mask=0x" + Integer.toHexString(mask));
                Dex after = Dex.find(cleared, "com.prop.MethodFinalApp");
                check(after != null && !after.hasBlockingFinal(), "methods cleared");
                check(Dex.definal(cleared, "com.prop.MethodFinalApp") == null, "method definal idempotent");

                // Verify exact flag values (all other bits preserved) & unchanged ULEB128 byte length!
                int cdBefore = u32(dex, u32(dex, 100) + 24);
                int cdAfter = u32(cleared, u32(cleared, 100) + 24);
                int[] pB = new int[]{cdBefore}, pA = new int[]{cdAfter};
                for (int k = 0; k < 4; k++) { Dex.readUleb128(dex, pB); Dex.readUleb128(cleared, pA); }
                for (int m = 0; m < 2; m++) {
                    Dex.readUleb128(dex, pB); Dex.readUleb128(cleared, pA); // method_idx_diff
                    int offB = pB[0], offA = pA[0];
                    int valB = Dex.readUleb128(dex, pB), valA = Dex.readUleb128(cleared, pA);
                    check(pB[0] - offB == pA[0] - offA, "ULEB128 byte length identical");
                    check(valA == (valB & ~Dex.ACC_FINAL), "method other flag bits preserved");
                    Dex.readUleb128(dex, pB); Dex.readUleb128(cleared, pA); // code_off
                }
            }
        }

        // 3) Cross-DEX ancestor chain: classes.dex has BaseApp (non-final class, final onCreate & final attachBaseContext),
        //    classes2.dex has ChildApp extends BaseApp (non-final class, no overrides).
        //    Full Patcher.inspect + Patcher.patch + SelfCheck must detect and clear BaseApp in classes.dex!
        byte[] baseAppDex = synthAppDex("com.chain.BaseApp", "android.app.Application",
                0x0001, 0x0001 | Dex.ACC_FINAL, 0x0004 | Dex.ACC_FINAL);
        byte[] childAppDex = synthAppDex("com.chain.ChildApp", "com.chain.BaseApp", 0x0001, null, null);
        Axml chainXml = new Axml(xml);
        chainXml.setApplicationName("com.chain.ChildApp");
        File chainApk = new File(workDir, "chain.apk");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(chainApk))) {
            out.putNextEntry(new ZipEntry(MANIFEST)); out.write(chainXml.toBytes()); out.closeEntry();
            out.putNextEntry(new ZipEntry("classes.dex")); out.write(baseAppDex); out.closeEntry();
            out.putNextEntry(new ZipEntry("classes2.dex")); out.write(childAppDex); out.closeEntry();
        }
        Patcher.Inspect chainInspect = Patcher.inspect(chainApk);
        check(chainInspect.injectable && chainInspect.finalApplication, "ancestor chain final detected");

        File payloadDex = new File("tools/m0/build/payload.dex");
        File realSo = new File("payload/native/out/libscan-x86_64.so");
        if (payloadDex.isFile() && realSo.isFile()) {
            File chainOut = new File(workDir, "chain-out.apk");
            Patcher.PatchResult res = Patcher.patch(chainApk, chainOut, payloadDex, realSo, null);
            check(res.ok, "ancestor chain patch ok: " + res.code);
            try (ZipFile z = new ZipFile(chainOut)) {
                Dex afterBase = Dex.find(read(z, z.getEntry("classes.dex")), "com.chain.BaseApp");
                check(afterBase != null && !afterBase.hasBlockingFinal(), "ancestor final methods cleared in output");
                Dex dyn = Dex.find(read(z, z.getEntry("classes4.dex")), Patcher.DYN_BOOT);
                check(dyn != null && "Lcom/chain/ChildApp;".equals(dyn.parent), "DynBoot extends ChildApp");
            }
        }

        // 4) Cyclic superclass chain across two DEXes must terminate cleanly without hanging.
        byte[] cycA = synthAppDex("com.cyc.A", "com.cyc.B", 0x0001, null, null);
        byte[] cycB = synthAppDex("com.cyc.B", "com.cyc.A", 0x0001, null, null);
        Axml cycXml = new Axml(xml);
        cycXml.setApplicationName("com.cyc.A");
        File cycApk = new File(workDir, "cycle.apk");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(cycApk))) {
            out.putNextEntry(new ZipEntry(MANIFEST)); out.write(cycXml.toBytes()); out.closeEntry();
            out.putNextEntry(new ZipEntry("classes.dex")); out.write(cycA); out.closeEntry();
            out.putNextEntry(new ZipEntry("classes2.dex")); out.write(cycB); out.closeEntry();
        }
        Patcher.Inspect cycInspect = Patcher.inspect(cycApk);
        check(cycInspect.injectable && !cycInspect.finalApplication, "cyclic chain terminates safely");
    }

    // M6: all declared errors have guidance; aliases must preserve input bytes.
    static void contracts() throws Exception {
        for (java.lang.reflect.Field f : PatcherErrors.class.getFields()) {
            String code = (String) f.get(null);
            check(code.equals(f.getName()) && !message(code).trim().isEmpty()
                    && !advice(code).trim().isEmpty(), code);
        }
        byte[] bytes = archive("classes.dex");
        Files.write(apk.toPath(), bytes);
        for (File dest : new File[]{apk, new File(apk.getParentFile(), "./" + apk.getName())}) {
            Patcher.PatchResult p = Patcher.patch(apk, dest, null, (File) null, null);
            check(ERR_IO.equals(p.code) && Arrays.equals(bytes, Files.readAllBytes(apk.toPath())), "alias");
        }
        check(ERR_IO.equals(Patcher.inspect(output).code), "missing input");
        check(ERR_NO_PAYLOAD.equals(Patcher.patch(apk, output, null, (File) null, null).code), "missing payload");
    }

    // round13: summary shows the first hit per kind, up to three kinds.
    static void scan() {
        String[] words = {"signature", "FRIDA", "su", "sourceDir", "isDebuggerConnected"};
        for (int i = 0; i < 300; i++) {
            byte[] b = new byte[i < 64 ? i : rng.nextInt(4097)];
            rng.nextBytes(b);
            for (int j = 0; j < i % 12; j++) {
                byte[] word = words[rng.nextInt(words.length)].getBytes(java.nio.charset.StandardCharsets.US_ASCII);
                if (word.length <= b.length)
                    System.arraycopy(word, 0, b, rng.nextInt(b.length - word.length + 1), word.length);
            }
            TamperScan.Hit[] hits = TamperScan.scan(b);
            String summary = TamperScan.summary(hits);
            Set<String> kinds = new HashSet<>();
            int prev = Integer.MAX_VALUE;
            for (TamperScan.Hit hit : hits) {
                check(hit.count > 0 && hit.count <= prev && !hit.keyword.isEmpty() && !hit.kind.isEmpty(), "hit");
                prev = hit.count;
                if (kinds.add(hit.kind) && kinds.size() <= 3)
                    check(summary.contains("(" + hit.keyword + "×" + hit.count + ")"), "summary");
            }
            check((summary.isEmpty() ? 0 : summary.split(" · ").length) == Math.min(3, kinds.size()), "kinds");
        }
    }

    // v0.8.1: update ordering must stay consistent across parsing and comparisons.
    static void versions() {
        String[] tails = {"", "-alpha", "-beta.2", "+build", "-rc1"};
        for (int i = 0; i < 100; i++) {
            StringJoiner json = new StringJoiner(",", "{\"releases\":[", "]}");
            List<String> vs = new ArrayList<>();
            for (int j = 0; j < 30; j++) {
                String v = rng.nextInt(3) + "." + rng.nextInt(12) + "." + rng.nextInt(4)
                        + tails[rng.nextInt(tails.length)];
                vs.add(v);
                json.add("{\"version\":\"" + v + "\"}");
            }
            List<VersionHistory.Release> sorted = VersionHistory.parse(json.toString()).releases;
            check(sorted.size() == vs.size(), "release count");
            for (int j = 0; j < vs.size(); j++) {
                String a = vs.get(j), b = vs.get((j+1)%vs.size()), c = vs.get((j+2)%vs.size());
                int ab = compareVersions(a,b);
                check(Integer.signum(ab) == -Integer.signum(compareVersions(b,a)), "antisymmetry");
                if (ab >= 0 && compareVersions(b,c) >= 0) check(compareVersions(a,c) >= 0, "transitivity");
                if (j > 0) check(compareVersions(sorted.get(j-1).version, sorted.get(j).version) >= 0, "parse order");
            }
        }
    }

    public static void main(String[] args) throws Exception {
        File workDir = new File(args[0]);
        apk = new File(workDir, "in.apk");
        so = new File(workDir, "test.so");
        output = new File(workDir, "out.apk");
        try (ZipFile z = new ZipFile("tools/m0/fixtures/hello.apk")) {
            xml = read(z, z.getEntry(MANIFEST));
        }
        axmlBounds();
        sdkScope();
        dexAndPaths();
        zipBudgets();
        abiCoverage(workDir);
        dynBootDexProperties();
        dexDefinalProperties(workDir);
        contracts();
        scan();
        versions();
        System.out.println("PatcherProperty seed=20261230: " + checks + " 通过 / 0 失败");
    }
}
