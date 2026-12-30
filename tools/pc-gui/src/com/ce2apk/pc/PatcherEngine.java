package com.ce2apk.pc;

import com.ce2apk.m0.Axml;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.*;
import static java.nio.file.StandardCopyOption.*;

public final class PatcherEngine {
    public interface Listener { void log(String line); void progress(int percent, String step); }
    public static final class Inspect {
        public boolean ok, finalApplication, needsDynamicBoot;
        public String code, message, packageName, appName;
        public int minSdk;
        public String[] abis = {};
    }
    public static final class Result {
        public boolean ok;
        public String code, message;
        public File outApk;
    }

    static String error(Throwable e) {
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }

    // M0 Axml provides the string pool but doesn't expose uses-sdk.
    private static int minSdk(ByteBuffer b, Axml xml) throws IOException {
        for (int p = 8; p < b.limit();) {
            int size = b.getInt(p + 4);
            if (size < 8 || size > b.limit() - p) throw new IOException("清单块长度错误");
            if (b.getShort(p) == 0x102 && "uses-sdk".equals(xml.getString(b.getInt(p + 20)))) {
                int a = p + 16 + (b.getShort(p + 24) & 65535);
                int width = b.getShort(p + 26) & 65535;
                for (int i = b.getShort(p + 28) & 65535; i > 0; i--, a += width) {
                    if (!"minSdkVersion".equals(xml.getString(b.getInt(a + 4)))) continue;
                    int value = b.getInt(a + 16);
                    return b.get(a + 15) == 3 ? Integer.parseInt(xml.getString(value)) : value;
                }
            }
            p += size;
        }
        return 1;
    }

    // DexInfo only prints matches. Read class_defs directly so GUI calls never redirect stdout.
    static Integer flags(byte[] dex, String name) throws IOException {
        ByteBuffer b = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
        byte[] desc = ("L" + name.replace('.', '/') + ";").getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int types = b.getInt(0x44), strings = b.getInt(0x3c);
        outer: for (int i = b.getInt(0x60), p = b.getInt(0x64); i > 0; i--, p += 32) {
            int index = b.getInt(types + 4 * b.getInt(p));
            int start = b.getInt(strings + 4 * index);
            int q = start;
            while (dex[q++] < 0) if (q - start >= 5) throw new IOException("DEX 字符串长度错误");
            for (byte c : desc) if (dex[q++] != c) continue outer;
            if (dex[q] == 0) return b.getInt(p + 4);
        }
        return null;
    }

    private static byte[] read(ZipFile z, ZipEntry e, int limit) throws IOException {
        if (e == null || e.getSize() > limit) throw new IOException("APK 条目缺失或过大: " + e);
        try (InputStream in = z.getInputStream(e)) {
            byte[] data = in.readNBytes(limit + 1);
            if (data.length > limit) throw new IOException("APK 条目过大: " + e);
            return data;
        }
    }

    public static Inspect inspect(File apk) { return inspect(apk, null); }

