package com.ce2apk.m0;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 读取 dex 的 class_defs：给「目标 Application 是不是 final」「Boot 的 superclass 对不对」做体检。
 *   用法：DexInfo <dex> list
 *         DexInfo <dex> find <Lcom/foo/Bar;>
 */
public class DexInfo {

    public static void main(String[] args) throws IOException {
        byte[] d = Files.readAllBytes(Paths.get(args[0]));
        ByteBuffer b = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN);
        int stringIdsSize = b.getInt(0x38), stringIdsOff = b.getInt(0x3C);
        int typeIdsSize = b.getInt(0x40), typeIdsOff = b.getInt(0x44);
        int classDefsSize = b.getInt(0x60), classDefsOff = b.getInt(0x64);

        String cmd = args.length > 1 ? args[1] : "list";
        String want = args.length > 2 ? args[2] : null;

        for (int i = 0; i < classDefsSize; i++) {
            int p = classDefsOff + i * 32;
            int classIdx = b.getInt(p);
            int flags = b.getInt(p + 4);
            int superIdx = b.getInt(p + 8);
            String desc = typeName(b, classIdx, typeIdsOff, stringIdsOff);
            String sup = superIdx == -1 ? "-" : typeName(b, superIdx, typeIdsOff, stringIdsOff);
            if ("list".equals(cmd)) {
                System.out.printf("%s  flags=0x%x  super=%s%n", desc, flags, sup);
            } else if ("find".equals(cmd) && desc.equals(want)) {
                System.out.printf("%s  flags=0x%x  final=%s  super=%s%n", desc, flags, (flags & 0x10) != 0, sup);
                return;
            }
        }
    }

    private static String typeName(ByteBuffer b, int typeIdx, int typeIdsOff, int stringIdsOff) {
        int strIdx = b.getInt(typeIdsOff + typeIdx * 4);
        int off = b.getInt(stringIdsOff + strIdx * 4);
        int p = off;
        do { int x = b.get(p++) & 0xFF; if ((x & 0x80) == 0) break; } while (true);   // 跳过 uleb128 长度
        StringBuilder sb = new StringBuilder();
        while (b.get(p) != 0) sb.append((char) (b.get(p++) & 0xFF));
        return sb.toString();
    }
}
