package com.ce2apk.patcher;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import static com.ce2apk.patcher.ApkZip.*;

final class SelfCheck {
    static void verify(File apk, String lib, byte[] so, String parent, String[] originalAbis) throws IOException {
        if (apk.length() > MAX_OUTPUT) throw new LimitExceeded();
        try (ZipFile zip = openChecked(apk)) {
            preflight(zip);
            if (!library(so).equals(lib) || !supportsLibrary(originalAbis, lib)) throw new IOException("ABI");
            Axml xml = new Axml(read(zip, zip.getEntry(MANIFEST)));
            if (!Patcher.BOOT.equals(xml.getApplicationName())) throw new IOException("manifest");
            Set<String> names = new HashSet<>();
            int count = 0, max = 0, boots = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (!names.add(e.getName())) throw new IOException("duplicate entry");
                int n = number(e.getName());
                if (n < 0) continue;
                count++;
                max = Math.max(max, n);
                Dex boot = Dex.find(read(zip, e), Patcher.BOOT);
                if (boot != null) {
                    boots++;
                    if (!parent.equals(boot.parent)) throw new IOException("wrong Boot superclass");
                }
            }
            if (max != count || boots != 1) throw new IOException("dex");
            ZipEntry entry = zip.getEntry(lib);
            if (entry == null || entry.getMethod() != ZipEntry.STORED || !Arrays.equals(so, read(zip, entry)))
                throw new IOException(lib);
        }
        Signer.verify(apk);
    }
}