    public static Inspect inspect(File apk, Listener l) {
        Inspect r = new Inspect();
        r.code = "INSPECT";
        try (ZipFile z = new ZipFile(apk)) {
            byte[] data = read(z, z.getEntry("AndroidManifest.xml"), 16 << 20);
            Axml xml = new Axml(data);
            r.packageName = xml.getPackage();
            r.minSdk = minSdk(ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN), xml);
            String app = xml.getApplicationName();
            if (xml.getAppNameState() == Axml.APP_NAME_UNREADABLE || r.packageName == null)
                throw new IOException("无法解析包名或 Application");
            if (app != null) {
                if (app.startsWith(".")) app = r.packageName + app;
                else if (!app.contains(".")) app = r.packageName + "." + app;
                if ("com.ce2apk.Boot".equals(app)) throw new IOException("已注入 Boot");
                r.appName = app;
                r.needsDynamicBoot = true;
            }
            Set<String> abis = new TreeSet<>();
            Integer access = null;
            Enumeration<? extends ZipEntry> entries = z.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String n = e.getName();
                if (n.startsWith("lib/") && n.indexOf('/', 4) > 4) {
                    String abi = n.substring(4, n.indexOf('/', 4));
                    if (!abi.matches("[a-zA-Z0-9_-]+")) throw new IOException("无效 ABI: " + abi);
                    abis.add(abi);
                }
                if (app != null && access == null && n.matches("classes[0-9]*\\.dex"))
                    access = flags(read(z, e, 64 << 20), app);
            }
            r.abis = abis.toArray(new String[0]);
            if (app != null && access == null && !app.equals("android.app.Application"))
                throw new IOException("DEX 未找到 " + app);
            r.finalApplication = access != null && (access & 16) != 0;
            r.message = r.packageName + " minSdk=" + r.minSdk + " app=" + app + " final="
                    + r.finalApplication + " ABI=" + abis;
            if (l != null) l.log(r.message);
            r.code = "OK";
            r.ok = true;
        } catch (Exception | LinkageError e) {
            r.ok = false;
            r.message = error(e);
        }
        return r;
    }

    private static Path cache;
    static synchronized Path resource(String name) throws IOException {
        for (String root : new String[]{System.getProperty("ce2apk.pcres"), System.getenv("CE2APK_PCRES")}) {
            if (root != null && !root.isBlank()) {
                Path file = Path.of(root, name);
                if (Files.isRegularFile(file)) return file.toAbsolutePath();
            }
        }
        try (InputStream in = PatcherEngine.class.getResourceAsStream("/pcres/" + name)) {
            if (in != null) {
                if (cache == null) {
                    cache = Files.createTempDirectory("pcres-");
                    cache.toFile().deleteOnExit();
                }
                Path file = cache.resolve(name);
                if (!Files.exists(file)) {
                    file.toFile().deleteOnExit();
                    try { Files.copy(in, file); }
                    catch (IOException e) { Files.deleteIfExists(file); throw e; }
                }
                return file;
            }
        }
        Path file = Path.of("pc-gui/resources/pcres", name);
        if (Files.isRegularFile(file)) return file.toAbsolutePath();
        throw new IOException("缺少资源 " + name + "，请检查 ce2apk.pcres / CE2APK_PCRES");
    }

    static String javaCommand() {
        Path exe = Path.of(System.getProperty("java.home"), "bin/java.exe");
        return Files.isRegularFile(exe) ? exe.toString() : "java";
    }

    private static String self() throws IOException {
        try {
            Path jar = Path.of(PatcherEngine.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.exists(jar)) return jar.toString();
        } catch (Exception ignored) { /* packaged launcher */ }
        String entry = "com/ce2apk/pc/PatcherEngine.class";
        for (String s : System.getProperty("java.class.path", "").split(File.pathSeparator)) {
            if (Files.isRegularFile(Path.of(s, entry))) return s;
            if (s.endsWith(".jar")) try (ZipFile z = new ZipFile(s)) {
                if (z.getEntry(entry) != null) return s;
            } catch (IOException ignored) { }
        }
        throw new IOException("找不到引擎 JAR: " + System.getProperty("java.class.path"));
    }

    static void run(Listener l, String... command) throws Exception {
        List<String> args = new ArrayList<>(Arrays.asList(command));
        if (command[0].equals(javaCommand()))
            args.addAll(1, List.of("-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"));
        Process p = new ProcessBuilder(args).redirectErrorStream(true).start();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String last = "";
            for (String line; (line = reader.readLine()) != null;) {
                if (!line.isBlank()) last = line;
                if (l != null) l.log(line);
                else System.out.println(line);
            }
            int rc = p.waitFor();
            if (rc != 0) throw new IOException(command[0] + " 退出码 " + rc + " " + last);
        } finally {
            if (p.isAlive()) p.destroyForcibly();
        }
    }

    static void clean(Path dir) {
        if (dir == null) return;
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); }
                catch (IOException e) { p.toFile().deleteOnExit(); }
            });
        } catch (IOException | UncheckedIOException ignored) { dir.toFile().deleteOnExit(); }
    }

    private static void step(Result r, Listener l, int percent, String code) {
        r.code = code;
        if (l != null) l.progress(percent, code);
    }

    public static Result patch(File inApk, File outApk, Listener l) {
        Result r = new Result();
        Path tmp = null;
        try {
            step(r, l, 0, "INSPECT");
            Inspect info = inspect(inApk, l);
            if (!info.ok) throw new IOException(info.message);
            Path input = inApk.toPath().toAbsolutePath(), output = outApk.toPath().toAbsolutePath();
            if (Files.exists(output) && Files.isSameFile(input, output)) throw new IOException("输入输出不能相同");
            Files.createDirectories(output.getParent());
            tmp = Files.createTempDirectory(output.getParent(), ".ce2apk-");
            String java = javaCommand(), cp = self();
            if (info.finalApplication) {
                step(r, l, 10, "DEFINAL");
                Path next = tmp.resolve("definal.apk");
                run(l, java, "-cp", cp, "com.ce2apk.m0.DexDefinal", input.toString(), next.toString(), info.appName);
                input = next;
            }
            step(r, l, 25, "BOOT");
            Path dex;
            if (info.needsDynamicBoot) {
                dex = tmp.resolve("payload.dex");
                DynBootBuilder.build(info.appName, dex, l);
            } else dex = resource("payload.dex");
            step(r, l, 55, "PATCH");
            Path raw = tmp.resolve("raw.apk"), aligned = tmp.resolve("aligned.apk"), signed = tmp.resolve("signed.apk");
            List<String> args = new ArrayList<>(List.of(java, "-Dzipalign=" + resource("zipalign.exe"), "-cp", cp, "com.ce2apk.m0.PatchTool",
                    "patch", input.toString(), raw.toString(), dex.toString(), "com.ce2apk.Boot"));
            if (info.needsDynamicBoot) args.add("--dyn");
            for (String abi : info.abis) {
                args.add("--so");
                args.add(resource("libscan-" + abi + ".so").toString());
            }
            run(l, args.toArray(new String[0]));
            step(r, l, 70, "ALIGN");
            run(l, resource("zipalign.exe").toString(), "-P", "16", "4", raw.toString(), aligned.toString());
            step(r, l, 80, "SIGN");
            String signer = resource("apksigner.jar").toString();
            run(l, java, "-jar", signer, "sign", "--ks", resource("ce2apk.jks").toString(),
                    "--ks-pass", "pass:android", "--key-pass", "pass:android", "--v1-signing-enabled", "true",
                    "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", "--out", signed.toString(), aligned.toString());
            step(r, l, 95, "VERIFY");
            run(l, java, "-jar", signer, "verify", "--min-sdk-version", "23", signed.toString());
            step(r, l, 99, "EXPORT");
            try { Files.move(signed, output, ATOMIC_MOVE, REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(signed, output, REPLACE_EXISTING); }
            r.outApk = outApk;
            r.message = "已验签并导出 " + output;
            r.ok = true;
            r.code = "OK";
            try { if (l != null) l.progress(100, "OK"); } catch (RuntimeException ignored) { }
        } catch (Exception | LinkageError e) {
            r.message = r.code + ": " + error(e);
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally { clean(tmp); }
        return r;
    }
}

