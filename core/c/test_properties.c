#include "ce2apk_core.h"
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

static uint32_t seed = 0xce2;
static unsigned draw(void) {
    seed = seed * 1664525u + 1013904223u;
    return seed >> 8;
}

// core: independent bit representation on supported little-endian hosts.
static uint64_t bits(int t, double x, int w) {
    uint64_t raw = 0;
    if (t == CE2_TYPE_F32) {
        float f = (float)x;
        memcpy(&raw, &f, 4);
    } else if (t == CE2_TYPE_F64) memcpy(&raw, &x, 8);
    else raw = (uint64_t)(int64_t)x & (UINT64_MAX >> (64-8*w));
    return raw;
}

// core / round9: random chunk boundaries, complete ordered subset and snapshot undo.
static void sequence(int t, int w, int a, int f, int mode) {
    enum { N = 47 };
    uint8_t data[N*8];
    Ce2Mem m;
    ce2_mem_view(&m, 0x100000000ULL, data, N*w);
    Ce2Engine e;
    ce2_engine_init(&e,t,a*w);
    e.chunk = 1 + draw()%29;
    double old[N], low = f == CE2_BETWEEN && a == 3 ? 2 : -1;
    int hit[N], keep[N], n = 0;
    for (int i=0; i<N; i++) {
        double x = old[i] = t >= 4 && i%7 == 0 ? NAN : (int)(draw()%7)-3;
        uint64_t raw = bits(t,x,w);
        memcpy(data+i*w,&raw,w);
        hit[i] = i%a == 0 && (f == CE2_UNKNOWN || (f == CE2_EXACT ? x == low :
                 f == CE2_GT ? x > low : f == CE2_LT ? x < low : x >= low && x <= 1));
        n += hit[i];
    }
    assert(ce2_engine_first(&e,&m,f,low,1) == n);
    int k = 0;
    for (int i=0; i<N; i++) {
        double p = old[i], x = draw()%2 ? p : (int)(draw()%7)-3;
        if (hit[i]) {
            assert(ce2_engine_abs_at(&e,&m,k) == m.base+i*w);
            assert(ce2_engine_raw_at(&e,k++) == bits(t,p,w));
        }
        if (!isnan(x)) assert(ce2_engine_write(&m,i*w,t,x));
        assert(ce2_mem_read_raw(&m,i*w,w) == bits(t,x,w));
        int same = x == p || (isnan(x) && isnan(p));
        keep[i] = hit[i] && (mode == CE2_SAME ? same : mode == CE2_CHANGED ? !same :
                  mode == CE2_UP ? x > p : mode == CE2_DOWN ? x < p :
                  mode == CE2_INC_BY ? x-p == 1 : p-x == 1);
    }
    int64_t count = ce2_engine_next(&e,&m,mode,1);
    k = 0;
    for (int i=0; i<N; i++) if (keep[i]) {
        assert(ce2_engine_addr_at(&e,k) == i*w);
        assert(ce2_engine_raw_at(&e,k++) == ce2_mem_read_raw(&m,i*w,w));
    }
    assert(count == k);
    if (!k) assert(!ce2_engine_next(&e,&m,CE2_SAME,0));
    ce2_engine_undo(&e);
    assert(e.n == (size_t)n);
    k = 0;
    for (int i=0; i<N; i++) if (hit[i]) {
        assert(ce2_engine_addr_at(&e,k) == i*w);
        assert(ce2_engine_raw_at(&e,k++) == bits(t,old[i],w));
    }
    ce2_engine_undo(&e);
    assert(e.n == (size_t)n);

    // core: overlapping wildcards across chunks.
    uint8_t pat[] = {data[0],0,data[2]}, mask[] = {1,0,1};
    count = ce2_engine_first_bytes(&e,&m,pat,mask,3);
    k = 0;
    for (int i=2; i<N*w; i++) if (data[i-2] == pat[0] && data[i] == pat[2])
        assert(ce2_engine_addr_at(&e,k++) == i-2);
    assert(count == k);
    ce2_engine_dispose(&e);
}

