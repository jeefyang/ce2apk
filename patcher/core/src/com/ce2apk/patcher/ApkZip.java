package com.ce2apk.patcher;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;
import static com.ce2apk.patcher.Axml.*;

final class ApkZip {
    static final String MANIFEST = "AndroidManifest.xml";
    private static final Pattern DEX = Pattern.compile("classes(\\d*)\\.dex");

    static int number(String name) {
        Matcher m = DEX.matcher(name);
        if (!m.matches()) return -1;
        if (m.group(1).isEmpty()) return 1;
        int n = Integer.parseInt(m.group(1));
        if (n < 2 || m.group(1).startsWith("0")) throw new IllegalArgumentException(name);
        return n;
    }

    static String library(byte[] elf) {
        if (elf.length < 52 || u32(elf, 0) != 0x464c457f || elf[5] != 1) throw new IllegalArgumentException();
        int machine = u16(elf, 18);
        String abi;
        switch (machine) {
            case 183: abi = "arm64-v8a"; break;
            case 62: abi = "x86_64"; break;
            case 40: abi = "armeabi-v7a"; break;
            case 3: abi = "x86"; break;
            default: throw new IllegalArgumentException();
        }
        boolean wide = machine != 40 && machine != 3;
        int header = wide ? 64 : 52;
        int stride = wide ? 56 : 32;
        if (elf.length < header || elf[4] != (wide ? 2 : 1) || u16(elf, 16) != 3 ||
                u16(elf, header - 12) != header || u16(elf, header - 10) != stride)
            throw new IllegalArgumentException("ELF header");
        int count = u16(elf, header - 8);
        int offset = u32(elf, wide ? 32 : 28);
        if (count == 0 || offset < header || (wide && u32(elf, 36) != 0) ||
                offset > elf.length - count * stride)
            throw new IllegalArgumentException("ELF program headers");
        return "lib/" + abi + "/libutil.so";
    }

    static boolean supportsLibrary(String[] abis, String lib) {
        return supportsLibraries(abis, Collections.singletonMap(lib, new byte[0]));
    }

    static boolean supportsLibraries(String[] abis, Map<String, byte[]> libs) {
        if (libs == null || libs.isEmpty()) return false;
        if (abis.length == 0) return true;
        for (String abi : abis) {
            if (!libs.containsKey("lib/" + abi + "/libutil.so")) return false;
        }
        return true;
    }

    static final long MAX_OUTPUT = 2L << 30;
    private static final long MAX_DIRECTORY = 32L << 20;
    static final long MAX_ENTRY = 512L << 20;
    static final long MAX_TOTAL = 2L << 30;
    private static final long MAX_BUFFER = 64L << 20;

    static final class LimitExceeded extends IOException {
        private static final long serialVersionUID = 1L;
    }

