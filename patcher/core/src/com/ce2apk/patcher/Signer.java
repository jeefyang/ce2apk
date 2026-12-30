package com.ce2apk.patcher;

import java.io.*;
import java.util.*;

final class Signer {
    static void sign(File input, File output) throws IOException {
        run("sign", "--ks", System.getProperty("ce2apk.keystore", "tools/m0/ce2apk.jks"),
            "--ks-key-alias", "ce2apk", "--ks-pass", "pass:android", "--key-pass", "pass:android",
            "--v1-signing-enabled", "true", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
            "--v4-signing-enabled", "false", "--out", output.getAbsolutePath(), input.getAbsolutePath());
    }

    static void verify(File apk) throws IOException {
        run("verify", apk.getAbsolutePath());
    }

    private static void run(String... args) throws IOException {
        String jar = System.getProperty("ce2apk.apksigner",
            System.getenv("ANDROID_HOME") + "/build-tools/35.0.1/lib/apksigner.jar");
        List<String> cmd = new ArrayList<>(Arrays.asList(System.getProperty("java.home") + "/bin/java", "-jar", jar));
        Collections.addAll(cmd, args);
        Process child = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try (InputStream in = child.getInputStream()) {
            byte[] log = ApkZip.read(in);
            if (child.waitFor() != 0) throw new IOException(new String(log));
        } catch (InterruptedException e) {
            child.destroy();
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
    }
}
