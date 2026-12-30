package com.ce2apk.core;

import java.util.Arrays;

/**
 * 扫描引擎核心（纯 Java，可在 JVM 上直接单测；C 版按同样语义实现）。
 *
 * 支持的扫描类型：
 *   FIRST: EXACT / GT / LT / BETWEEN / UNKNOWN
 *   NEXT : EXACT / CHANGED / SAME / UP / DOWN / INC_BY / DEC_BY
 * 以及字节序列（带 ?? 通配）、写值（补码）、撤销一层。
 */
public final class Engine {

    public static final int EXACT = 0, GT = 1, LT = 2, BETWEEN = 3, UNKNOWN = 4;
    public static final int CHANGED = 5, SAME = 6, UP = 7, DOWN = 8, INC_BY = 9, DEC_BY = 10;

    private final int type, align, size;
    private int[] cand = new int[0];     // 候选偏移
    private long[] prev = new long[0];   // 上一次的原始位模式
    private int[] undo_cand; private long[] undo_prev;
    private int undoType, undoAlign;
    private boolean hasUndo;

    public Engine(int type, int align) {
        this.type = type;
        this.align = Math.max(1, align);
        this.size = Types.sizeOf(type);
    }
    public int count() { return cand.length; }
    public int addrAt(int i) { return cand[i]; }
    public long rawAt(int i) { return prev[i]; }

    // ---------- 首次扫描 ----------
    public int first(Memory m, int mode, double v1, double v2) {
        pushUndo();
        int cap = 1024; int[] c = new int[cap]; long[] p = new long[cap]; int n = 0;
        for (int off = 0; off + size <= m.size(); off += align) {
            long raw = m.readRaw(off, size);
            if (mode == UNKNOWN) { /* 全收 */ }
            else if (!match(raw, mode, v1, v2)) continue;
            if (n == cap) { cap *= 2; c = Arrays.copyOf(c, cap); p = Arrays.copyOf(p, cap); }
            c[n] = off; p[n] = raw; n++;
        }
        cand = Arrays.copyOf(c, n); prev = Arrays.copyOf(p, n);
        return n;
    }

    // ---------- 再次扫描 ----------
    public int next(Memory m, int mode, double v1) {
        boolean delta = mode == INC_BY || mode == DEC_BY;
        if (!Types.isFloat(type)) {
            if ((mode == EXACT || delta) && !integerArgument(v1)) return -1;
        } else if (delta && (!Double.isFinite(v1)
                || (type == Types.F32 && Math.abs(v1) > Float.MAX_VALUE))) return -1;
        pushUndo();
        int[] c = new int[cand.length]; long[] p = new long[cand.length]; int n = 0;
        for (int i = 0; i < cand.length; i++) {
            int off = cand[i];
            if (!m.inRange(off, size)) continue;
            long raw = m.readRaw(off, size);
            if (!keep(raw, prev[i], mode, v1)) continue;
            c[n] = off; p[n] = raw; n++;
        }
        cand = Arrays.copyOf(c, n); prev = Arrays.copyOf(p, n);
        return n;
    }

    // ---------- 撤销一层 ----------
    private void pushUndo() {
        if (cand.length == 0) return;              /* 空候选压栈没意义，还会把有效撤销冲掉 */
        undo_cand = cand; undo_prev = prev; undoType = type; undoAlign = align; hasUndo = true;
    }
    public void undo() {
        if (!hasUndo) return;
        cand = undo_cand; prev = undo_prev; hasUndo = false;
    }

    // ---------- 字节序列（?? 通配） ----------
    public int firstBytes(Memory m, byte[] pat, boolean[] mask) {
        pushUndo();
        int cap = 256; int[] c = new int[cap]; long[] p = new long[cap]; int n = 0;
        for (int off = 0; off + pat.length <= m.size(); off++) {
            boolean hit = true;
            for (int i = 0; i < pat.length; i++)
                if (mask[i] && m.data[off + i] != pat[i]) { hit = false; break; }
            if (!hit) continue;
            if (n == cap) { cap *= 2; c = Arrays.copyOf(c, cap); p = Arrays.copyOf(p, cap); }
            c[n] = off; p[n] = 0; n++;
        }
        cand = Arrays.copyOf(c, n); prev = Arrays.copyOf(p, n);
        return n;
    }

