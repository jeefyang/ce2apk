package com.ce2apk.core;

import java.util.Random;
import static com.ce2apk.core.Engine.*;

final class ScanProperties {
    private static final Random rng = new Random(0xce2);
    private static void require(boolean ok) {
        if (!ok) throw new AssertionError("ScanProperties seed=0xce2");
    }

    // core: independent little-endian write oracle, including rejected writes.
    private static void writes(int t, int w) {
        Memory m = new Memory(0, 12);
        double limit = Math.scalb(1., 8*w-1);
        for (double v : new double[]{-limit, limit, limit-1, -limit-1, -0., 1.25,
                Double.NaN, Double.POSITIVE_INFINITY, Double.MAX_VALUE, rng.nextInt()}) {
            for (int off : new int[]{-1, 1, 12-w, 13-w}) {
                rng.nextBytes(m.data);
                byte[] expected = m.data.clone();
                boolean valid = off >= 0 && off+w <= 12 && Double.isFinite(v)
                        && (t == 5 || (t == 4 ? Float.isFinite((float)v)
                        : v == Math.rint(v) && v >= -limit && v < limit));
                long bits = t == 5 ? Double.doubleToRawLongBits(v)
                        : t == 4 ? Float.floatToRawIntBits((float)v) : (long)v;
                if (valid) for (int j=0; j<w; j++) expected[off+j] = (byte)(bits >>> (8*j));
                require(write(m, off, t, v) == valid && java.util.Arrays.equals(expected, m.data));
            }
        }
    }

    // core / round9: complete ordered subset and one-level undo, including empty next.
    private static void sequence(int t, int w, int first, int next, int align) {
        Memory m = new Memory(0, 47*w);
        rng.nextBytes(m.data);
        Engine e = new Engine(t, align*w);
        double[] old = new double[47];
        boolean[] hit = new boolean[47];
        long[] raw = new long[47];
        int n = 0;
        double low = first == BETWEEN && align == 3 ? 2 : -1;
        for (int i=0; i<47; i++) {
            double x = t >= 4 && i%7 == 0 ? Double.NaN : rng.nextInt(7)-3;
            old[i] = x;
            if (Double.isNaN(x)) m.writeRaw(i*w,w,-1);
            else require(write(m,i*w,t,x));
            raw[i] = m.readRaw(i*w,w);
            hit[i] = i%align == 0 && (first == UNKNOWN || (first == EXACT ? x == low :
                    first == GT ? x > low : first == LT ? x < low : x >= low && x <= 1));
            if (hit[i]) n++;
        }
        require(e.first(m,first,low,1) == n);
        int k = 0;
        for (int i=0; i<47; i++) if (hit[i]) {
            require(e.addrAt(k) == i*w && e.rawAt(k++) == raw[i]);
        }
        boolean[] keep = new boolean[47];
        for (int i=0; i<47; i++) {
            double p = old[i], x = rng.nextBoolean() ? p : rng.nextInt(7)-3;
            if (!Double.isNaN(x)) require(write(m,i*w,t,x));
            boolean same = x == p || (Double.isNaN(x) && Double.isNaN(p));
            keep[i] = hit[i] && (next == SAME ? same : next == CHANGED ? !same :
                    next == UP ? x > p : next == DOWN ? x < p :
                    next == INC_BY ? x-p == 1 : p-x == 1);
        }
        int count = e.next(m,next,1);
        k = 0;
        for (int i=0; i<47; i++) if (keep[i]) {
            require(e.addrAt(k) == i*w && e.rawAt(k++) == m.readRaw(i*w,w));
        }
        require(count == k);
        if (count == 0) require(e.next(m,SAME,0) == 0);
        e.undo();
        require(e.count() == n);
        k = 0;
        for (int i=0; i<47; i++) if (hit[i]) {
            require(e.addrAt(k) == i*w && e.rawAt(k++) == raw[i]);
        }
        e.undo();
        require(e.count() == n);

        // core: overlapping wildcard matches ignore numeric alignment.
        byte[] pat = {m.data[0], 0, m.data[2]};
        count = e.firstBytes(m,pat,new boolean[]{true,false,true});
        k = 0;
        for (int i=2; i<m.size(); i++)
            if (m.data[i-2] == pat[0] && m.data[i] == pat[2]) require(e.addrAt(k++) == i-2);
        require(k == count);
    }

    // round9: random operation stream with independent one-level snapshot model.
    private static void history() {
        Memory m = new Memory(0,97);
        rng.nextBytes(m.data);
        Engine e = new Engine(Types.I8,1);
        int[] live = new int[97], saved = null;
        java.util.Arrays.fill(live,-1);
        for (int step=0; step<2000; step++) {
            int op = rng.nextInt(5);
            if (op == 0) {
                e.undo();
                if (saved != null) live = saved;
                saved = null;
            } else if (op == 1) {
                m.data[rng.nextInt(97)] = (byte)rng.nextInt();
            } else {
                if (e.count()>0) saved = live.clone();
                if (op == 2) e.first(m,UNKNOWN,0,0);
                else e.next(m,op == 3 ? SAME : CHANGED,0);
                for (int i=0; i<97; i++) {
                    int x = m.data[i]&255;
                    boolean keep = op == 2 || (live[i]>=0 && ((live[i]==x)==(op==3)));
                    live[i] = keep ? x : -1;
                }
            }
            int k = 0;
            for (int i=0; i<97; i++) if (live[i]>=0)
                require(e.addrAt(k)==i && e.rawAt(k++)==live[i]);
            require(k==e.count());
        }
    }

    static void run() {
        history();
        for (int t=0; t<6; t++) {
            int w = new int[]{1,2,4,8,4,8}[t];
            writes(t,w);
            for (int a=1; a<=3; a++)
                for (int f=EXACT; f<=UNKNOWN; f++)
                    for (int n=CHANGED; n<=DEC_BY; n++) sequence(t,w,f,n,a);
        }
        // round11: invalid integer bounds and overflowing differences never saturate.
        Memory m = new Memory(0,8);
        Engine e = new Engine(Types.I64,1);
        for (double bad : new double[]{0x1p63, Double.NaN, 0.5, Double.NEGATIVE_INFINITY}) {
            m.writeRaw(0,8,0);
            require(e.first(m,BETWEEN,-1,bad) == 0);
            require(e.first(m,UNKNOWN,0,0) == 1);
            require(e.next(m,INC_BY,bad) == -1 && e.count() == 1);
        }
        for (int mode : new int[]{INC_BY,DEC_BY}) {
            m.writeRaw(0,8,mode == INC_BY ? Long.MIN_VALUE : 1);
            e.first(m,UNKNOWN,0,0);
            m.writeRaw(0,8,mode == INC_BY ? 1 : Long.MIN_VALUE);
            require(e.next(m,mode,-0x1p63) == 0);
        }
        // round11: rejected floating deltas must preserve candidates and undo.
        for (int t : new int[]{Types.F32, Types.F64}) {
            Engine floats = new Engine(t,8);
            m.writeRaw(0,8,0);
            require(floats.first(m,UNKNOWN,0,0) == 1);
            for (int op : new int[]{INC_BY,DEC_BY}) {
                for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY,
                        t == Types.F32 ? Double.MAX_VALUE : Double.NEGATIVE_INFINITY}) {
                    require(floats.next(m,op,bad) == -1 && floats.count() == 1);
                }
            }
        }
        System.out.println("ScanProperties seed=0xce2: 540 sequences + boundaries PASS");
    }
}
