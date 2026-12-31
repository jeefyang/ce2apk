package com.ce2apk.patcher;

import java.io.*;
import java.util.*;
import java.util.zip.*;
import static com.ce2apk.patcher.ApkZip.*;
import static com.ce2apk.patcher.PatcherErrors.*;

/**
 * 手机端打包器核心流水线（纯 Java，不依赖 javac/d8/外部进程 —— 手机与 PC 通用）。
 *
 * 步骤：体检 → 校验载荷与合成 DynBoot → 改 manifest(android:name) / 去 final → 重写 ZIP 并对齐 → 检查数据偏移 → 进程内签名 → 静态自检
 */
public final class Patcher {
    private Patcher() {}

    static final String BOOT = "com.ce2apk.Boot";
    static final String DYN_BOOT = "com.ce2apk.DynBoot";
    private static final String DEFAULT_APP = "android.app.Application";
    private static final String DEFAULT_APP_DESC = "Landroid/app/Application;";
    private static final int MAX_SUPERCLASS_DEPTH = 64;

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
        public final String code;             // PatcherErrors.*
        public final String message;
        public final String advice;
        public final String packageName;      // 可能为 null
        public final String appName;          // android:name 全限定名；没有则 null
        public final int minSdk;
        public final String[] abis;           // 原包 lib/ 下的 ABI 目录名
        public final boolean finalApplication;

        public Inspect(boolean injectable, String code, String message, String advice,
                       String packageName, String appName, int minSdk, String[] abis) {
            this(injectable, code, message, advice, packageName, appName, minSdk, abis, false);
        }

