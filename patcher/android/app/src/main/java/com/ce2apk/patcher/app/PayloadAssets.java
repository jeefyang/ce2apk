package com.ce2apk.patcher.app;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves payload.dex, libscan-&lt;abi&gt;.so 与签名密钥 ce2apk.jks
 * from external override (/sdcard/Android/data/&lt;pkg&gt;/files/payload/) or APK assets/payload/.
 *
 * <p>一次解析会把所有可用的 ABI 原生库全部解出（4 ABI：arm64-v8a / armeabi-v7a / x86_64 / x86），
 * 外部覆盖目录里的同名文件优先级最高，便于现场调试时只替换单个产物。
 */
public final class PayloadAssets {
    public static final String ASSET_DIR = "payload";
    public static final String DEX_NAME = "payload.dex";
    public static final String KEYSTORE_NAME = "ce2apk.jks";
    public static final String[] KNOWN_ABIS = new String[]{"arm64-v8a", "armeabi-v7a", "x86_64", "x86"};

    private PayloadAssets() {}

    public static final class ResolvedPayload {
        public final boolean ready;
        public final File dexFile;
        /** 首选 ABI 对应的 libscan-*.so（沿用旧字段，等价于 soFiles 里的第一个）。 */
        public final File soFile;
        public final String abi;
        public final String source;
        public final String statusText;
        /** 全部可用 ABI 的 libscan-*.so（不可变列表，首选 ABI 排在最前）。 */
        public final List<File> soFiles;
        /** 提取出来的 ce2apk.jks（外部覆盖目录优先）；缺失时为 null。 */
        public final File keystoreFile;

        public ResolvedPayload(boolean ready, File dexFile, File soFile,
                               String abi, String source, String statusText) {
            this(ready, dexFile, soFile, abi, source, statusText, null, null);
        }

        public ResolvedPayload(boolean ready, File dexFile, File soFile,
                               String abi, String source, String statusText,
                               List<File> soFiles, File keystoreFile) {
            this.ready = ready;
            this.dexFile = dexFile;
            this.soFile = soFile;
            this.abi = abi;
            this.source = source;
            this.statusText = statusText;
            List<File> collected = new ArrayList<>();
            if (soFiles != null) {
                for (File f : soFiles) {
                    if (f != null) {
                        collected.add(f);
                    }
                }
            }
            if (collected.isEmpty() && soFile != null) {
                collected.add(soFile);
            }
            this.soFiles = Collections.unmodifiableList(collected);
            this.keystoreFile = keystoreFile;
        }

        /** 已就绪的 ABI 数量。 */
        public int abiCount() {
            return soFiles.size();
        }

        public boolean hasKeystore() {
            return keystoreFile != null && keystoreFile.isFile() && keystoreFile.length() > 0;
        }
    }

