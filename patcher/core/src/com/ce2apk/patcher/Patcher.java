package com.ce2apk.patcher;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import static com.ce2apk.patcher.ApkZip.*;
import static com.ce2apk.patcher.PatcherErrors.*;

/**
 * 手机端打包器核心流水线（M6 契约，纯 Java，不依赖 Android API —— 这样能在 PC 上用 Java 直接跑单测）。
 *
 * 步骤：体检 → 改 manifest(android:name) → 注入 dex + .so → 重写 ZIP → 对齐 → 签名 → 静态自检
 */
public final class Patcher {
    private Patcher() {}

    private static void replace(File signed, File output) throws IOException {
        if (signed.renameTo(output)) return;
        // Windows renameTo cannot overwrite an existing file. Keep it until publication succeeds.
        if (File.separatorChar != '\\' || !output.isFile()) throw new IOException("Cannot replace " + output);
        File backup = File.createTempFile("previous-", ".apk", signed.getParentFile());
        if (!backup.delete() || !output.renameTo(backup)) throw new IOException("Cannot back up " + output);
        if (!signed.renameTo(output)) {
            if (!backup.renameTo(output)) throw new IOException("Previous APK retained at " + backup);
            throw new IOException("Cannot replace " + output);
        }
        backup.delete();
    }

    /** 体检结果 */
    public static final class Inspect {
        public final boolean injectable;
        public final String code;        // PatcherErrors.*
        public final String message;
        public final String advice;
        public final String packageName; // 可能为 null
        public final String appName;     // android:name 全限定名；没有则 null
        public final int minSdk;
        public final String[] abis;      // 原包 lib/ 下的 ABI 目录名

        public Inspect(boolean injectable, String code, String message, String advice,
                       String packageName, String appName, int minSdk, String[] abis) {
            this.injectable = injectable; this.code = code; this.message = message; this.advice = advice;
            this.packageName = packageName; this.appName = appName; this.minSdk = minSdk; this.abis = abis;
        }
    }

    /** 进度回调（UI 线程之外调；step 从 1 开始，total 固定） */
    public interface Progress {
        void onStep(int step, int total, String label);
    }

    /** 打包结果 */
    public static final class PatchResult {
        public final boolean ok;
        public final String code;      // PatcherErrors.*
        public final String message;
        public final String advice;
        public final File outApk;

        public PatchResult(boolean ok, String code, String message, String advice, File outApk) {
            this.ok = ok; this.code = code; this.message = message; this.advice = advice; this.outApk = outApk;
        }
    }

    /** 体检：不改任何东西，只判断能不能打 + 收集信息 */
    public static Inspect inspect(File inApk) {
        return inspect(inApk, null);
    }

    public static Inspect inspect(File inApk, File payloadSo) {
        try (ZipFile zip = openChecked(inApk)) {
            return inspect(zip, payloadSo);
        } catch (LimitExceeded e) {
            return result(ERR_ZIP_LIMIT, null, null, new String[0]);
        } catch (ZipException e) {
            return result(ERR_NOT_APK, null, null, new String[0]);
        } catch (IOException e) {
            return result(ERR_IO, null, null, new String[0]);
        }
    }

    static final String BOOT = "com.ce2apk.Boot";

    private static Inspect result(String code, Axml xml, String app, String[] abis) {
        return new Inspect(OK.equals(code), code, message(code), advice(code),
                xml == null ? null : xml.getPackage(), app, xml == null ? 0 : xml.minSdk, abis);
    }

