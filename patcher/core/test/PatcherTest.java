package com.ce2apk.patcher;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import static com.ce2apk.patcher.PatcherErrors.*;
import static com.ce2apk.patcher.ApkZip.*;

public class PatcherTest {
    static int count;
    static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        count++;
    }

    static File fixture(String name) {
        return new File("tools/m0/fixtures/" + name + ".apk");
    }

    static void sample(File dest, byte[] xml) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(dest))) {
            if (xml != null) {
                out.putNextEntry(new ZipEntry(MANIFEST));
                out.write(xml);
            }
        }
    }

    static void variant(File source, File dest, boolean split, boolean preview) throws IOException {
        try (ZipFile zip = new ZipFile(source);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(dest))) {
            byte[] xml = read(zip, zip.getEntry(MANIFEST));
            Axml axml = new Axml(xml);
            // Reuse hello's boolean allowBackup slot to model isSplitRequired.
            int key = axml.findString(split ? "allowBackup" : "minSdkVersion");
            int replacement = axml.addString("isSplitRequired");
            axml.setApplicationName("android.app.Application");
            xml = axml.toBytes();
            boolean changed = false;
            for (int off = 8; off < xml.length; off += Axml.u32(xml, off + 4)) {
                if (Axml.u16(xml, off) != Axml.TYPE_START_ELEMENT) continue;
                for (int i = 0; i < Axml.u16(xml, off + 28); i++) {
                    int pos = off + 36 + i * 20;
                    if (Axml.u32(xml, pos + 4) != key) continue;
                    if (split) Axml.put32(xml, pos + 4, replacement);
                    if (preview) xml[pos + 15] = 3;
                    Axml.put32(xml, pos + 16, preview ? replacement : split ? -1 : 23);
                    changed = true;
                }
            }
            check(changed, "variant");
            out.putNextEntry(new ZipEntry(MANIFEST));
            out.write(xml);
            out.putNextEntry(new ZipEntry("classes.dex"));
            out.write(read(zip, zip.getEntry("classes.dex")));
        }
    }

    static void withExtra(File source, File dest, String... names) throws IOException {
        try (ZipFile zip = new ZipFile(source);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(dest))) {
            for (String key : new String[]{MANIFEST, "classes.dex"}) {
                out.putNextEntry(new ZipEntry(key));
                out.write(read(zip, zip.getEntry(key)));
            }
            for (String name : names) {
                out.putNextEntry(new ZipEntry(name));
                if (!name.endsWith("/")) out.write(new byte[64]);
            }
        }
    }

    static void regression(File hello, File temp, File failed, File dex, File so) throws IOException {
        withExtra(hello, temp, "lib/arm64-v8a/", "lib/mock/data", "lib/mock/sub/test.so");
        check(Patcher.inspect(temp, so).abis.length == 0, "ignore non-library directories");
        withExtra(hello, temp, "lib/x86_64/a.so", "lib/arm64-v8a/b.so");
        check(ERR_ABI_MISMATCH.equals(Patcher.inspect(temp, so).code), "partial ABI coverage");
        check(ERR_ABI_MISMATCH.equals(Patcher.patch(temp, failed, dex, so, null).code), "reject partial patch");
        for (String path : new String[]{"../bad", "a/../b", "/root", "C:/file", "a\\..\\b"}) {
            withExtra(hello, temp, path);
            check(ERR_NOT_APK.equals(Patcher.inspect(temp).code), path);
        }
        withExtra(hello, temp, "data1", "data2");
        byte[] duplicate = Files.readAllBytes(temp.toPath());
        duplicate[duplicate.length - 23] = '1';
        Files.write(temp.toPath(), duplicate);
        check(ERR_NOT_APK.equals(Patcher.inspect(temp).code), "duplicate non-dex");
        Axml.put32(duplicate, duplicate.length - 10, 33 << 20);
        Files.write(temp.toPath(), duplicate);
        check(ERR_ZIP_LIMIT.equals(Patcher.inspect(temp).code), "central directory before ZipFile");
        BudgetOutput budget = new BudgetOutput(new ByteArrayOutputStream());
        budget.position = MAX_OUTPUT - 1;
        budget.write(0);
        try {
            budget.write(new byte[1]);
            throw new AssertionError("output cap");
        } catch (LimitExceeded expected) { count++; }
        ZipEntry padded = new ZipEntry("lib/x/test.so");
        padded.setExtra(new byte[16384]);
        try {
            for (int i = 0; i < 2048; i++) budget.reserve(padded);
            throw new AssertionError("alignment cap");
        } catch (LimitExceeded expected) { count++; }
        for (int field : new int[]{4, 16, 32, 36, 54, 56}) {
            byte[] bad = read(so);
            bad[field] = (byte) 0xff;
            if (field == 32) Axml.put32(bad, field, Integer.MAX_VALUE);
            if (field == 56) Axml.put16(bad, field, 0);
            try {
                library(bad);
                throw new AssertionError("ELF field " + field);
            } catch (IllegalArgumentException expected) { count++; }
        }
        withExtra(hello, temp, "lib/arm64-v8a/libother.so");
        check(ERR_ABI_MISMATCH.equals(Patcher.inspect(temp, so).code), "inspect ABI");
        check(ERR_ABI_MISMATCH.equals(Patcher.patch(temp, failed, dex, so, null).code), "patch ABI");
        withExtra(hello, temp, "lib/x86_64/libother.so");
        check(Patcher.inspect(temp, so).injectable, "compatible ABI");
        withExtra(hello, temp, "lib/x86_64/libutil.so");
        check(ERR_LIB_COLLISION.equals(Patcher.inspect(temp, so).code), "inspect collision");
        check(ERR_LIB_COLLISION.equals(Patcher.patch(temp, failed, dex, so, null).code), "patch collision");
        for (String name : new String[]{"classes01.dex", "classes3.dex", "classes2147483648.dex"}) {
            withExtra(hello, temp, name);
            check(ERR_NOT_APK.equals(Patcher.inspect(temp).code), name);
        }

        withExtra(hello, temp, "assets/test");
        byte[] apk = Files.readAllBytes(temp.toPath());
        int central = Axml.u32(apk, apk.length - 22 + 16);
        for (int i = 0; i < 2; i++)
            central += 46 + Axml.u16(apk, central + 28) + Axml.u16(apk, central + 30)
                    + Axml.u16(apk, central + 32);
        Axml.put32(apk, central + 24, Integer.MAX_VALUE);
        Files.write(temp.toPath(), apk);
        check(ERR_ZIP_LIMIT.equals(Patcher.inspect(temp).code), "oversized entry");
        Axml.put32(apk, central + 24, 1);
        Files.write(temp.toPath(), apk);
        check(ERR_ZIP_LIMIT.equals(Patcher.patch(temp, failed, dex, so, null).code), "actual size");
        check(!failed.exists() && temp.getParentFile().list((dir, name) ->
                name.startsWith("unsigned-") || name.startsWith("signed-")).length == 0, "limit cleanup");

        try (ZipFile zip = new ZipFile(hello)) {
            byte[] xml = read(zip, zip.getEntry(MANIFEST));
            int sdk = new Axml(xml).findString("minSdkVersion");
            byte[] fake = xml.clone();
            Axml.put32(fake, 8 + Axml.u32(xml, 12) + 8 + sdk * 4, 0);
            check(new Axml(fake).minSdk == 1, "ignore wrong SDK resource ID");
            for (int off = 8; off < xml.length; off += Axml.u32(xml, off + 4)) {
                if (Axml.u16(xml, off) != Axml.TYPE_START_ELEMENT) continue;
                for (int i = 0; i < Axml.u16(xml, off + 28); i++) {
                    int pos = off + 36 + i * 20;
                    if (Axml.u32(xml, pos + 4) != sdk) continue;
                    fake = xml.clone();
                    fake[pos + 15] = 1;
                    sample(temp, fake);
                    check(ERR_AXML_MALFORMED.equals(Patcher.inspect(temp).code), "SDK reference");
                }
            }
            for (int offset : new int[]{-1, Integer.MAX_VALUE, Axml.u32(xml, 12) - Axml.u32(xml, 28) - 1}) {
                fake = xml.clone();
                Axml.put32(fake, 36, offset);
                sample(temp, fake);
                check(ERR_AXML_MALFORMED.equals(Patcher.inspect(temp).code), "pool offset " + offset);
            }
            int data = 8 + Axml.u32(xml, 28) + Axml.u32(xml, 36);
            int end = (Axml.u32(xml, 24) & 256) != 0 ? data + 2 + xml[data + 1]
                    : data + 2 + 2 * Axml.u16(xml, data);
            xml[end] = 1;
            sample(temp, xml);
            check(ERR_AXML_MALFORMED.equals(Patcher.inspect(temp).code), "pool terminator");
        }
    }

    public static void main(String[] args) throws Exception {
        File hello = fixture("hello"), custom = fixture("custom"), hermit = fixture("hermit-27.2.0");
        File dex = new File("tools/m0/build/payload.dex");
        File so = new File("payload/native/out/libscan-x86_64.so");
        File temp = new File(args[0], "test.apk"), failed = new File(args[0], "failed.apk");
        regression(hello, temp, failed, dex, so);
        Patcher.Inspect h = Patcher.inspect(hello), c = Patcher.inspect(custom), f = Patcher.inspect(hermit);
        check(h.injectable, h.code);
        check(OK.equals(h.code), "hello");
        check(h.appName == null, "default");
        check(h.minSdk == 24, "sdk");
        check("com.ce2apk.hello".equals(h.packageName), "package");
        check(h.abis.length == 0, "abis");
        check(c.injectable, c.code);
        check("com.ce2apk.custom.MyApp".equals(c.appName), "relative");
        check(!f.injectable, "hermit");
        check(ERR_FINAL_CLASS.equals(f.code), f.code);
        check(ERR_NOT_APK.equals(Patcher.inspect(so).code), "nonzip");
        sample(temp, null);
        check(ERR_NO_MANIFEST.equals(Patcher.inspect(temp).code), "manifest");
        sample(temp, new byte[12]);
        check(ERR_AXML_MALFORMED.equals(Patcher.inspect(temp).code), "malformed");
        try (ZipFile zip = new ZipFile(hello)) {
            sample(temp, read(zip, zip.getEntry(MANIFEST)));
            check(ERR_NO_DEX.equals(Patcher.inspect(temp).code), "no dex");
            check(Dex.find(read(zip, zip.getEntry("classes.dex")), Patcher.BOOT) == null, "no Boot");
        }
        byte[] referencesOnly = Files.readAllBytes(dex.toPath());
        Axml.put32(referencesOnly, 96, 0);
        check(Dex.find(referencesOnly, Patcher.BOOT) == null, "descriptor without class_def");
        try (ZipFile zip = new ZipFile(hello)) {
            byte[] xml = read(zip, zip.getEntry(MANIFEST));
            int map = 8 + Axml.u32(xml, 12);
            int name = new Axml(xml).findString("name");
            Axml.put32(xml, map + 8 + 4 * name, 0);
            Axml.put32(xml, 24, Axml.u32(xml, 24) | 1);
            Axml edit = new Axml(xml);
            edit.setApplicationName("MyApp");
            byte[] expanded = edit.toBytes();
            check((Axml.u32(expanded, 24) & 1) == 0, "SORTED_FLAG");
            check("com.ce2apk.hello.MyApp".equals(new Axml(expanded).getApplicationName()), "extended resource map");
            // Fill the offset table with aliases of string zero, leaving one slot.
            // Both the missing name key and the new application value need space.
            int start = 8 + Axml.u32(xml, 28);
            int extra = 4 * (131071 - Axml.u32(xml, 16));
            byte[] full = new byte[xml.length + extra];
            System.arraycopy(xml, 0, full, 0, start);
            System.arraycopy(xml, start, full, start + extra, xml.length - start);
            Axml.put32(full, 4, full.length);
            Axml.put32(full, 12, Axml.u32(xml, 12) + extra);
            Axml.put32(full, 16, 131071);
            Axml.put32(full, 28, Axml.u32(xml, 28) + extra);
            sample(temp, full);
            check(ERR_AXML_UNSUPPORTED.equals(Patcher.inspect(temp).code), "pool reservation");
            Axml.put32(xml, 20, 1);
            sample(temp, xml);
            check(ERR_AXML_UNSUPPORTED.equals(Patcher.inspect(temp).code), "styles");
        }
        variant(hello, temp, false, true);
        check(ERR_AXML_UNSUPPORTED.equals(Patcher.inspect(temp).code), "preview SDK");
        variant(hello, temp, false, false);
        check(ERR_MIN_SDK_TOO_LOW.equals(Patcher.inspect(temp).code), "minSdk");
        variant(hello, temp, true, false);
        check(ERR_SPLIT.equals(Patcher.inspect(temp).code), "split");
        String old = System.setProperty("ce2apk.keystore", failed.getPath());
        try {
            check(ERR_SIGN_FAILED.equals(Patcher.patch(hello, failed, dex, so, null).code), "missing key");
            check(!failed.exists(), "sign failure cleanup");
        } finally {
            if (old == null) System.clearProperty("ce2apk.keystore");
            else System.setProperty("ce2apk.keystore", old);
        }
        check(ERR_FINAL_CLASS.equals(Patcher.patch(hermit, failed, dex, so, null).code), "reject final");
        check(ERR_NO_PAYLOAD.equals(Patcher.patch(custom, failed, dex, so, null).code), "wrong superclass");
        check(!failed.exists(), "cleanup");
        for (String abi : new String[]{"arm64-v8a", "armeabi-v7a", "x86_64"}) {
            byte[] elf = Files.readAllBytes(Paths.get("payload/native/out/libscan-" + abi + ".so"));
            check(library(elf).equals("lib/" + abi + "/libutil.so"), abi);
        }
        for (File input : new File[]{hello, custom}) {
            boolean dyn = input == custom;
            File output = new File(args[1], dyn ? "custom-out.apk" : "out.apk");
            List<Integer> steps = new ArrayList<>();
            Patcher.PatchResult r = Patcher.patch(input, output, dyn ? new File(args[0], "classes.dex") : dex,
                so, (n, total, label) -> {
                    check(total == 7 && !label.isEmpty(), label);
                    steps.add(n);
                });
            check(r.ok, r.code);
            check(output.equals(r.outApk), "path");
            check(steps.equals(Arrays.asList(1,2,3,4,5,6,7)), "progress");
            check(Patcher.BOOT.equals(Patcher.inspect(output).appName), "manifest Boot");
            try (ZipFile zip = new ZipFile(output)) {
                check(zip.getEntry("classes.dex") != null, "original");
                Dex boot = Dex.find(read(zip, zip.getEntry("classes2.dex")), Patcher.BOOT);
                check(boot != null, "Boot class_def");
                check(boot.parent.equals(dyn ? "Lcom/ce2apk/custom/MyApp;" : "Landroid/app/Application;"), boot.parent);
                check(zip.getEntry("lib/x86_64/libutil.so").getMethod() == ZipEntry.STORED, "stored");
            }
        }
        System.out.println(count);
    }
}
