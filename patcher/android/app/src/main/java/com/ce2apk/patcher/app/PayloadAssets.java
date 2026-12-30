package com.ce2apk.patcher.app;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Resolves payload.dex and libscan-&lt;abi&gt;.so from external override or APK assets/payload/.
 */
public final class PayloadAssets {
    public static final String ASSET_DIR = "payload";
    public static final String DEX_NAME = "payload.dex";
    public static final String[] KNOWN_ABIS = new String[]{"x86_64", "arm64-v8a", "armeabi-v7a"};

    private PayloadAssets() {}

    public static final class ResolvedPayload {
        public final boolean ready;
        public final File dexFile;
        public final File soFile;
        public final String abi;
        public final String source;
        public final String statusText;

        public ResolvedPayload(boolean ready, File dexFile, File soFile,
                               String abi, String source, String statusText) {
            this.ready = ready;
            this.dexFile = dexFile;
            this.soFile = soFile;
            this.abi = abi;
            this.source = source;
            this.statusText = statusText;
        }
    }

    public static ResolvedPayload resolve(Context context, String[] targetAbis) {
        String preferredAbi = pickPreferredAbi(targetAbis);
        String soName = "libscan-" + preferredAbi + ".so";

        // 1) Allow user override in /sdcard/Android/data/<pkg>/files/payload/
        File extDir = context.getExternalFilesDir("payload");
        if (extDir != null) {
            File extDex = new File(extDir, DEX_NAME);
            File extSo = findSoInDir(extDir, targetAbis, preferredAbi);
            if (isNonEmpty(extDex) && isNonEmpty(extSo)) {
                return new ResolvedPayload(
                        true,
                        extDex,
                        extSo,
                        extractAbiFromName(extSo.getName(), preferredAbi),
                        "external",
                        "载荷就绪（外部覆盖）：" + extDex.getName() + " + " + extSo.getName()
                );
            }
        }

        // 2) Extract from bundled assets/payload/ into filesDir/payload/
        File workDir = new File(context.getFilesDir(), "payload");
        if (!workDir.exists()) {
            workDir.mkdirs();
        }
        File dexOut = extractAssetIfPresent(context.getAssets(), ASSET_DIR + "/" + DEX_NAME, new File(workDir, DEX_NAME));
        File soOut = null;
        String chosenAbi = preferredAbi;

        Set<String> candidateAbis = buildCandidateAbiOrder(targetAbis, preferredAbi);
        for (String abi : candidateAbis) {
            String candidateName = "libscan-" + abi + ".so";
            File extracted = extractAssetIfPresent(
                    context.getAssets(),
                    ASSET_DIR + "/" + candidateName,
                    new File(workDir, candidateName)
            );
            if (isNonEmpty(extracted)) {
                soOut = extracted;
                chosenAbi = abi;
                break;
            }
        }

        if (isNonEmpty(dexOut) && isNonEmpty(soOut)) {
            return new ResolvedPayload(
                    true,
                    dexOut,
                    soOut,
                    chosenAbi,
                    "assets",
                    "载荷就绪（assets）：" + dexOut.getName() + " (" + (dexOut.length() / 1024) + " KB) + "
                            + soOut.getName() + " (" + (soOut.length() / 1024) + " KB)"
            );
        }

        StringBuilder missing = new StringBuilder("缺载荷：");
        if (!isNonEmpty(dexOut)) {
            missing.append("缺少 ").append(DEX_NAME);
        }
        if (!isNonEmpty(soOut)) {
            if (!isNonEmpty(dexOut)) missing.append("，");
            missing.append("缺少 ").append(soName);
        }
        return new ResolvedPayload(false, dexOut, soOut, chosenAbi, "missing", missing.toString());
    }

    private static Set<String> buildCandidateAbiOrder(String[] targetAbis, String preferredAbi) {
        Set<String> order = new LinkedHashSet<>();
        if (preferredAbi != null) {
            order.add(preferredAbi);
        }
        if (targetAbis != null) {
            order.addAll(Arrays.asList(targetAbis));
        }
        if (Build.SUPPORTED_ABIS != null) {
            order.addAll(Arrays.asList(Build.SUPPORTED_ABIS));
        }
        order.addAll(Arrays.asList(KNOWN_ABIS));
        return order;
    }

    private static String pickPreferredAbi(String[] targetAbis) {
        if (targetAbis != null && targetAbis.length > 0) {
            if (Build.SUPPORTED_ABIS != null) {
                for (String deviceAbi : Build.SUPPORTED_ABIS) {
                    for (String tAbi : targetAbis) {
                        if (deviceAbi.equals(tAbi)) {
                            return tAbi;
                        }
                    }
                }
            }
            for (String tAbi : targetAbis) {
                if (tAbi != null && !tAbi.trim().isEmpty()) {
                    return tAbi;
                }
            }
        }
        if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            return Build.SUPPORTED_ABIS[0];
        }
        return "x86_64";
    }

    private static File findSoInDir(File dir, String[] targetAbis, String preferredAbi) {
        for (String abi : buildCandidateAbiOrder(targetAbis, preferredAbi)) {
            File f = new File(dir, "libscan-" + abi + ".so");
            if (isNonEmpty(f)) {
                return f;
            }
        }
        return null;
    }

    private static String extractAbiFromName(String fileName, String fallback) {
        if (fileName != null && fileName.startsWith("libscan-") && fileName.endsWith(".so")) {
            return fileName.substring("libscan-".length(), fileName.length() - ".so".length());
        }
        return fallback;
    }

    private static File extractAssetIfPresent(AssetManager assets, String assetPath, File dst) {
        try (InputStream in = assets.open(assetPath)) {
            File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            if (dst.exists()) {
                dst.delete();
            }
            if (!tmp.renameTo(dst)) {
                return tmp;
            }
            return dst;
        } catch (IOException ignored) {
            return null;
        }
    }

    private static boolean isNonEmpty(File f) {
        return f != null && f.isFile() && f.length() > 0;
    }
}
