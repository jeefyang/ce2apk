package com.ce2apk.pc;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import java.util.zip.*;
import javax.lang.model.SourceVersion;
import javax.tools.*;
import static com.ce2apk.pc.PatcherEngine.*;

public final class DynBootBuilder {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("DynBootBuilder <targetClass> <out.dex>");
        build(args[0], Path.of(args[1]), null);
    }

    private static void compile(List<Path> sources, Path output, String cp, Listener l) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) throw new IOException("运行时缺少 jdk.compiler");
        StringWriter log = new StringWriter();
        try (StandardJavaFileManager fm = compiler.getStandardFileManager(null, null, null)) {
            List<String> options = List.of("-source","8","-target","8","-encoding","UTF-8","-proc:none",
                    "-classpath", cp, "-d", output.toString());
            boolean ok = compiler.getTask(log, fm, null, options, null, fm.getJavaFileObjectsFromPaths(sources)).call();
            if (l != null) log.toString().lines().forEach(l::log);
            else System.err.print(log);
            if (!ok) throw new IOException("javac: " + log);
        }
    }

    static void build(String target, Path out, Listener l) throws Exception {
        int dot = target.lastIndexOf('.');
        if (dot < 1 || !SourceVersion.isName(target)) throw new IOException("无法生成 Application stub: " + target);
        Path dir = Files.createTempDirectory("dynboot-");
        try {
            Path src = Files.createDirectory(dir.resolve("src"));
            List<Path> files = new ArrayList<>();
            try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(resource("payload-src.zip")))) {
                for (ZipEntry e; (e = zip.getNextEntry()) != null;) {
                    String n = e.getName();
                    if (!n.endsWith(".java") || !(n.startsWith("payload/java/src/")
                            || n.startsWith("payload/android/lib/src/main/java/com/ce2apk/ui/"))) continue;
                    Path file = src.resolve(n).normalize();
                    if (!file.startsWith(src)) throw new IOException("非法源码路径 " + n);
                    Files.createDirectories(file.getParent());
                    Files.copy(zip, file);
                    files.add(file);
                }
            }
            Path boot = src.resolve("payload/java/src/com/ce2apk/Boot.java");
            String template = Files.readString(boot);
            String marker = "public class Boot extends Application";
            if (!template.contains(marker)) throw new IOException("Boot.java 模板不匹配");
            Files.writeString(boot, template.replace(marker, "public class Boot extends " + target));
            String android = resource("android.jar").toString();
            Path stubs = Files.createDirectory(dir.resolve("stubs"));
            String cls = target.substring(dot + 1);
            if (!target.equals("android.app.Application")) {
                Path stub = dir.resolve(cls + ".java");
                Files.writeString(stub, "package " + target.substring(0, dot) + "; public class " + cls
                        + " extends android.app.Application {}");
                compile(List.of(stub), stubs, android, l);
            }
            Path classes = Files.createDirectory(dir.resolve("classes"));
            compile(files, classes, android + File.pathSeparator + stubs, l);
            // Keep stubs out of the program and avoid Windows command-line length limits.
            Path jar = dir.resolve("program.jar");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar));
                 Stream<Path> paths = Files.walk(classes)) {
                for (Path p : paths.filter(Files::isRegularFile).collect(Collectors.toList())) {
                    zip.putNextEntry(new ZipEntry(classes.relativize(p).toString().replace('\\','/')));
                    Files.copy(p, zip);
                    zip.closeEntry();
                }
            }
            Path dex = Files.createDirectory(dir.resolve("dex"));
            run(l, javaCommand(), "-cp", resource("d8.jar").toString(), "com.android.tools.r8.D8",
                    "--lib", android, "--min-api", "21", "--classpath", stubs.toString(),
                    "--output", dex.toString(), jar.toString());
            byte[] data = Files.readAllBytes(dex.resolve("classes.dex"));
            for (String name : List.of("com.ce2apk.Boot","com.ce2apk.ui.Overlay","com.ce2apk.core.Native"))
                if (flags(data, name) == null) throw new IOException("DEX 缺少 " + name);
            if (flags(data, target) != null || Files.exists(dex.resolve("classes2.dex")))
                throw new IOException("动态载荷包含 stub 或多 DEX");
            Files.write(out, data);
        } finally { clean(dir); }
    }
}