    // ---------- 写 ----------
    /** 写入并做范围校验；返回 false 表示被拒绝（越界 / 非整数写整数） */
    public static boolean write(Memory m, int off, int type, double value) {
        int size = Types.sizeOf(type);
        if (!m.inRange(off, size)) return false;
        if (Types.isFloat(type)) {
            if (Double.isNaN(value)) return false;                    // 原型：不允许把 NaN 写进游戏
            if (type == Types.F32) {
                float f = (float) value;
                if (Float.isInfinite(f)) return false;                // f32 溢出直接拒绝
                m.writeRaw(off, 4, Float.floatToRawIntBits(f) & 0xFFFFFFFFL);
            } else {
                if (Double.isInfinite(value)) return false;
                m.writeRaw(off, 8, Double.doubleToRawLongBits(value));
            }
            return true;
        }
        if (!integerArgument(value)) return false;
        if (value < (double) Types.minOf(type) || value > (double) Types.maxOf(type)) return false;
        long iv = (long) value;
        if (iv < Types.minOf(type) || iv > Types.maxOf(type)) return false;
        int bits = size * 8;
        long mod = (bits == 64) ? 0 : (1L << bits);
        long raw = (bits == 64) ? iv : (((iv % mod) + mod) % mod);
        m.writeRaw(off, size, raw);
        return true;
    }

    // ---------- 内部 ----------
    private boolean match(long raw, int mode, double v1, double v2) {
        if (Types.isFloat(type)) {
            double d = Types.asDouble(raw, type);
            double a = Types.roundFor(v1, type), b = Types.roundFor(v2, type);
            if (Double.isNaN(d)) return mode == GT || mode == LT ? false : false;
            switch (mode) {
                case EXACT: return d == a;
                case GT: return d > a;
                case LT: return d < a;
                case BETWEEN: return d >= a && d <= b;
                default: return false;
            }
        }
        long s = Types.signed(raw, type);
        if (!integerArgument(v1) || (mode == BETWEEN && !integerArgument(v2))) return false;
        switch (mode) {
            case EXACT: return s == (long) v1;
            case GT: return s > (long) v1;
            case LT: return s < (long) v1;
            case BETWEEN: return s >= (long) v1 && s <= (long) v2;
            default: return false;
        }
    }

    private boolean keep(long raw, long prevRaw, int mode, double v1) {
        if (Types.isFloat(type)) {
            /* f32 用 float 精度、f64 用 double —— 别再一起截成 float */
            double dd = Types.asDouble(raw, type);
            double pp = Types.asDouble(prevRaw, type);
            double a = v1;
            boolean dNaN = Double.isNaN(dd), pNaN = Double.isNaN(pp);
            if (dNaN || pNaN) {                      // NaN 之间视为「没变」
                switch (mode) {
                    case CHANGED: return dNaN != pNaN;
                    case SAME: return dNaN == pNaN;
                    default: return false;
                }
            }
            if (Types.isFloat(type) && type == Types.F32) {
                dd = (float) dd; pp = (float) pp; a = (float) a;
            }
            double tol = Math.max(1e-6, Math.abs(a) * 1e-6);
            switch (mode) {
                case EXACT: return dd == a;
                case CHANGED: return dd != pp;
                case SAME: return dd == pp;
                case UP: return dd > pp;
                case DOWN: return dd < pp;
                case INC_BY: return Math.abs(dd - pp - a) <= tol;
                case DEC_BY: return Math.abs(pp - dd - a) <= tol;
                default: return false;
            }
        }
        long d = Types.signed(raw, type), p = Types.signed(prevRaw, type), a = (long) v1;
        switch (mode) {
            case EXACT: return d == a;
            case CHANGED: return d != p;
            case SAME: return d == p;
            case UP: return d > p;
            case DOWN: return d < p;
            case INC_BY: return differenceEquals(d, p, a);
            case DEC_BY: return differenceEquals(p, d, a);
            default: return false;
        }
    }

    private static boolean integerArgument(double x) {
        return x >= -0x1p63 && x < 0x1p63 && x == Math.rint(x);
    }

    private static boolean differenceEquals(long a, long b, long expected) {
        try { return Math.subtractExact(a, b) == expected; }
        catch (ArithmeticException e) { return false; }
    }
}
