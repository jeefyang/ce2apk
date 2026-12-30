package com.ce2apk.core;

/** 扫描引擎自测：纯 JVM，不需要 Android。 */
public class SelfTest {
    static int pass = 0, fail = 0;
    static void check(String name, boolean ok, String detail) {
        if (ok) { pass++; System.out.println("  ✓ " + name); }
        else { fail++; System.out.println("  ✗ " + name + (detail == null ? "" : "  → " + detail)); }
    }

    public static void main(String[] a) {
        ScanProperties.run();
        // 1) 精确搜索 + 收敛
        Memory m = new Memory(0x10000, 4096);
        long base = m.base;
        int hp = 0x100, gold = 0x200;
        m.writeRaw(hp, 4, 100); m.writeRaw(gold, 4, 100);
        for (int i = 0; i < 200; i++) m.writeRaw(0x400 + i * 4, 4, i % 50);   // 噪声

        Engine e = new Engine(Types.I32, 4);
        int n0 = e.first(m, Engine.EXACT, 100, 0);
        check("精确搜索能找到 =100 的候选", n0 >= 2 && n0 < 20, "n=" + n0);

        m.writeRaw(gold, 4, 90);                                   // 金币 100 → 90
        int n1 = e.next(m, Engine.EXACT, 90);
        check("再次搜索收敛到金币", n1 == 1 && e.addrAt(0) == gold, "n=" + n1);

        // 2) 撤销恢复上一轮条件
        e.undo();
        check("撤销回到上一轮候选", e.count() == n0, "count=" + e.count());

        // 3) 未知初始 + 变化
        Engine e2 = new Engine(Types.I32, 4);
        int u0 = e2.first(m, Engine.UNKNOWN, 0, 0);
        check("未知初始值收下全部对齐槽位", u0 == 4096 / 4, "u0=" + u0);
        m.writeRaw(hp, 4, 80);
        int u1 = e2.next(m, Engine.CHANGED, 0);
        check("变化过滤收敛到 HP", u1 == 1 && e2.addrAt(0) == hp, "u1=" + u1);

        // 4) 增大 / 减小 / 增减 N
        m.writeRaw(hp, 4, 100);
        Engine e3 = new Engine(Types.I32, 4);
        e3.first(m, Engine.UNKNOWN, 0, 0);
        m.writeRaw(hp, 4, 130);
        check("变大", e3.next(m, Engine.UP, 0) == 1 && e3.addrAt(0) == hp, "");
        m.writeRaw(hp, 4, 120);
        check("减了 10", e3.next(m, Engine.DEC_BY, 10) == 1, "");
        m.writeRaw(hp, 4, 130);
        check("增了 10", e3.next(m, Engine.INC_BY, 10) == 1, "");

        // 5) 区间
        Engine e4 = new Engine(Types.I32, 4);
        int b = e4.first(m, Engine.BETWEEN, 100, 130);
        check("介于 100..130", b >= 1, "b=" + b);

        // 6) 字节序列 + 通配
        Engine.write(m, 0x900, Types.I32, 100);                   // 造一个 100 出来
        Engine e5 = new Engine(Types.I32, 1);
        byte[] pat = new byte[]{ (byte) 0x64, 0, 0, 0 };          // 小端 100
        boolean[] mask = { true, true, true, true };
        int bp = e5.firstBytes(m, pat, mask);
        check("字节序列搜索", bp >= 1, "bp=" + bp);

        // 7) 写值：范围 / 补码 / 小数
        check("i8 写 127 允许（有符号上限）", Engine.write(m, 0x800, Types.I8, 127), "");
        check("i8 写 128 被拒（超出有符号 i8）", !Engine.write(m, 0x800, Types.I8, 128), "");
        check("i8 写 12.5 被拒", !Engine.write(m, 0x800, Types.I8, 12.5), "");
        check("i32 写 -1 → 原始位 FFFFFFFF", Engine.write(m, 0x804, Types.I32, -1)
                && m.readRaw(0x804, 4) == 0xFFFFFFFFL, "");
        Engine e6 = new Engine(Types.I32, 4);
        check("i32 的 -1 能被精确搜到", e6.first(m, Engine.EXACT, -1, 0) == 1, "");

        // 8) f32 精度：写 0.1，用 double 的 0.1 搜能命中（fround）
        Engine.write(m, 0x808, Types.F32, 0.1);
        Engine e7 = new Engine(Types.F32, 4);
        double v = Types.roundFor(0.1, Types.F32);
        check("f32 0.1 精确搜索命中", e7.first(m, Engine.EXACT, v, 0) == 1, "");

        // 9) i8 用 FF 搜 -1
        Engine.write(m, 0x80C, Types.I8, -1);
        Engine e8 = new Engine(Types.I8, 1);
        int n8 = e8.first(m, Engine.EXACT, -1, 0);
        boolean hit8 = false;
        for (int i = 0; i < e8.count(); i++) if (e8.addrAt(i) == 0x80C) hit8 = true;
        check("i8 的 -1（0xFF）可搜到", n8 >= 1 && hit8, "n=" + n8);

        // ===== 追加的边界用例 =====

        // 10) i16 边界：-32768 / 32767 允许，32768 被拒
        check("i16 写 -32768 允许", Engine.write(m, 0x820, Types.I16, -32768)
                && m.readRaw(0x820, 2) == 0x8000L, "raw=" + Long.toHexString(m.readRaw(0x820, 2)));
        check("i16 写 32767 允许", Engine.write(m, 0x822, Types.I16, 32767)
                && m.readRaw(0x822, 2) == 0x7FFFL, "raw=" + Long.toHexString(m.readRaw(0x822, 2)));
        m.writeRaw(0x824, 2, 0);
        check("i16 写 32768 被拒且不落内存", !Engine.write(m, 0x824, Types.I16, 32768)
                && m.readRaw(0x824, 2) == 0, "raw=" + Long.toHexString(m.readRaw(0x824, 2)));
        Engine eI16 = new Engine(Types.I16, 2);
        int nI16 = eI16.first(m, Engine.EXACT, -32768, 0);
        boolean hitI16 = false;
        for (int i = 0; i < eI16.count(); i++) if (eI16.addrAt(i) == 0x820) hitI16 = true;
        check("i16 的 -32768 能被精确搜到", nI16 >= 1 && hitI16, "n=" + nI16);

        // 11) align=2 的 i32 扫描：只扫 2 字节对齐地址
        Memory m2 = new Memory(0x2000, 0x400);                     // 1024 字节，全 0
        m2.writeRaw(0x100, 4, 12345);                              // 偶地址放一个 12345
        m2.writeRaw(0x201, 4, 12345);                              // 奇地址再放一个
        Engine eA = new Engine(Types.I32, 2);
        int nA = eA.first(m2, Engine.EXACT, 12345, 0);
        boolean allEven = true;
        for (int i = 0; i < eA.count(); i++) if ((eA.addrAt(i) & 1) != 0) allEven = false;
        check("align=2 只命中偶地址的 12345", nA == 1 && eA.addrAt(0) == 0x100 && allEven, "n=" + nA);
        Engine eA2 = new Engine(Types.I32, 2);
        int nA2 = eA2.first(m2, Engine.UNKNOWN, 0, 0);
        boolean allEven2 = true;
        for (int i = 0; i < eA2.count(); i++) if ((eA2.addrAt(i) & 1) != 0) allEven2 = false;
        check("align=2 的 UNKNOWN 槽位数 = (size-4)/2+1 且全偶",
                nA2 == (0x400 - 4) / 2 + 1 && allEven2, "n=" + nA2);

        // 12) BETWEEN 反向区间（v1 > v2）：命中 0 个，不崩
        Engine eB = new Engine(Types.I32, 4);
        int nB = eB.first(m, Engine.BETWEEN, 130, 100);
        check("BETWEEN 反向区间 130..100 命中 0 个", nB == 0 && eB.count() == 0, "n=" + nB);

        // 13) f64 精确搜索：写 0.1 搜 0.1 NTB 命中
        check("f64 写 0.1 允许", Engine.write(m, 0x810, Types.F64, 0.1),
                "raw=" + Long.toHexString(m.readRaw(0x810, 8)));
        Engine eF64 = new Engine(Types.F64, 8);
        double dv = Types.roundFor(0.1, Types.F64);
        int nF64 = eF64.first(m, Engine.EXACT, dv, 0);
        check("f64 0.1 精确搜索命中", nF64 == 1 && eF64.addrAt(0) == 0x810, "n=" + nF64);

        // 14) 字节序列带 ?? 通配（64 ?? 00 00）
        m.writeRaw(0x840, 4, 0x00007764L);                          // 64 77 00 00
        byte[] pat2 = new byte[]{ 0x64, 0x00, 0x00, 0x00 };
        boolean[] maskWild = { true, false, true, true };           // 第二个字节通配
        Engine eW = new Engine(Types.I32, 1);
        int nW = eW.firstBytes(m, pat2, maskWild);
        boolean hitW = false;
        for (int i = 0; i < eW.count(); i++) if (eW.addrAt(i) == 0x840) hitW = true;
        check("字节序列通配 64 ?? 00 00 命中 0x840", nW >= 1 && hitW, "n=" + nW);
        boolean[] maskFull = { true, true, true, true };            // 全掩码：第二个字节必须是 00
        Engine eW2 = new Engine(Types.I32, 1);
        int nW2 = eW2.firstBytes(m, pat2, maskFull);
        boolean hitW2 = false;
        for (int i = 0; i < eW2.count(); i++) if (eW2.addrAt(i) == 0x840) hitW2 = true;
        check("全掩码 64 00 00 00 不命中 0x840（该处第二字节是 0x77）", !hitW2, "n=" + nW2);

        System.out.println("\ncore 自测：" + pass + " 通过 / " + fail + " 失败");
        if (fail > 0) System.exit(1);
    }
}
