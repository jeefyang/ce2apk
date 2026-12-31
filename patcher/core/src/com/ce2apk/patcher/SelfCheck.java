package com.ce2apk.patcher;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import static com.ce2apk.patcher.ApkZip.*;

final class SelfCheck {
    static void verify(File apk, Map<String, byte[]> libs, String targetBoot,
                       String expectedParent, String[] originalAbis,
                       String originalAppName, int minSdk) throws IOException {
        if (apk.length() > MAX_OUTPUT) throw new LimitExceeded();
        if (libs == null || libs.isEmpty()) throw new IOException("no libraries");
        try (ZipFile zip = openChecked(apk)) {
            preflight(zip);
            for (Map.Entry<String, byte[]> libEntry : libs.entrySet()) {
                if (!library(libEntry.getValue()).equals(libEntry.getKey())) throw new IOException("ABI");
            }
            if (!supportsLibraries(originalAbis, libs)) throw new IOException("ABI coverage");
            if (originalAbis.length > 0 && libs.size() != originalAbis.length) throw new IOException("extra ABI");

            Axml xml = new Axml(read(zip, zip.getEntry(MANIFEST)));
            if (!targetBoot.equals(xml.getApplicationName())) throw new IOException("manifest");

            Set<String> names = new HashSet<>();
            List<ZipEntry> dexEntries = new ArrayList<>();
            int count = 0, max = 0, targetBoots = 0, baseBoots = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (!names.add(e.getName())) throw new IOException("duplicate entry");
                int n = number(e.getName());
                if (n < 0) continue;
                count++;
                max = Math.max(max, n);
                dexEntries.add(e);
                byte[] dexBytes = read(zip, e);

                Dex target = Dex.find(dexBytes, targetBoot);
                if (target != null) {
                    targetBoots++;
                    if (!expectedParent.equals(target.parent)) throw new IOException("wrong Boot superclass");
                }
                Dex base = Dex.find(dexBytes, Patcher.BOOT);
                if (base != null) {
                    baseBoots++;
                }
            }
            if (max != count || targetBoots != 1 || baseBoots != 1) throw new IOException("dex");

            if (!Patcher.isDefaultApp(originalAppName)) {
                Patcher.ChainAnalysis chain = Patcher.analyzeAppChain(zip, dexEntries, originalAppName);
                if (chain.hasFinal()) {
                    throw new IOException("original Application or ancestor chain still has final class/method");
                }
            }

            for (Map.Entry<String, byte[]> libEntry : libs.entrySet()) {
                String libPath = libEntry.getKey();
                ZipEntry entry = zip.getEntry(libPath);
                if (entry == null || entry.getMethod() != ZipEntry.STORED
                        || !Arrays.equals(libEntry.getValue(), read(zip, entry)))
                    throw new IOException(libPath);
            }
        }
        Signer.verify(apk, minSdk);
    }
}
