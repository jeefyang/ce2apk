package com.ce2apk.patcher;

import java.io.*;
import static com.ce2apk.patcher.Axml.u32;

/** Resolve class_def -> type_id -> string_id -> MUTF-8 string_data. */
final class Dex {
    final int flags;
    final String parent;

    private Dex(int flags, String parent) {
        this.flags = flags;
        this.parent = parent;
    }

    static Dex find(byte[] data, String name) throws IOException {
        if (u32(data, 0) != 0x0a786564 || u32(data, 32) != data.length)
            throw new IOException("bad dex");
        int count = u32(data, 96), offset = u32(data, 100);
        if (count < 0 || offset < 0 || offset + 32L * count > data.length)
            throw new IOException("bad class_defs");
        String target = "L" + name.replace('.', '/') + ";";
        for (int i = 0; i < count; i++, offset += 32) {
            if (target.equals(type(data, u32(data, offset)))) {
                int parent = u32(data, offset + 8);
                return new Dex(u32(data, offset + 4), parent == -1 ? null : type(data, parent));
            }
        }
        return null;
    }

    private static String type(byte[] d, int index) throws IOException {
        if (index < 0 || index >= u32(d, 64)) throw new IOException("bad type index");
        int id = u32(d, u32(d, 68) + 4 * index);
        if (id < 0 || id >= u32(d, 56)) throw new IOException("bad string index");
        int p = u32(d, u32(d, 60) + 4 * id);
        int start = p;
        while (d[p++] < 0) if (p - start >= 5) throw new IOException("bad uleb128");
        int end = p;
        while (d[end] != 0) end++;
        // DataInputStream.readUTF uses the same encoding with a two-byte byte count.
        int n = end - p;
        if (n > 65535) throw new IOException("long descriptor");
        byte[] bytes = new byte[n + 2];
        bytes[0] = (byte)(n >>> 8);
        bytes[1] = (byte)n;
        System.arraycopy(d, p, bytes, 2, n);
        return new DataInputStream(new ByteArrayInputStream(bytes)).readUTF();
    }
}
