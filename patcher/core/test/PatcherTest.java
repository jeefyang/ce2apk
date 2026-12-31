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

    static void variant(File source, File dest, boolean split, boolean preview, int sdkVal) throws IOException {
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
                    Axml.put32(xml, pos + 16, preview ? replacement : split ? -1 : sdkVal);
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

    static void makeFinalAppApk(File source, File dest, String appClassName) throws IOException {
        try (ZipFile zip = new ZipFile(source);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(dest))) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            boolean marked = false;
            String targetDesc = "L" + appClassName.replace('.', '/') + ";";
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                byte[] bytes = read(zip, e);
                if ("classes.dex".equals(e.getName())) {
                    int cnt = Axml.u32(bytes, 96);
                    int off = Axml.u32(bytes, 100);
                    for (int i = 0; i < cnt; i++, off += 32) {
                        int typeIdx = Axml.u32(bytes, off);
                        int strIdx = Axml.u32(bytes, Axml.u32(bytes, 68) + 4 * typeIdx);
                        int p = Axml.u32(bytes, Axml.u32(bytes, 60) + 4 * strIdx);
                        while (bytes[p++] < 0) {}
                        int end = p;
                        while (bytes[end] != 0) end++;
                        String desc = new String(bytes, p, end - p, "UTF-8");
                        if (targetDesc.equals(desc)) {
                            int flags = Axml.u32(bytes, off + 4);
                            Axml.put32(bytes, off + 4, flags | Dex.ACC_FINAL);
                            DynBootDex.updateChecksums(bytes);
                            marked = true;
                        }
                    }
                }
                ZipEntry copy = new ZipEntry(e.getName());
                out.putNextEntry(copy);
                out.write(bytes);
                out.closeEntry();
            }
            check(marked, "mark final " + appClassName);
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
        File precompiledCustomDex = new File(args[0], "classes.dex");
        File so = new File("payload/native/out/libscan-x86_64.so");
        List<File> allSos = Arrays.asList(
                new File("payload/native/out/libscan-arm64-v8a.so"),
                new File("payload/native/out/libscan-armeabi-v7a.so"),
                new File("payload/native/out/libscan-x86.so"),
                new File("payload/native/out/libscan-x86_64.so")
        );
        File temp = new File(args[0], "test.apk"), failed = new File(args[0], "failed.apk");
        regression(hello, temp, failed, dex, so);

        Patcher.Inspect h = Patcher.inspect(hello), c = Patcher.inspect(custom), f = Patcher.inspect(hermit);
        check(h.injectable, h.code);
        check(OK.equals(h.code), "hello");
        check(h.appName == null, "default");
        check(!h.finalApplication, "hello non-final");
        check(h.minSdk == 24, "sdk");
        check("com.ce2apk.hello".equals(h.packageName), "package");
        check(h.abis.length == 0, "abis");

        check(c.injectable, c.code);
        check("com.ce2apk.custom.MyApp".equals(c.appName), "relative");
        check(!c.finalApplication, "custom non-final");

        // final Application is now allowed and flagged with finalApplication=true.
        check(f.injectable, "hermit injectable");
        check(OK.equals(f.code), f.code);
        check(f.finalApplication, "hermit finalApplication");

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

        // minSdk boundary: 20 rejected, 21 accepted, preview rejected, split rejected.
        variant(hello, temp, false, true, 23);
        check(ERR_AXML_UNSUPPORTED.equals(Patcher.inspect(temp).code), "preview SDK");
        variant(hello, temp, false, false, 20);
        check(ERR_MIN_SDK_TOO_LOW.equals(Patcher.inspect(temp).code), "minSdk 20 rejected");
        variant(hello, temp, false, false, 21);
        check(OK.equals(Patcher.inspect(temp).code) && Patcher.inspect(temp).minSdk == 21, "minSdk 21 accepted");
        variant(hello, temp, true, false, 23);
        check(ERR_SPLIT.equals(Patcher.inspect(temp).code), "split");

        // Missing keystore -> ERR_SIGN_FAILED and cleanup.
        String old = System.setProperty("ce2apk.keystore", failed.getPath());
        try {
            check(ERR_SIGN_FAILED.equals(Patcher.patch(hello, failed, dex, so, null).code), "missing key");
            check(!failed.exists(), "sign failure cleanup");
        } finally {
            if (old == null) System.clearProperty("ce2apk.keystore");
            else System.setProperty("ce2apk.keystore", old);
        }

        // Wrong precompiled payload superclass (Boot extends MyApp used on hello.apk -> rejected).
        check(ERR_NO_PAYLOAD.equals(Patcher.patch(hello, failed, precompiledCustomDex, so, null).code), "wrong superclass");
        check(!failed.exists(), "cleanup");

        // Verify ELF ABI detection for all 4 ABIs (including x86).
        for (String abi : new String[]{"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}) {
            byte[] elf = Files.readAllBytes(Paths.get("payload/native/out/libscan-" + abi + ".so"));
            check(library(elf).equals("lib/" + abi + "/libutil.so"), abi);
        }

        // 1) Default Application (hello.apk) + legacy precompiled custom.apk.
        for (File input : new File[]{hello, custom}) {
            boolean dyn = input == custom;
            File output = new File(args[1], dyn ? "custom-out.apk" : "out.apk");
            List<Integer> steps = new ArrayList<>();
            Patcher.PatchResult r = Patcher.patch(input, output, dyn ? precompiledCustomDex : dex,
                so, (n, total, label) -> {
                    check(total == 7 && !label.isEmpty(), label);
                    steps.add(n);
                });
            check(r.ok, r.code);
            check(output.equals(r.outApk), "path");
            check(steps.equals(Arrays.asList(1,2,3,4,5,6,7)), "progress");
            Patcher.Inspect after = Patcher.inspect(output);
            check(Patcher.BOOT.equals(after.appName), "manifest Boot");
            check(!after.injectable, "reject double inject Boot");
            try (ZipFile zip = new ZipFile(output)) {
                check(zip.getEntry("classes.dex") != null, "original");
                Dex boot = Dex.find(read(zip, zip.getEntry("classes2.dex")), Patcher.BOOT);
                check(boot != null, "Boot class_def");
                check(boot.parent.equals(dyn ? "Lcom/ce2apk/custom/MyApp;" : "Landroid/app/Application;"), boot.parent);
                check(zip.getEntry("lib/x86_64/libutil.so").getMethod() == ZipEntry.STORED, "stored");
            }
        }

        // 2) Custom Application (custom.apk) with STATIC payload.dex (no javac/d8 -> auto DynBoot DEX!).
        File customDynOut = new File(args[1], "custom-dyn-out.apk");
        Patcher.PatchResult dynRes = Patcher.patch(custom, customDynOut, dex, so, null);
        check(dynRes.ok, "custom dynBoot: " + dynRes.code);
        Patcher.Inspect dynAfter = Patcher.inspect(customDynOut);
        check(Patcher.DYN_BOOT.equals(dynAfter.appName), "manifest DynBoot");
        check(!dynAfter.injectable, "reject double inject DynBoot");
        try (ZipFile zip = new ZipFile(customDynOut)) {
            check(zip.getEntry("classes.dex") != null, "dyn original dex");
            Dex boot = Dex.find(read(zip, zip.getEntry("classes2.dex")), Patcher.BOOT);
            check(boot != null && "Landroid/app/Application;".equals(boot.parent), "dyn Boot in classes2");
            Dex dynBoot = Dex.find(read(zip, zip.getEntry("classes3.dex")), Patcher.DYN_BOOT);
            check(dynBoot != null && "Lcom/ce2apk/custom/MyApp;".equals(dynBoot.parent), "dyn DynBoot in classes3");
        }

        // 3) Final custom Application (synthesized final MyApp APK) -> auto definal + DynBoot + sign!
        File finalCustomIn = new File(args[0], "final-custom.apk");
        makeFinalAppApk(custom, finalCustomIn, "com.ce2apk.custom.MyApp");
        Patcher.Inspect finInspect = Patcher.inspect(finalCustomIn);
        check(finInspect.injectable && finInspect.finalApplication, "final custom inspect");
        File finalOut = new File(args[1], "final-out.apk");
        Patcher.PatchResult finRes = Patcher.patch(finalCustomIn, finalOut, dex, so, null);
        check(finRes.ok, "final custom patch: " + finRes.code);
        try (ZipFile zip = new ZipFile(finalOut)) {
            Dex origApp = Dex.find(read(zip, zip.getEntry("classes.dex")), "com.ce2apk.custom.MyApp");
            check(origApp != null && (origApp.flags & Dex.ACC_FINAL) == 0, "MyApp definalized");
            Dex dynBoot = Dex.find(read(zip, zip.getEntry("classes3.dex")), Patcher.DYN_BOOT);
            check(dynBoot != null && "Lcom/ce2apk/custom/MyApp;".equals(dynBoot.parent), "final DynBoot parent");
        }

        // 4) Real production final Application APK (hermit-27.2.0.apk):
        //    verify class AND onCreate()V are final before patch, and BOTH cleared after patch!
        try (ZipFile z = new ZipFile(hermit)) {
            Dex beforeHermit = Dex.find(read(z, z.getEntry("classes.dex")), f.appName);
            check(beforeHermit != null && (beforeHermit.flags & Dex.ACC_FINAL) != 0, "hermit class final before");
            check(beforeHermit.finalOnCreate, "hermit onCreate()V final before");
        }
        File hermitOut = new File(args[1], "hermit-out.apk");
        Patcher.PatchResult hermitRes = Patcher.patch(hermit, hermitOut, dex, allSos, null, null);
        check(hermitRes.ok, "hermit patch: " + hermitRes.code);
        check(Patcher.DYN_BOOT.equals(Patcher.inspect(hermitOut).appName), "hermit DynBoot");
        try (ZipFile z = new ZipFile(hermitOut)) {
            Dex afterHermit = Dex.find(read(z, z.getEntry("classes.dex")), f.appName);
            check(afterHermit != null && (afterHermit.flags & Dex.ACC_FINAL) == 0, "hermit class definalized");
            check(!afterHermit.finalOnCreate && !afterHermit.finalAttachBase, "hermit methods definalized");
        }

        // 4b) Non-.so STORED entry alignment must use 4-byte alignment (extra <= 9 bytes), not 4096 bytes.
        File storedAssetIn = new File(args[0], "stored-asset.apk");
        try (ZipFile z = new ZipFile(hello);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(storedAssetIn))) {
            for (String key : new String[]{MANIFEST, "classes.dex"}) {
                out.putNextEntry(new ZipEntry(key));
                out.write(read(z, z.getEntry(key)));
                out.closeEntry();
            }
            byte[] resData = new byte[128];
            CRC32 crc = new CRC32();
            crc.update(resData);
            ZipEntry storedRes = new ZipEntry("resources.arsc");
            storedRes.setMethod(ZipEntry.STORED);
            storedRes.setSize(resData.length);
            storedRes.setCrc(crc.getValue());
            out.putNextEntry(storedRes);
            out.write(resData);
            out.closeEntry();
        }
        File storedAssetOut = new File(args[0], "stored-asset-out.apk");
        Patcher.PatchResult storedRes = Patcher.patch(storedAssetIn, storedAssetOut, dex, so, null);
        check(storedRes.ok, "stored non-so patch: " + storedRes.code);
        try (ZipFile z = new ZipFile(storedAssetOut)) {
            ZipEntry resEntry = z.getEntry("resources.arsc");
            check(resEntry != null && resEntry.getMethod() == ZipEntry.STORED, "resources.arsc still STORED");
            int extraLen = resEntry.getExtra() == null ? 0 : resEntry.getExtra().length;
            check(extraLen <= 9, "non-so STORED extra <= 9 bytes, got " + extraLen);
        }

        // 5) 4-ABI APK (including x86) -> inject all 4 libs, all STORED & 16 KiB aligned!
        File multiAbiIn = new File(args[0], "multiabi.apk");
        withExtra(hello, multiAbiIn,
                "lib/arm64-v8a/libgame.so", "lib/armeabi-v7a/libgame.so",
                "lib/x86/libgame.so", "lib/x86_64/libgame.so");
        Patcher.Inspect mInspect = Patcher.inspect(multiAbiIn, allSos);
        check(mInspect.injectable && mInspect.abis.length == 4, "4-ABI inspect");
        File multiAbiOut = new File(args[1], "multiabi-out.apk");
        Patcher.PatchResult multiRes = Patcher.patch(multiAbiIn, multiAbiOut, dex, allSos, null, null);
        check(multiRes.ok, "4-ABI patch: " + multiRes.code);
        try (ZipFile zip = new ZipFile(multiAbiOut)) {
            for (String abi : new String[]{"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}) {
                ZipEntry e = zip.getEntry("lib/" + abi + "/libutil.so");
                check(e != null && e.getMethod() == ZipEntry.STORED, "4-ABI stored " + abi);
            }
        }

        // 6) Selective ABI injection: 2-ABI APK given all 4 .so -> only injects the 2 matching ABIs!
        File twoAbiIn = new File(args[0], "twoabi.apk");
        withExtra(hello, twoAbiIn, "lib/arm64-v8a/libgame.so", "lib/armeabi-v7a/libgame.so");
        File twoAbiOut = new File(args[0], "twoabi-out.apk");
        Patcher.PatchResult twoRes = Patcher.patch(twoAbiIn, twoAbiOut, dex, allSos, null, null);
        check(twoRes.ok, "2-ABI selective patch: " + twoRes.code);
        try (ZipFile zip = new ZipFile(twoAbiOut)) {
            check(zip.getEntry("lib/arm64-v8a/libutil.so") != null, "selective arm64");
            check(zip.getEntry("lib/armeabi-v7a/libutil.so") != null, "selective armeabi-v7a");
            check(zip.getEntry("lib/x86/libutil.so") == null, "selective no x86");
            check(zip.getEntry("lib/x86_64/libutil.so") == null, "selective no x86_64");
        }

        System.out.println(count);
    }
}