// round9: model a random operation stream; -1 marks an absent byte.
static void history(void) {
    uint8_t data[97];
    int live[97], saved[97], undoable=0;
    Ce2Engine e;
    Ce2Mem m;
    ce2_engine_init(&e,0,1);
    ce2_mem_view(&m,0,data,97);
    for (int i=0; i<97; i++) { data[i]=draw(); live[i]=-1; }
    for (int step=0; step<2000; step++) {
        int op=draw()%5;
        if (op==0) {
            ce2_engine_undo(&e);
            if (undoable) memcpy(live,saved,sizeof live);
            undoable=0;
        } else if (op==1) {
            data[draw()%97]=draw();
        } else {
            if (e.n) { memcpy(saved,live,sizeof live); undoable=1; }
            if (op==2) assert(ce2_engine_first(&e,&m,CE2_UNKNOWN,0,0)==97);
            else assert(ce2_engine_next(&e,&m,op==3 ? CE2_SAME : CE2_CHANGED,0)>=0);
            for (int i=0; i<97; i++) {
                int keep=op==2 || (live[i]>=0 && ((live[i]==data[i])==(op==3)));
                live[i]=keep ? data[i] : -1;
            }
        }
        size_t k=0;
        for (int i=0; i<97; i++) if (live[i]>=0) {
            assert(k<e.n && e.offs[k]==i && e.raws[k]==(unsigned)live[i]);
            k++;
        }
        assert(k==e.n);
    }
    ce2_engine_dispose(&e);
}

// round11: overflowing signed deltas cannot equal either endpoint.
static void differences(void) {
    Ce2Engine e;
    Ce2Mem m;
    uint8_t data[8];
    ce2_mem_view(&m,0,data,8);
    ce2_engine_init(&e,3,8);
    for (int mode=CE2_INC_BY; mode<=CE2_DEC_BY; mode++) for (int j=1; j<=32; j++) {
        int64_t from=mode==CE2_INC_BY ? INT64_MIN : j;
        int64_t to=mode==CE2_INC_BY ? j : INT64_MIN;
        assert(ce2_engine_write_long(&m,0,3,from));
        assert(ce2_engine_first_long(&e,&m,CE2_UNKNOWN,0,0)==1);
        assert(ce2_engine_write_long(&m,0,3,to));
        assert(!ce2_engine_next_long(&e,&m,mode,INT64_MIN+j));
        ce2_engine_undo(&e);
        assert(!ce2_engine_next(&e,&m,mode,-0x1p63));
    }
    ce2_engine_dispose(&e);
}

// v0.8.5: XOR encrypted value scan + key recovery + re-encode round-trip properties.
static uint64_t draw64(void) {
    uint64_t a = (uint64_t)draw();
    uint64_t b = (uint64_t)draw();
    uint64_t c = (uint64_t)draw();
    return (a << 40) ^ (b << 20) ^ c;
}

