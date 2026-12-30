package com.ce2apk.patcher;

import java.io.*;
import java.nio.file.Files;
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

    // round9: direct child + Android namespace + framework resource ID.
    static void sdkScope() {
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

    // round9/11: exercise declared budgets without inflating large files.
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
            int[] caps = {4, 64, 128};
            for (int i = 0; i < caps.length; i++)
                expect(field(base, sizes[i], (caps[i] << 20) + delta), null, ERR_ZIP_LIMIT);
            byte[] total = base.clone();
            for (int i = 2; i <= 5; i++) put32(total, sizes[i], 128 << 20);
            put32(total, sizes[5], (128 << 20) - xml.length);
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
            out.position = (640L << 20) - delta;
            out.write(new byte[delta]);
            try { out.write(0); throw new AssertionError("single"); }
            catch (LimitExceeded expected) { checks++; }
            try { out.write(new byte[delta]); throw new AssertionError("bulk"); }
            catch (LimitExceeded expected) { checks++; }
        }
    }

    // round9/11/13: each real ABI must be covered, and ELF headers must agree.
    static void abiCoverage() throws IOException {
        String[] abis = {"arm64-v8a", "armeabi-v7a", "x86_64"};
        int[] machines = {183, 40, 62};
        for (int i = 0; i < 3; i++) {
            boolean wide = i != 1;
            int h = wide ? 64 : 52, stride = wide ? 56 : 32, ph = wide ? 32 : 28;
            byte[] elf = new byte[h + stride];
            put32(elf, 0, 0x464c457f);
            elf[4] = (byte)(wide ? 2 : 1);
            elf[5] = 1;
            put16(elf, 16, 3);
            put16(elf, 18, machines[i]);
            put32(elf, ph, h);
            put16(elf, h - 12, h);
            put16(elf, h - 10, stride);
            put16(elf, h - 8, 1);
            Files.write(so.toPath(), elf);
            String dir = "lib/" + abis[i] + "/", other = "lib/" + abis[(i+1)%3] + "/";
            check(library(elf).equals(dir + "libutil.so"), "ABI");
            byte[] valid = archive("classes.dex", dir + "a.so", other);
            expect(valid, so, OK);
            expect(archive("classes.dex", dir + "a.so", other + "b.so"), so, ERR_ABI_MISMATCH);
            expect(archive("classes.dex", dir + "libutil.so"), so, ERR_LIB_COLLISION);
            for (int pos : new int[]{0, 4, 5, 16, 18, ph, h-12, h-10, h-8, wide ? 36 : ph}) {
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
            Patcher.PatchResult p = Patcher.patch(apk, dest, null, null, null);
            check(ERR_IO.equals(p.code) && Arrays.equals(bytes, Files.readAllBytes(apk.toPath())), "alias");
        }
        check(ERR_IO.equals(Patcher.inspect(output).code), "missing input");
        check(ERR_NO_PAYLOAD.equals(Patcher.patch(apk, output, null, null, null).code), "missing payload");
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
        apk = new File(args[0], "in.apk");
        so = new File(args[0], "test.so");
        output = new File(args[0], "out.apk");
        try (ZipFile z = new ZipFile("tools/m0/fixtures/hello.apk")) {
            xml = read(z, z.getEntry(MANIFEST));
        }
        axmlBounds();
        sdkScope();
        dexAndPaths();
        zipBudgets();
        abiCoverage();
        contracts();
        scan();
        versions();
        System.out.println("PatcherProperty seed=20261230: " + checks + " 通过 / 0 失败");
    }
}