        public Inspect(boolean injectable, String code, String message, String advice,
                       String packageName, String appName, int minSdk, String[] abis,
                       boolean finalApplication) {
            this.injectable = injectable; this.code = code; this.message = message; this.advice = advice;
            this.packageName = packageName; this.appName = appName; this.minSdk = minSdk; this.abis = abis;
            this.finalApplication = finalApplication;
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

    static final class ChainAnalysis {
        final Set<String> chainClasses = new LinkedHashSet<>();
        final Set<String> finalDexNames = new LinkedHashSet<>();

        boolean hasFinal() {
            return !finalDexNames.isEmpty();
        }
    }

    private static final class InspectDetail {
        final Inspect inspect;
        final ChainAnalysis chain;

        InspectDetail(Inspect inspect, ChainAnalysis chain) {
            this.inspect = inspect;
            this.chain = chain;
        }
    }

    /** 体检：不改任何东西，只判断能不能打 + 收集信息 */
    public static Inspect inspect(File inApk) {
        return inspect(inApk, (Collection<File>) null);
    }

    public static Inspect inspect(File inApk, File payloadSo) {
        return inspect(inApk, payloadSo == null ? null : Collections.singletonList(payloadSo));
    }

    public static Inspect inspect(File inApk, Collection<File> payloadSos) {
        try (ZipFile zip = openChecked(inApk)) {
            return inspectDetailed(zip, payloadSos).inspect;
        } catch (LimitExceeded e) {
            return result(ERR_ZIP_LIMIT, null, null, new String[0], false);
        } catch (ZipException e) {
            return result(ERR_NOT_APK, null, null, new String[0], false);
        } catch (IOException e) {
            return result(ERR_IO, null, null, new String[0], false);
        }
    }

    private static Inspect result(String code, Axml xml, String app, String[] abis, boolean finalApp) {
        return new Inspect(OK.equals(code), code, message(code), advice(code),
                xml == null ? null : xml.getPackage(), app, xml == null ? 0 : xml.minSdk, abis, finalApp);
    }

    static boolean isDefaultApp(String app) {
        return app == null || DEFAULT_APP.equals(app);
    }

    /**
     * 沿 APK 内可解析的父类链检查自定义 Application 及其所有在 APK 内定义的祖先类（防循环，上限 64 层），
     * 检测类级 ACC_FINAL 以及 onCreate()V / attachBaseContext(Context)V 的方法级 ACC_FINAL。
     */
    static ChainAnalysis analyzeAppChain(ZipFile zip, List<ZipEntry> dexEntries, String appName)
            throws IOException {
        ChainAnalysis analysis = new ChainAnalysis();
        if (isDefaultApp(appName) || dexEntries.isEmpty()) return analysis;

        Set<String> visited = new HashSet<>();
        String cur = appName;
        boolean validatedAllDexes = false;

        while (cur != null && !DEFAULT_APP.equals(cur) && !"java.lang.Object".equals(cur)
                && visited.size() < MAX_SUPERCLASS_DEPTH && visited.add(cur)) {
            String nextParent = null;
            boolean found = false;
            for (ZipEntry e : dexEntries) {
                byte[] dexBytes = read(zip, e);
                if (!found) {
                    Dex def = Dex.find(dexBytes, cur);
                    if (def != null) {
                        found = true;
                        String localCur = cur;
                        Dex localDef = def;
                        while (true) {
                            analysis.chainClasses.add(localCur);
                            if (localDef.hasBlockingFinal()) analysis.finalDexNames.add(e.getName());
                            String parent = Dex.descriptorToClassName(localDef.parent);
                            if (parent == null || DEFAULT_APP.equals(parent) || "java.lang.Object".equals(parent)
                                    || visited.size() >= MAX_SUPERCLASS_DEPTH || !visited.add(parent)) {
                                nextParent = null;
                                break;
                            }
                            Dex parentDef = Dex.find(dexBytes, parent);
                            if (parentDef != null) {
                                localCur = parent;
                                localDef = parentDef;
                            } else {
                                visited.remove(parent);
                                nextParent = parent;
                                break;
                            }
                        }
                        if (validatedAllDexes) break;
                    }
                } else if (!validatedAllDexes) {
                    // 首轮校验剩余 DEX 头部与结构合法性
                    Dex.find(dexBytes, cur);
                }
            }
            validatedAllDexes = true;
            if (!found) break;
            cur = nextParent;
        }
        return analysis;
    }

    private static InspectDetail inspectDetailed(ZipFile zip, Collection<File> payloadSos) throws IOException {
        ChainAnalysis empty = new ChainAnalysis();
        preflight(zip);
        ZipEntry man = zip.getEntry(MANIFEST);
        if (man == null) return new InspectDetail(result(ERR_NO_MANIFEST, null, null, new String[0], false), empty);
        Axml xml;
        String app;
        try {
            xml = new Axml(read(zip, man));
            app = xml.getApplicationName();
            if (xml.getAppNameState() == Axml.APP_NAME_UNREADABLE) throw new IllegalArgumentException();
            // Reserve precisely the strings the patch will append, including a missing name key.
            xml.setApplicationName(isDefaultApp(app) ? BOOT : DYN_BOOT);
        } catch (Axml.Unsupported e) {
            return new InspectDetail(result(ERR_AXML_UNSUPPORTED, null, null, new String[0], false), empty);
        } catch (RuntimeException e) {
            return new InspectDetail(result(ERR_AXML_MALFORMED, null, null, new String[0], false), empty);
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
                if (!numbers.add(n)) return new InspectDetail(result(ERR_NOT_APK, xml, app, new String[0], false), empty);
                max = Math.max(max, n);
                dexes.add(entry);
            } catch (IllegalArgumentException invalid) {
                return new InspectDetail(result(ERR_NOT_APK, xml, app, new String[0], false), empty);
            }
        }
        String[] abis = dirs.toArray(new String[0]);
        if (dexes.isEmpty()) return new InspectDetail(result(xml.split ? ERR_SPLIT : ERR_NO_DEX, xml, app, abis, false), empty);
        if (max != numbers.size()) return new InspectDetail(result(ERR_NOT_APK, xml, app, abis, false), empty);
        // 拒绝重复注入（Boot/DynBoot）以及含非法字符的自定义 Application 类名
        if (!isDefaultApp(app) && !DynBootDex.isValidSuperClassName(app)) {
            return new InspectDetail(result(ERR_AXML_MALFORMED, xml, app, abis, false), empty);
        }
        if (payloadSos != null) {
            Map<String, byte[]> libs;
            try {
                libs = loadLibraries(payloadSos);
            } catch (LimitExceeded e) {
                throw e;
            } catch (IOException | RuntimeException invalid) {
                return new InspectDetail(result(ERR_NO_PAYLOAD, xml, app, abis, false), empty);
            }
            String issue = librariesIssue(zip, abis, libs);
            if (issue != null) return new InspectDetail(result(issue, xml, app, abis, false), empty);
        }
        ChainAnalysis chain;
        try {
            chain = analyzeAppChain(zip, dexes, app);
        } catch (LimitExceeded limit) {
            throw limit;
        } catch (IOException | RuntimeException badDex) {
            return new InspectDetail(result(ERR_NOT_APK, xml, app, abis, false), empty);
        }
        Inspect inspect = result(xml.split ? ERR_SPLIT : xml.minSdk < 21 ? ERR_MIN_SDK_TOO_LOW : OK,
                xml, app, abis, chain.hasFinal());
        return new InspectDetail(inspect, chain);
    }