static void xor_scan_properties(void) {
    int widths[] = {1, 2, 4, 8};
    for (int t = CE2_TYPE_I8; t <= CE2_TYPE_I64; t++) {
        int w = widths[t];
        uint64_t mask = ce2_type_mask(t);
        for (int iter = 0; iter < 60; iter++) {
            uint64_t key = draw64();
            int64_t v1 = ce2_type_signed(draw64(), t);
            int64_t v2 = ce2_type_signed(draw64(), t);
            int64_t v3 = ce2_type_signed(draw64(), t);
            if (((uint64_t)(v1 ^ v2) & mask) == 0) v2 = ce2_type_signed((uint64_t)v1 ^ 1ULL, t);
            if (((uint64_t)(v2 ^ v3) & mask) == 0) v3 = ce2_type_signed((uint64_t)v2 ^ 2ULL, t);

            // Layout: slot 0 = real encrypted value; slot 1 = static copy (unchanged);
            // slot 2 = wrong-delta decoy (changes by different XOR delta); slot 3..15 = noise.
            enum { SLOTS = 16 };
            uint8_t data[SLOTS * 8];
            Ce2Mem m;
            ce2_mem_view(&m, 0x200000000ULL, data, SLOTS * w);
            for (int i = 0; i < SLOTS; i++)
                ce2_mem_write_raw(&m, i * w, w, draw64() & mask);

            uint64_t enc1 = ((uint64_t)v1 ^ key) & mask;
            ce2_mem_write_raw(&m, 0 * w, w, enc1);
            ce2_mem_write_raw(&m, 1 * w, w, enc1);
            ce2_mem_write_raw(&m, 2 * w, w, enc1);

            Ce2Engine e;
            ce2_engine_init(&e, t, w);
            e.chunk = 1 + draw() % 23;
            assert(ce2_engine_first_long(&e, &m, CE2_XOR_EXACT, v1, 0) == SLOTS);

            // Step 1: v1 -> v2
            uint64_t enc2 = ((uint64_t)v2 ^ key) & mask;
            uint64_t wrong2 = enc2 ^ 1ULL; // different delta
            ce2_mem_write_raw(&m, 0 * w, w, enc2);
            // slot 1 unchanged
            ce2_mem_write_raw(&m, 2 * w, w, wrong2 & mask);

            uint64_t delta12 = ((uint64_t)v2 ^ (uint64_t)v1) & mask;
            int64_t n1 = ce2_engine_next_xor(&e, &m, delta12);
            assert(n1 >= 1);
            int found0 = 0, found1 = 0, found2 = 0;
            uint64_t raw0 = 0;
            for (size_t i = 0; i < (size_t)n1; i++) {
                int64_t off = ce2_engine_addr_at(&e, i);
                if (off == 0 * w) { found0 = 1; raw0 = ce2_engine_raw_at(&e, i); }
                if (off == 1 * w) found1 = 1;
                if (off == 2 * w) found2 = 1;
            }
            assert(found0 && !found1 && !found2);
            uint64_t rec_key1 = (raw0 ^ (uint64_t)v2) & mask;
            assert(rec_key1 == (key & mask));

            // Step 2: v2 -> v3
            uint64_t enc3 = ((uint64_t)v3 ^ key) & mask;
            ce2_mem_write_raw(&m, 0 * w, w, enc3);
            uint64_t delta23 = ((uint64_t)v3 ^ (uint64_t)v2) & mask;
            int64_t n2 = ce2_engine_next_xor(&e, &m, delta23);
            assert(n2 == 1 && ce2_engine_addr_at(&e, 0) == 0);
            uint64_t raw3 = ce2_engine_raw_at(&e, 0);
            uint64_t rec_key = (raw3 ^ (uint64_t)v3) & mask;
            assert(rec_key == (key & mask));

            // Re-encode a random new plaintext using recovered key and verify exact decode.
            int64_t new_plain = ce2_type_signed(draw64(), t);
            uint64_t reencoded = ((uint64_t)new_plain ^ rec_key) & mask;
            int64_t reencoded_signed = ce2_type_signed(reencoded, t);
            assert(ce2_engine_write_long(&m, 0, t, reencoded_signed));
            uint64_t read_back = ce2_mem_read_raw(&m, 0, w);
            assert(ce2_type_signed((read_back ^ key) & mask, t) == new_plain);

            // Undo restores v2 raw state.
            ce2_engine_undo(&e);
            assert(ce2_engine_count(&e) == (size_t)n1);
            ce2_engine_dispose(&e);
        }
    }
}

void test_properties(void) {
    history();
    differences();
    xor_scan_properties();
    int widths[] = {1,2,4,8,4,8};
    for (int t=0; t<6; t++) {
        int w = widths[t];
        for (int a=1; a<=3; a++)
            for (int f=0; f<=4; f++)
                for (int n=5; n<=10; n++) sequence(t,w,a,f,n);

        // round11: double endpoints, invalid writes preserve adjacent bytes.
        uint8_t buf[10], expected[10];
        Ce2Mem m;
        ce2_mem_view(&m,0,buf,10);
        double limit = ldexp(1,8*w-1);
        double values[] = {-limit,limit,limit-1,-limit-1,-0.,1.25,NAN,INFINITY,1e100};
        for (size_t j=0; j<sizeof values/sizeof *values; j++) for (int off=-1; off<=10; off++) {
            double x = values[j];
            memset(buf,0xab,10);
            memcpy(expected,buf,10);
            int ok = off >= 0 && off+w <= 10 && isfinite(x) &&
                (t == 5 || (t == 4 ? isfinite((float)x) : trunc(x)==x && x>=-limit && x<limit));
            if (ok) {
                uint64_t raw = bits(t,x,w);
                memcpy(expected+off,&raw,w);
            }
            assert(ce2_engine_write(&m,off,t,x) == ok && !memcmp(buf,expected,10));
        }
    }
    puts("core-c properties seed=0xce2: 540 sequences + 240 xor rounds + boundaries PASS");
}
