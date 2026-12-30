package com.ce2apk.m0;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.*;

public final class DexDefinal {
    private static final int LIMIT = 64 * 1024 * 1024;

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("usage: DexDefinal <in.apk> <out.apk> <dotted.className>");
            System.exit(2);
        }
        Path in = Paths.get(args[0]), out = Paths.get(args[1]);
        if (Files.exists(out) && Files.isSameFile(in, out))
            throw new IOException("input and output must differ");
        String desc = "L" + args[2].replace('.', '/') + ";";
        try (ZipFile zip = new ZipFile(in.toFile())) {
            for (ZipEntry e : Collections.list(zip.entries())) {
                if (!e.getName().matches("classes\\d*\\.dex")) continue;
                byte[] data;
                if (e.getSize() > LIMIT) throw new IOException("oversize " + e.getName());
                try (InputStream stream = zip.getInputStream(e)) {
                    data = stream.readNBytes(LIMIT + 1);
                }
                if (data.length > LIMIT || data.length != e.getSize())
                    throw new IOException("invalid size " + e.getName());
                ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
                int pos = flagsOffset(b, desc);
                if (pos < 0) continue;
                int flags = b.getInt(pos), updated = flags & ~0x10;
                if (flags == updated) {
                    Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
                    System.out.println("[definal] " + args[2] + " non-final in " + e.getName());
                    return;
                }
                b.putInt(pos, updated);
                MessageDigest sha = MessageDigest.getInstance("SHA-1");
                sha.update(data, 32, data.length - 32);
                b.position(12).put(sha.digest());
                Adler32 checksum = new Adler32();
                checksum.update(data, 12, data.length - 12);
                b.putInt(8, (int) checksum.getValue());
                rewrite(zip, out, e.getName(), data);
                System.out.printf("[definal] %s flags 0x%02x -> 0x%02x in %s%n",
                        args[2], flags, updated, e.getName());
                return;
            }
        }
        System.err.println("[definal] class not found: " + args[2]);
        System.exit(4);
    }

    private static int item(ByteBuffer b, int header, int index, int width) throws IOException {
        int count = b.getInt(header), start = b.getInt(header + 4);
        if (index < 0 || index >= count || start < 112 || start + (long) count * width > b.limit())
            throw new IOException("invalid dex table at " + header);
        return start + index * width;
    }

    private static int flagsOffset(ByteBuffer b, String desc) throws IOException {
        if (b.limit() < 112 || b.getInt(0) != 0x0a786564 || b.getInt(32) != b.limit()
                || b.getInt(36) != 112 || b.getInt(40) != 0x12345678)
            throw new IOException("unsupported dex header");
        // DEX string_data uses MUTF-8, like writeUTF but with a ULEB128 length.
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        new DataOutputStream(buf).writeUTF(desc);
        byte[] want = buf.toByteArray();
        for (int i = 0; i < b.getInt(96); i++) {
            int def = item(b, 96, i, 32);
            int type = item(b, 64, b.getInt(def), 4);
            int p = b.getInt(item(b, 56, b.getInt(type), 4));
            int n = 0;
            while ((b.get(p++) & 128) != 0)
                if (++n == 5) throw new IOException("invalid uleb128");
            if (p <= b.limit() - want.length + 1 && b.get(p + want.length - 2) == 0
                    && Arrays.equals(b.array(), p, p + want.length - 2, want, 2, want.length))
                return def + 4;
        }
        return -1;
    }

    private static void rewrite(ZipFile zip, Path out, String name, byte[] data) throws IOException {
        try (ZipOutputStream dst = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(out)))) {
            for (ZipEntry entry : Collections.list(zip.entries())) {
                ZipEntry copy = new ZipEntry(entry);
                boolean replace = name.equals(entry.getName());
                if (copy.getMethod() == ZipEntry.DEFLATED) copy.setCompressedSize(-1);
                if (replace) {
                    CRC32 crc = new CRC32();
                    crc.update(data);
                    copy.setCrc(crc.getValue());
                }
                dst.putNextEntry(copy);
                if (replace) dst.write(data);
                else try (InputStream src = zip.getInputStream(entry)) {
                    src.transferTo(dst);
                }
                dst.closeEntry();
            }
        }
    }
}