    public static ResolvedPayload resolve(Context context, String[] targetAbis) {
        String preferredAbi = pickPreferredAbi(targetAbis);
        String soName = "libscan-" + preferredAbi + ".so";

        // 1) /sdcard/Android/data/<pkg>/files/payload/ 允许现场覆盖任意单个产物（dex / so / jks）
        File extDir = context.getExternalFilesDir("payload");
        AssetManager assets = context.getAssets();

        // 2) 解包目录：filesDir/payload/
        File workDir = new File(context.getFilesDir(), "payload");
        if (!workDir.exists()) {
            workDir.mkdirs();
        }

        // --- payload.dex ---
        File extDex = extDir != null ? new File(extDir, DEX_NAME) : null;
        boolean dexFromExternal = isNonEmpty(extDex);
        File dexOut = dexFromExternal
                ? extDex
                : extractAssetIfPresent(assets, ASSET_DIR + "/" + DEX_NAME, new File(workDir, DEX_NAME));

        // --- ce2apk.jks（签名密钥，缺失不阻塞就绪判定，由上层决定是否降级） ---
        File keystoreFile = resolveKeystore(assets, extDir, workDir);

        // --- 全部可用的 libscan-<abi>.so ---
        Map<String, File> soByAbi = new LinkedHashMap<>();
        for (String abi : buildCandidateAbiOrder(targetAbis, preferredAbi)) {
            if (abi == null) {
                continue;
            }
            String cleanAbi = abi.trim();
            if (cleanAbi.isEmpty() || soByAbi.containsKey(cleanAbi)) {
                continue;
            }
            File so = resolveSo(assets, extDir, workDir, cleanAbi);
            if (isNonEmpty(so)) {
                soByAbi.put(cleanAbi, so);
            }
        }

        // 首选 ABI 排在 soFiles 最前（buildCandidateAbiOrder 已把 preferredAbi 提到首位）
        List<File> soFiles = new ArrayList<>(soByAbi.values());
        File soOut = null;
        String chosenAbi = preferredAbi;
        for (String abi : buildCandidateAbiOrder(targetAbis, preferredAbi)) {
            if (abi == null) {
                continue;
            }
            File candidate = soByAbi.get(abi.trim());
            if (isNonEmpty(candidate)) {
                soOut = candidate;
                chosenAbi = abi.trim();
                break;
            }
        }
        if (soOut == null && !soFiles.isEmpty()) {
            soOut = soFiles.get(0);
            for (Map.Entry<String, File> e : soByAbi.entrySet()) {
                if (e.getValue() == soOut) {
                    chosenAbi = e.getKey();
                    break;
                }
            }
        }

        if (isNonEmpty(dexOut) && isNonEmpty(soOut)) {
            boolean chosenSoFromExternal = extDir != null && extDir.equals(soOut.getParentFile());
            boolean external = dexFromExternal && chosenSoFromExternal;
            boolean hasKeystore = isNonEmpty(keystoreFile);
            String abiList = joinAbiNames(soByAbi.keySet());
            // ready 只看 dex + 至少一个 ABI so（体检/多 ABI 校验用得上）；
            // 签名密钥是打包阶段的硬需求，缺了就在 statusText 里说清楚，由上层报 ERR_SIGN_FAILED。
            String status = (hasKeystore ? "载荷就绪（" : "载荷就绪但缺签名密钥（")
                    + (external ? "外部覆盖" : "assets") + "）："
                    + dexOut.getName() + " + " + soFiles.size() + " ABI so"
                    + (abiList.isEmpty() ? "" : "（" + abiList + "）")
                    + (hasKeystore ? " + 签名密钥" : "");
            return new ResolvedPayload(
                    true,
                    dexOut,
                    soOut,
                    chosenAbi,
                    external ? "external" : "assets",
                    status,
                    soFiles,
                    hasKeystore ? keystoreFile : null
            );
        }

        List<String> missingItems = new ArrayList<>();
        if (!isNonEmpty(dexOut)) {
            missingItems.add("缺少 " + DEX_NAME);
        }
        if (!isNonEmpty(soOut)) {
            missingItems.add("缺少 " + soName);
        }
        if (!isNonEmpty(keystoreFile)) {
            missingItems.add("缺少 " + KEYSTORE_NAME);
        }
        StringBuilder missing = new StringBuilder("缺载荷：");
        for (int i = 0; i < missingItems.size(); i++) {
            if (i > 0) {
                missing.append("，");
            }
            missing.append(missingItems.get(i));
        }
        return new ResolvedPayload(
                false,
                dexOut,
                soOut,
                chosenAbi,
                "missing",
                missing.toString(),
                soFiles,
                isNonEmpty(keystoreFile) ? keystoreFile : null
        );
    }

    /** assets/payload/ce2apk.jks 或外部覆盖目录里的同名文件。 */
    private static File resolveKeystore(AssetManager assets, File extDir, File workDir) {
        if (extDir != null) {
            File ext = new File(extDir, KEYSTORE_NAME);
            if (isNonEmpty(ext)) {
                return ext;
            }
        }
        File extracted = extractAssetIfPresent(
                assets,
                ASSET_DIR + "/" + KEYSTORE_NAME,
                new File(workDir, KEYSTORE_NAME)
        );
        return isNonEmpty(extracted) ? extracted : null;
    }

    /** 单个 ABI 的原生库：外部覆盖目录优先，其次 assets/payload/。 */
    private static File resolveSo(AssetManager assets, File extDir, File workDir, String abi) {
        String name = "libscan-" + abi + ".so";
        if (extDir != null) {
            File ext = new File(extDir, name);
            if (isNonEmpty(ext)) {
                return ext;
            }
        }
        return extractAssetIfPresent(assets, ASSET_DIR + "/" + name, new File(workDir, name));
    }

    private static String joinAbiNames(Set<String> abis) {
        StringBuilder sb = new StringBuilder();
        for (String abi : abis) {
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(abi);
        }
        return sb.toString();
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
