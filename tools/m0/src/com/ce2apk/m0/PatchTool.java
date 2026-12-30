package com.ce2apk.m0;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * M0 打包器（PC 侧验证用）：
 *
 *   1) 读入 APK（zip），逐条目按原压缩方式保留（STORED 保持 STORED）
 *   2) 用 Axml 把 <application android:name> 改成我们的 Bootstrap 类
 *   3) 把 payload dex 追加为 classesN+1.dex
 *   4) 丢掉旧的 META-INF 签名文件
 *   5) 写出新 APK（对齐与签名交给 zipalign / apksigner）
 *
 * 用法：PatchTool <in.apk> <out.apk> <payload.dex> <Boot 类名>
 */
public class PatchTool {

    public static void main(String[] args) throws Exception {
        /* 体检模式：打印当前的 application@android:name，供 shell 脚本决定走静态还是动态 Bootstrap */
        if (args.length >= 2 && "--appname".equals(args[0])) {
            try (ZipFile zf = new ZipFile(new File(args[1]))) {
                ZipEntry e = zf.getEntry("AndroidManifest.xml");
                byte[] man = zf.getInputStream(e).readAllBytes();
                Axml ax = new Axml(man);
                String name = ax.getApplicationName();
                String pkg = ax.getPackage();
                if (name != null && pkg != null) {
                    if (name.startsWith(".")) name = pkg + name;
                    else if (!name.contains(".")) name = pkg + "." + name;
                }
                System.out.println(name == null ? "" : name);
            }
            return;
        }
        boolean patch = args.length > 0 && "patch".equals(args[0]);
        if (patch) args = Arrays.copyOfRange(args, 1, args.length);
        boolean flags = patch && args.length > 4 && args[4].startsWith("--");
        boolean dyn = !flags && args.length >= 5 && "dyn".equals(args[args.length - 1]);
        if (dyn) args = Arrays.copyOf(args, args.length - 1);
        if (args.length < 4 || !flags && args.length > (patch ? 6 : 4)) {
            System.err.println("usage: PatchTool [patch] <in.apk> <out.apk> <payload.dex> <bootClass|none> [soPath] [abi] [dyn] | [--dyn] [--so path]...");
            System.exit(2);
        }
        List<Path> libraries = new ArrayList<>();
        if (flags) {
            for (int i = 4; i < args.length; i++) {
                if ("--dyn".equals(args[i])) dyn = true;
                else if ("--so".equals(args[i]) && i + 1 < args.length) libraries.add(Paths.get(args[++i]));
                else throw new IllegalArgumentException("未知或不完整参数: " + args[i]);
            }
        } else if (args.length > 4) {
            libraries.add(Paths.get(args[4]));
        }
        Path in = Paths.get(args[0]);
        Path out = Paths.get(args[1]);
        byte[] payload = Files.readAllBytes(Paths.get(args[2]));
        String bootClass = patch && "none".equals(args[3]) ? "com.ce2apk.Boot" : args[3];

        LinkedHashMap<String, byte[]> entries = new LinkedHashMap<>();
        LinkedHashMap<String, Integer> methods = new LinkedHashMap<>();

        try (ZipFile zf = new ZipFile(in.toFile())) {
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                try (InputStream is = zf.getInputStream(e)) {
                    entries.put(e.getName(), is.readAllBytes());
                    methods.put(e.getName(), e.getMethod());
                }
            }
        }

        // 1) manifest
        byte[] man = entries.get("AndroidManifest.xml");
        if (man == null) throw new IllegalStateException("APK 里没有 AndroidManifest.xml");
        Axml ax = new Axml(man);
        String oldName = ax.getApplicationName();
        int state = ax.getAppNameState();
        if (state == Axml.APP_NAME_UNREADABLE) {
            System.err.println("[patch] REFUSE: 有 android:name 属性但读不出值 —— 不能判断原 Application 是谁");
            System.exit(4);
        }
        if (state == Axml.APP_NAME_OK && !dyn) {
            System.err.println("[patch] REFUSE: 目标有自定义 Application: " + oldName);
            System.err.println("        静态 Bootstrap（extends android.app.Application）会把它顶掉；");
            System.err.println("        用 dyn 模式（动态 Bootstrap：extends " + oldName + "）才能支持。");
            System.exit(3);
        }
        if (state == Axml.APP_NAME_OK && dyn) {
            System.out.println("[patch] 动态 Bootstrap：Boot extends " + oldName);
        }
        ax.setApplicationName(bootClass);
        byte[] newMan = ax.toBytes();

