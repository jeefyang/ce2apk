package com.ce2apk.core;

/** 一段可读写的线性内存（原型里就是 /proc/self/mem 的一块 region）。 */
public final class Memory {
    public final long base;
    public final byte[] data;

    public Memory(long base, int size) { this.base = base; this.data = new byte[size]; }

    public int size() { return data.length; }

    /** 小端读 size 字节（1/2/4/8），返回无符号位模式 */
    public long readRaw(int off, int size) {
        long v = 0;
        for (int i = 0; i < size; i++) v |= ((long) (data[off + i] & 0xFF)) << (8 * i);
        return v;
    }

    public void writeRaw(int off, int size, long raw) {
        for (int i = 0; i < size; i++) data[off + i] = (byte) ((raw >>> (8 * i)) & 0xFF);
    }

    public boolean inRange(int off, int size) { return off >= 0 && size > 0 && (long) off + size <= data.length; }
}