    private static Inspect inspect(ZipFile zip, File payloadSo) throws IOException {
        preflight(zip);
        ZipEntry man = zip.getEntry(MANIFEST);
        if (man == null) return result(ERR_NO_MANIFEST, null, null, new String[0]);
        Axml xml;
        String app;
        try {
            xml = new Axml(read(zip, man));
            app = xml.getApplicationName();
            if (xml.getAppNameState() == Axml.APP_NAME_UNREADABLE) throw new IllegalArgumentException();
            // Reserve precisely the strings the patch will append, including a missing name key.
            xml.setApplicationName(BOOT);
        } catch (Axml.Unsupported e) {
            return result(ERR_AXML_UNSUPPORTED, null, null, new String[0]);
        } catch (RuntimeException e) {
            return result(ERR_AXML_MALFORMED, null, null, new String[0]);
        }
        Set<String> dirs = new TreeSet<>();
        List<ZipEntry> dexes = new ArrayList<>();
        Set<Integer> numbers = new HashSet<>();
        int max = 0;
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String name = entry.getName();
            int slash = name.indexOf('/', 4);
            if (name.startsWith("lib/") && slash > 4 && slash == name.lastIndexOf('/')
                    && name.endsWith(".so") && name.length() > slash + 4)
                dirs.add(name.substring(4, slash));
            try {
                int n = number(name);
                if (n < 0) continue;
                if (!numbers.add(n)) return result(ERR_NOT_APK, xml, app, new String[0]);
                max = Math.max(max, n);
                dexes.add(entry);
            } catch (IllegalArgumentException invalid) {
                return result(ERR_NOT_APK, xml, app, new String[0]);
            }
        }
        String[] abis = dirs.toArray(new String[0]);
        if (dexes.isEmpty()) return result(xml.split ? ERR_SPLIT : ERR_NO_DEX, xml, app, abis);
        if (max != numbers.size()) return result(ERR_NOT_APK, xml, app, abis);
        if (payloadSo != null) {
            String lib;
            try {
                lib = library(read(payloadSo));
            } catch (LimitExceeded e) {
                throw e;
            } catch (IOException | RuntimeException invalid) {
                return result(ERR_NO_PAYLOAD, xml, app, abis);
            }
            String issue = libraryIssue(zip, abis, lib);
            if (issue != null) return result(issue, xml, app, abis);
        }
        if (app != null) {
            for (ZipEntry e : dexes) {
                try {
                    Dex def = Dex.find(read(zip, e), app);
                    if (def != null && (def.flags & 0x10) != 0) return result(ERR_FINAL_CLASS, xml, app, abis);
                } catch (LimitExceeded limit) {
                    throw limit;
                } catch (IOException | RuntimeException badDex) {
                    return result(ERR_NOT_APK, xml, app, abis);
                }
            }
        }
        return result(xml.split ? ERR_SPLIT : xml.minSdk < 24 ? ERR_MIN_SDK_TOO_LOW : OK, xml, app, abis);
    }

    private static String libraryIssue(ZipFile zip, String[] abis, String lib) {
        if (zip.getEntry(lib) != null) return ERR_LIB_COLLISION;
        return supportsLibrary(abis, lib) ? null : ERR_ABI_MISMATCH;
    }

    private static void step(Progress cb, int n, String label) {
        if (cb != null) cb.onStep(n, 7, label);
    }

    private static PatchResult failure(String code) {
        return new PatchResult(false, code, message(code), advice(code), null);
    }

    /**
     * 完整流水线：读 inApk → 注入 payloadDex / payloadSo → 写 outApk（自检通过才算成功）。
     * 失败时 outApk 不能留下半成品（删掉或不动）。
     */
    public static PatchResult patch(File inApk, File outApk, File payloadDex, File payloadSo, Progress cb) {
        File raw = null, signed = null;
        String code = ERR_IO;
        try {
            step(cb, 1, "体检");
            if (outApk.exists()) {
                for (File input : new File[]{inApk, payloadDex, payloadSo})
                    if (input != null && input.exists() && input.getCanonicalFile().equals(outApk.getCanonicalFile()))
                        return failure(ERR_IO);
            }
            code = ERR_NOT_APK;
            try (ZipFile zip = openChecked(inApk)) {
                Inspect info = inspect(zip, null);
                if (!info.injectable) return failure(info.code);
                code = ERR_AXML_MALFORMED;
                step(cb, 2, "修改 Application");
                Axml xml = new Axml(read(zip, zip.getEntry(MANIFEST)));
                xml.setApplicationName(BOOT);
                byte[] manifest = xml.toBytes();
                if (!BOOT.equals(new Axml(manifest).getApplicationName())) return failure(code);

                code = ERR_NO_PAYLOAD;
                step(cb, 3, "检查 dex 与原生库");
                byte[] dex = read(payloadDex);
                byte[] so = read(payloadSo);
                String lib = library(so);
                String issue = libraryIssue(zip, info.abis, lib);
                if (issue != null) return failure(issue);
                String parent = "L" + (info.appName == null ? "android.app.Application" : info.appName).replace('.', '/') + ";";
                Dex boot = Dex.find(dex, BOOT);
                if (boot == null || !parent.equals(boot.parent)) return failure(code);

                code = ERR_IO;
                File dir = outApk.getAbsoluteFile().getParentFile();
                if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Cannot create " + dir);
                raw = File.createTempFile("unsigned-", ".apk", dir);
                signed = File.createTempFile("signed-", ".apk", dir);
                code = ERR_ZIP_FAILED;
                step(cb, 4, "重写 ZIP 并对齐");
                rewrite(zip, raw, manifest, dex, lib, so);
                code = ERR_ALIGN_FAILED;
                step(cb, 5, "检查数据偏移");
                checkAlignment(raw, lib);
                code = ERR_SIGN_FAILED;
                step(cb, 6, "签名");
                Signer.sign(raw, signed);
                code = ERR_SELFCHECK_FAILED;
                step(cb, 7, "静态自检");
                checkAlignment(signed, lib);
                SelfCheck.verify(signed, lib, so, parent, info.abis);
            }
            code = ERR_IO;
            replace(signed, outApk);
            return new PatchResult(true, OK, message(OK), advice(OK), outApk);
        } catch (LimitExceeded e) {
            return failure(ERR_ZIP_LIMIT);
        } catch (Exception e) {
            if (Boolean.getBoolean("ce2apk.debug")) e.printStackTrace();
            return failure(code);
        } finally {
            if (raw != null) raw.delete();
            if (signed != null) signed.delete();
        }
    }
}