        // 写回前自检：重新解析产物，确认 application@name 确实是我们要的
        Axml check = new Axml(newMan);
        String got = check.getApplicationName();
        if (!bootClass.equals(got)) {
            System.err.println("[patch] FAIL: 自检不通过，回读 application@name = " + got);
            System.exit(5);
        }
        entries.put("AndroidManifest.xml", newMan);
        System.out.println("[patch] application@name : (none) -> " + bootClass + "   [自检 OK]");

        // 2) 新 dex 的名字
        int maxDex = 1;
        for (String n : entries.keySet()) {
            if (n.matches("classes\\d*\\.dex")) {
                int idx = n.equals("classes.dex") ? 1 : Integer.parseInt(n.substring(7, n.length() - 4));
                maxDex = Math.max(maxDex, idx);
            }
        }
        String newDex = "classes" + (maxDex + 1) + ".dex";
        checkDexNumbering(entries.keySet(), maxDex);
        checkBootClass(payload, bootClass);
        entries.put(newDex, payload);
        methods.put(newDex, ZipEntry.DEFLATED);
        System.out.println("[patch] payload dex -> " + newDex + " (" + payload.length + " bytes)");
        System.out.println("[patch] dex 编号: 1.." + maxDex + " 连续，新 dex = " + newDex);

        // 3) 去掉旧签名（否则装上会被判签名不一致）
        List<String> remove = new ArrayList<>();
        for (String n : entries.keySet()) {
            if (n.startsWith("META-INF/") && (n.endsWith(".SF") || n.endsWith(".RSA")
                    || n.endsWith(".DSA") || n.endsWith(".EC") || n.endsWith(".MF"))) {
                remove.add(n);
            }
        }
        for (String n : remove) { entries.remove(n); methods.remove(n); }
        System.out.println("[patch] removed old signature files: " + remove.size());