    static void preflight(ZipFile zip) throws IOException {
        if (zip.size() > 50000) throw new LimitExceeded();
        long remaining = MAX_TOTAL;
        long directory = 0;
        Set<String> names = new HashSet<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry e = entries.nextElement();
            String name = e.getName();
            if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 ||
                    name.indexOf('\0') >= 0 || (name.length() > 1 && name.charAt(1) == ':') ||
                    Arrays.asList(name.split("/", -1)).contains("..") || !names.add(name))
                throw new ZipException("unsafe or duplicate entry");
            directory += 46L + name.getBytes(StandardCharsets.UTF_8).length +
                    (e.getExtra() == null ? 0 : e.getExtra().length);
            if (directory > MAX_DIRECTORY) throw new LimitExceeded();
            long size = e.getSize();
            if (size < 0 || size > MAX_ENTRY || size > remaining ||
                    (MANIFEST.equals(e.getName()) && size > (4L << 20)) ||
                    (DEX.matcher(e.getName()).matches() && size > MAX_BUFFER))
                throw new LimitExceeded();
            remaining -= size;
        }
    }

    static byte[] read(ZipFile zip, ZipEntry e) throws IOException {
        try (InputStream in = zip.getInputStream(e)) {
            return readExact(in, e.getSize());
        }
    }

    static byte[] read(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return readExact(in, file.length());
        }
    }

    // Each entry is read once per pass. Enforcing its exact declared size
    // also bounds the actual sum by the preflight total.
    private static byte[] readExact(InputStream in, long size) throws IOException {
        if (size < 0 || size > MAX_BUFFER) throw new LimitExceeded();
        byte[] data = new byte[(int) size];
        new DataInputStream(in).readFully(data);
        if (in.read() != -1) throw new LimitExceeded();
        return data;
    }

    static byte[] read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        copy(in, out, MAX_BUFFER);
        return out.toByteArray();
    }

    private static long copy(InputStream in, OutputStream out, long limit) throws IOException {
        byte[] buffer = new byte[8192];
        long actual = 0;
        int count;
        while ((count = in.read(buffer)) != -1) {
            actual += count;
            if (actual > limit) throw new LimitExceeded();
            out.write(buffer, 0, count);
        }
        return actual;
    }

    static final class BudgetOutput extends FilterOutputStream {
        long position, directory;
        BudgetOutput(OutputStream out) { super(out); }

        @Override public void write(int value) throws IOException {
            if (position >= MAX_OUTPUT) throw new LimitExceeded();
            out.write(value);
            position++;
        }

        @Override public void write(byte[] bytes, int off, int len) throws IOException {
            if (len > MAX_OUTPUT - position) throw new LimitExceeded();
            out.write(bytes, off, len);
            position += len;
        }

        void reserve(ZipEntry entry) throws LimitExceeded {
            directory += 46L + entry.getName().getBytes(StandardCharsets.UTF_8).length +
                    (entry.getExtra() == null ? 0 : entry.getExtra().length);
            if (directory > MAX_DIRECTORY) throw new LimitExceeded();
        }
    }

    static void rewrite(ZipFile zip, File dest, byte[] manifest, byte[] dex,
                        String lib, byte[] so) throws IOException {
        rewrite(zip, dest,
                Collections.singletonMap(MANIFEST, manifest),
                Collections.singletonList(dex),
                Collections.singletonMap(lib, so));
    }

    static void rewrite(ZipFile zip, File dest, Map<String, byte[]> replacements,
                        List<byte[]> extraDexes, Map<String, byte[]> libs) throws IOException {
        try (BudgetOutput file = new BudgetOutput(new FileOutputStream(dest));
             ZipOutputStream out = new ZipOutputStream(file)) {
            long remaining = MAX_TOTAL;
            int max = 0;
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (name.toUpperCase(Locale.ROOT).matches("META-INF/[^/]+\\.(RSA|SF|MF|DSA|EC)")) continue;
                max = Math.max(max, number(name));
                if (libs.containsKey(name)) throw new IOException("library collision: " + name);
                byte[] replacement = replacements.get(name);
                try (InputStream in = replacement == null ? zip.getInputStream(e) : new ByteArrayInputStream(replacement)) {
                    remaining -= put(remaining, file, out, name, in, e.getMethod(),
                            replacement == null ? e.getSize() : replacement.length,
                            replacement == null ? e.getCrc() : crc(replacement));
                }
            }
            for (byte[] dex : extraDexes) {
                max = Math.addExact(max, 1);
                remaining -= put(remaining, file, out, "classes" + max + ".dex", new ByteArrayInputStream(dex),
                        ZipEntry.DEFLATED, dex.length, crc(dex));
            }
            for (Map.Entry<String, byte[]> libEntry : libs.entrySet()) {
                byte[] so = libEntry.getValue();
                remaining -= put(remaining, file, out, libEntry.getKey(), new ByteArrayInputStream(so),
                        ZipEntry.STORED, so.length, crc(so));
            }
        }
    }

    private static long crc(byte[] bytes) {
        CRC32 crc = new CRC32();
        crc.update(bytes);
        return crc.getValue();
    }

    private static long put(long remaining, BudgetOutput file, ZipOutputStream out, String name, InputStream in,
                            int method, long size, long checksum) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        if (method == ZipEntry.STORED || name.endsWith(".so")) {
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(size);
            entry.setCrc(checksum);
            long offset = file.position + 30 + name.getBytes(StandardCharsets.UTF_8).length;
            int alignment = name.endsWith(".so") ? 16384 : 4;
            // Android alignment extra field: ID, length, alignment, then zero padding.
            int length = 6 + (int)(-(offset + 6) & (alignment - 1));
            byte[] extra = new byte[length];
            put16(extra, 0, 0xd935);
            put16(extra, 2, length - 4);
            put16(extra, 4, alignment);
            entry.setExtra(extra);
        }
        file.reserve(entry);
        out.putNextEntry(entry);
        long actual = copy(in, out, Math.min(size, remaining));
        if (actual != size) throw new IOException("entry size mismatch");
        out.closeEntry();
        return actual;
    }

    // Bound the directory before ZipFile allocates its index. ZIP64 is outside our limits.
    static ZipFile openChecked(File apk) throws IOException {
        try (RandomAccessFile f = new RandomAccessFile(apk, "r")) {
            directoryEnd(f);
        }
        return new ZipFile(apk);
    }

    private static long directoryEnd(RandomAccessFile f) throws IOException {
        byte[] tail = new byte[(int)Math.min(65557, f.length())];
        f.seek(f.length() - tail.length);
        f.readFully(tail);
        int end = tail.length - 22;
        while (end >= 0 && (u32(tail, end) != 0x06054b50 || end + 22 + u16(tail, end + 20) != tail.length)) end--;
        if (end < 0) throw new ZipException("missing EOCD");
        if ((u32(tail, end + 12) & 0xffffffffL) > MAX_DIRECTORY || u16(tail, end + 10) > 50000)
            throw new LimitExceeded();
        long position = f.length() - tail.length + end;
        if (position >= 20) {
            f.seek(position - 20);
            if (f.readInt() == 0x504b0607) throw new LimitExceeded();
        }
        return position;
    }

    static void checkAlignment(File apk, String lib) throws IOException {
        checkAlignment(apk, Collections.singleton(lib));
    }

    // Use central-directory pointers, since a signed APK may contain data descriptors and a signing block.
    static void checkAlignment(File apk, Collection<String> libs) throws IOException {
        if (libs == null || libs.isEmpty()) throw new IOException("no libraries to verify");
        Set<String> required = new HashSet<>(libs);
        Set<String> found = new HashSet<>();
        try (RandomAccessFile f = new RandomAccessFile(apk, "r")) {
            long end = directoryEnd(f);
            f.seek(end + 10);
            int count = Short.reverseBytes(f.readShort()) & 0xFFFF;
            f.seek(end + 16);
            long pos = Integer.reverseBytes(f.readInt()) & 0xFFFFFFFFL;
            byte[] central = new byte[46], local = new byte[30];
            for (int i = count; i > 0; i--) {
                f.seek(pos);
                f.readFully(central);
                if (u32(central, 0) != 0x02014b50) throw new IOException("bad directory");
                byte[] bytes = new byte[u16(central, 28)];
                f.readFully(bytes);
                pos = f.getFilePointer() + u16(central, 30) + u16(central, 32);
                String name = new String(bytes, StandardCharsets.UTF_8);
                boolean so = name.endsWith(".so");
                if (!so && u16(central, 10) != ZipEntry.STORED) continue;
                f.seek(u32(central, 42) & 0xffffffffL);
                f.readFully(local);
                long data = f.getFilePointer() + u16(local, 26) + u16(local, 28);
                if (u32(local, 0) != 0x04034b50 || u16(local, 8) != 0 || u16(central, 10) != 0 ||
                    data % (so ? 16384 : 4) != 0) throw new IOException(name);
                if (required.contains(name)) found.add(name);
            }
            if (!found.containsAll(required)) {
                Set<String> missing = new HashSet<>(required);
                missing.removeAll(found);
                throw new IOException("missing aligned libs: " + missing);
            }
        }
    }
}