    private static Map<String, byte[]> loadLibraries(Collection<File> payloadSos) throws IOException {
        if (payloadSos == null || payloadSos.isEmpty()) throw new IllegalArgumentException("empty payloadSos");
        Map<String, byte[]> libs = new TreeMap<>();
        for (File soFile : payloadSos) {
            if (soFile == null) throw new IllegalArgumentException("null payloadSo");
            byte[] bytes = read(soFile);
            String libPath = library(bytes);
            libs.put(libPath, bytes);
        }
        return libs;
    }

    private static String librariesIssue(ZipFile zip, String[] abis, Map<String, byte[]> allLibs) {
        if (allLibs.isEmpty()) return ERR_NO_PAYLOAD;
        if (abis.length == 0) {
            for (String lib : allLibs.keySet()) {
                if (zip.getEntry(lib) != null) return ERR_LIB_COLLISION;
            }
            return null;
        }
        for (String abi : abis) {
            String lib = "lib/" + abi + "/libutil.so";
            if (allLibs.containsKey(lib) && zip.getEntry(lib) != null) return ERR_LIB_COLLISION;
        }
        return supportsLibraries(abis, allLibs) ? null : ERR_ABI_MISMATCH;
    }

    private static Map<String, byte[]> selectLibraries(String[] abis, Map<String, byte[]> allLibs) {
        Map<String, byte[]> selected = new TreeMap<>();
        if (abis.length == 0) {
            selected.putAll(allLibs);
        } else {
            for (String abi : abis) {
                String lib = "lib/" + abi + "/libutil.so";
                selected.put(lib, allLibs.get(lib));
            }
        }
        return selected;
    }

    private static void step(Progress cb, int n, String label) {
        if (cb != null) cb.onStep(n, 7, label);
    }

    private static PatchResult failure(String code) {
        return new PatchResult(false, code, message(code), advice(code), null);
    }

    private static boolean aliasesOutput(File outCanonical, File input) throws IOException {
        return input != null && input.exists() && input.getCanonicalFile().equals(outCanonical);
    }

    /**
     * 兼容旧 5 参入口：单 .so + 默认 keystore。
     */
    public static PatchResult patch(File inApk, File outApk, File payloadDex, File payloadSo, Progress cb) {
        return patch(inApk, outApk, payloadDex,
                payloadSo == null ? null : Collections.singletonList(payloadSo), null, cb);
    }