        Map<String, byte[]> injected = new LinkedHashMap<>();
        for (Path library : libraries) {
            byte[] so = Files.readAllBytes(library);
            String abi = !flags && args.length == 6 ? args[5].replaceFirst("^abi=", "") : elfAbi(so);
            // 保留旧 all 的三个目标。
            List<String> legacy = List.of("arm64-v8a", "x86_64", "armeabi-v7a");
            List<String> targets = "all".equals(abi) ? legacy : List.of(abi);
            if (!legacy.containsAll(targets) && !"x86".equals(abi))
                throw new IllegalArgumentException("未知 ABI: " + abi);
            for (String target : targets) {
                String name = "lib/" + target + "/libutil.so";
                if (entries.putIfAbsent(name, so) != null)
                    throw new IllegalArgumentException("重复 ABI 或原包已有: " + name);
                injected.put(name, so);
                methods.put(name, ZipEntry.STORED);
            }
        }
        if (!injected.isEmpty()) {
            Path raw = Files.createTempFile(out.toAbsolutePath().getParent(), "raw-", ".apk");
            try {
                writeZip(raw, entries, methods);
                String tool = zipalignTool();
                run(tool, "-f", "-P", "16", "4", raw.toString(), out.toString());
                run(tool, "-c", "-P", "16", "4", out.toString());
                try (ZipFile zip = new ZipFile(out.toFile())) {
                    for (Map.Entry<String, byte[]> item : injected.entrySet()) {
                        String name = item.getKey();
                        byte[] so = item.getValue();
                        ZipEntry e = zip.getEntry(name);
                        if (e == null || e.getMethod() != ZipEntry.STORED || e.getSize() != so.length
                                || e.getCrc() != crc32(so)) throw new IllegalStateException("自检失败: " + name);
                        try (InputStream stream = zip.getInputStream(e)) {
                            if (!Arrays.equals(so, stream.readAllBytes()))
                                throw new IllegalStateException("字节不一致: " + name);
                        }
                        System.out.println("[patch] " + name + " STORED " + so.length + " bytes [OK]");
                    }
                }
            } finally {
                Files.deleteIfExists(raw);
            }
        } else {
            writeZip(out, entries, methods);
        }
        System.out.println("[patch] wrote " + out + " (" + Files.size(out) + " bytes)");
    }

    private static String elfAbi(byte[] b) {
        if (b.length < 20 || b[0] != 127 || b[1] != 'E' || b[2] != 'L' || b[3] != 'F' || b[5] != 1)
            throw new IllegalArgumentException("需要小端 ELF");
        int machine = (b[18] & 255) | ((b[19] & 255) << 8);
        switch (machine) {
            case 183: return "arm64-v8a";
            case 3: return "x86";
            case 62: return "x86_64";
            case 40: return "armeabi-v7a";
            default: throw new IllegalArgumentException("未知 ELF e_machine: " + machine);
        }
    }

    /**
     * zipalign 可执行文件的位置，不写死任何平台路径：
     *   1) JVM 系统属性 -Dzipalign=<路径>（run.sh 会把解析后的 $ZIPALIGN 传进来）
     *   2) 环境变量 ZIPALIGN
     *   3) 回退到 PATH：Windows 用 zipalign.exe，其余用 zipalign
     */
    private static String zipalignTool() {
        String p = System.getProperty("zipalign");
        if (p == null || p.trim().isEmpty()) p = System.getenv("ZIPALIGN");
        if (p == null || p.trim().isEmpty()) {
            boolean win = System.getProperty("os.name", "").toLowerCase().contains("win");
            p = win ? "zipalign.exe" : "zipalign";
        }
        return p.trim();
    }

    private static void run(String... command) throws Exception {
        Process proc;
        try {
            proc = new ProcessBuilder(command).inheritIO().start();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(
                    "跑不起来: " + command[0] + "（用 -Dzipalign=<路径> 或环境变量 ZIPALIGN 指定）: " + e.getMessage(), e);
        }
        if (proc.waitFor() != 0)
            throw new IllegalStateException("zipalign failed (exit " + proc.exitValue() + "): " + String.join(" ", command));
    }

    private static void writeZip(Path out, Map<String, byte[]> entries, Map<String, Integer> methods)
            throws java.io.IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(out.toFile()))) {
            for (Map.Entry<String, byte[]> e : entries.entrySet()) {
                byte[] data = e.getValue();
                ZipEntry ze = new ZipEntry(e.getKey());
                int m = methods.getOrDefault(e.getKey(), ZipEntry.DEFLATED);
                if (m == ZipEntry.STORED) {
                    ze.setMethod(ZipEntry.STORED);
                    ze.setSize(data.length);
                    ze.setCompressedSize(data.length);
                    ze.setCrc(crc32(data));
                } else {
                    ze.setMethod(ZipEntry.DEFLATED);
                }
                zos.putNextEntry(ze);
                zos.write(data);
                zos.closeEntry();
            }
        }
    }

    /** dex 必须从 classes.dex 起连续编号，否则 ART 会加载不到（比如只有 classes2.dex） */
    private static void checkDexNumbering(java.util.Set<String> names, int maxDex) {
        for (int i = 1; i <= maxDex; i++) {
            String n = i == 1 ? "classes.dex" : "classes" + i + ".dex";
            if (!names.contains(n)) {
                System.err.println("[patch] FAIL: dex 编号不连续，缺 " + n);
                System.exit(6);
            }
        }
    }

    /** payload dex 必须真的含 Boot 类（否则装了也白装） */
    private static void checkBootClass(byte[] dex, String bootClass) {
        if (dex.length < 8 || dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n') {
            System.err.println("[patch] FAIL: payload 不是合法 dex");
            System.exit(7);
        }
        String desc = "L" + bootClass.replace('.', '/') + ";";
        if (!contains(dex, desc.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            System.err.println("[patch] FAIL: payload dex 里找不到类 " + desc);
            System.exit(8);
        }
    }

    private static boolean contains(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }

    private static long crc32(byte[] b) {
        CRC32 c = new CRC32();
        c.update(b);
        return c.getValue();
    }
}