    /**
     * 完整流水线：读 inApk → 校验载荷与动态合成 DynBoot → 改 manifest / 去 final → 重写 ZIP 并对齐 → 进程内签名 → 静态自检。
     * 失败时 outApk 不能留下半成品（删掉或不动）。
     */
    public static PatchResult patch(File inApk, File outApk, File payloadDex,
                                    Collection<File> payloadSos, File keystoreFile, Progress cb) {
        File raw = null, signed = null;
        String code = ERR_IO;
        try {
            step(cb, 1, "体检");
            if (outApk.exists()) {
                File outCanonical = outApk.getCanonicalFile();
                if (aliasesOutput(outCanonical, inApk)
                        || aliasesOutput(outCanonical, payloadDex)
                        || aliasesOutput(outCanonical, keystoreFile))
                    return failure(ERR_IO);
                if (payloadSos != null) {
                    for (File soFile : payloadSos) {
                        if (aliasesOutput(outCanonical, soFile)) return failure(ERR_IO);
                    }
                }
            }

            ZipFile opened;
            try {
                opened = openChecked(inApk);
            } catch (ZipException e) {
                return failure(ERR_NOT_APK);
            }

            try (ZipFile zip = opened) {
                code = ERR_NOT_APK;
                InspectDetail detail = inspectDetailed(zip, null);
                Inspect info = detail.inspect;
                if (!info.injectable) return failure(info.code);

                code = ERR_NO_PAYLOAD;
                step(cb, 2, "检查 dex 与原生库");
                if (payloadDex == null || payloadSos == null || payloadSos.isEmpty()) {
                    return failure(ERR_NO_PAYLOAD);
                }
                Map<String, byte[]> allLibs = loadLibraries(payloadSos);
                String issue = librariesIssue(zip, info.abis, allLibs);
                if (issue != null) return failure(issue);
                Map<String, byte[]> selectedLibs = selectLibraries(info.abis, allLibs);

                byte[] dex = read(payloadDex);
                Dex boot = Dex.find(dex, BOOT);
                if (boot == null) return failure(ERR_NO_PAYLOAD);

                String targetBoot;
                String expectedParent;
                List<byte[]> extraDexes = new ArrayList<>(2);
                if (isDefaultApp(info.appName)) {
                    expectedParent = DEFAULT_APP_DESC;
                    if (!expectedParent.equals(boot.parent)) return failure(ERR_NO_PAYLOAD);
                    targetBoot = BOOT;
                    extraDexes.add(dex);
                } else {
                    expectedParent = "L" + info.appName.replace('.', '/') + ";";
                    if (expectedParent.equals(boot.parent)) {
                        // 兼容外部预编的动态 payload.dex
                        targetBoot = BOOT;
                        extraDexes.add(dex);
                    } else if (DEFAULT_APP_DESC.equals(boot.parent)) {
                        // 标准手机端静态 payload.dex 路径：动态合成微型 DynBoot DEX
                        byte[] dynBootDex = DynBootDex.build(info.appName);
                        targetBoot = DYN_BOOT;
                        extraDexes.add(dex);
                        extraDexes.add(dynBootDex);
                    } else {
                        return failure(ERR_NO_PAYLOAD);
                    }
                }

                code = ERR_AXML_MALFORMED;
                step(cb, 3, "修改 Application");
                Axml xml = new Axml(read(zip, zip.getEntry(MANIFEST)));
                xml.setApplicationName(targetBoot);
                byte[] manifest = xml.toBytes();
                if (!targetBoot.equals(new Axml(manifest).getApplicationName())) return failure(code);

                Map<String, byte[]> replacements = new LinkedHashMap<>();
                replacements.put(MANIFEST, manifest);
                if (detail.chain.hasFinal()) {
                    code = ERR_ZIP_FAILED;
                    for (String dexName : detail.chain.finalDexNames) {
                        ZipEntry entry = zip.getEntry(dexName);
                        byte[] definaled = Dex.definal(read(zip, entry), detail.chain.chainClasses);
                        if (definaled == null) {
                            throw new IOException("final Application class/method not cleared in " + dexName);
                        }
                        replacements.put(dexName, definaled);
                    }
                }

                code = ERR_IO;
                File dir = outApk.getAbsoluteFile().getParentFile();
                if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("Cannot create " + dir);
                raw = File.createTempFile("unsigned-", ".apk", dir);
                signed = File.createTempFile("signed-", ".apk", dir);

                code = ERR_ZIP_FAILED;
                step(cb, 4, "重写 ZIP 并对齐");
                rewrite(zip, raw, replacements, extraDexes, selectedLibs);
                replacements.clear();
                extraDexes.clear();

                code = ERR_ALIGN_FAILED;
                step(cb, 5, "检查数据偏移");
                checkAlignment(raw, selectedLibs.keySet());

                code = ERR_SIGN_FAILED;
                step(cb, 6, "签名");
                File ks = keystoreFile != null ? keystoreFile
                        : new File(System.getProperty("ce2apk.keystore", "tools/m0/ce2apk.jks"));
                Signer.sign(raw, signed, ks, info.minSdk);

                code = ERR_SELFCHECK_FAILED;
                step(cb, 7, "静态自检");
                checkAlignment(signed, selectedLibs.keySet());
                SelfCheck.verify(signed, selectedLibs, targetBoot, expectedParent,
                        info.abis, info.appName, info.minSdk);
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
