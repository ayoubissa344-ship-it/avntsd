package com.avntsd.analysis;

import java.math.BigInteger;

/**
 * Integer interval [lo, hi]; +/-INF are saturating symbolic infinities.
 * {@code opaque} marks values that derive from something the analysis cannot see
 * (unresolved calls, uninitialized reads, unsupported statements).
 */
public record Interval(long lo, long hi, boolean opaque) {
    public static final long INF = Long.MAX_VALUE / 4;

    public static Interval top() { return new Interval(-INF, INF, false); }
    public static Interval uninit() { return new Interval(-INF, INF, true); }
    public static Interval of(long v) { long x = sat(v); return new Interval(x, x, false); }

    private static long sat(long v) { return v >= INF ? INF : v <= -INF ? -INF : v; }
    private static long cb(BigInteger b) {
        if (b.compareTo(BigInteger.valueOf(INF)) >= 0) return INF;
        if (b.compareTo(BigInteger.valueOf(-INF)) <= 0) return -INF;
        return b.longValue();
    }

    public boolean contains(long v) { return lo <= v && v <= hi; }

    public Interval join(Interval o) { return new Interval(Math.min(lo, o.lo), Math.max(hi, o.hi), opaque || o.opaque); }

    /** this = old value, n = new (already joined) value. Unstable bounds jump to infinity. */
    public Interval widen(Interval n) {
        return new Interval(n.lo < lo ? -INF : lo, n.hi > hi ? INF : hi, opaque || n.opaque);
    }

    /** Intersection, or null if empty. */
    public Interval meet(Interval o) {
        long l = Math.max(lo, o.lo), h = Math.min(hi, o.hi);
        return l > h ? null : new Interval(l, h, opaque || o.opaque);
    }

    public Interval add(Interval o) {
        long l = (lo == -INF || o.lo == -INF) ? -INF : sat(lo + o.lo);
        long h = (hi == INF || o.hi == INF) ? INF : sat(hi + o.hi);
        return new Interval(l, h, opaque || o.opaque);
    }
    public Interval sub(Interval o) {
        long l = (lo == -INF || o.hi == INF) ? -INF : sat(lo - o.hi);
        long h = (hi == INF || o.lo == -INF) ? INF : sat(hi - o.lo);
        return new Interval(l, h, opaque || o.opaque);
    }
    public Interval neg() {
        return new Interval(hi == INF ? -INF : -hi, lo == -INF ? INF : -lo, opaque);
    }
    public Interval mul(Interval o) {
        BigInteger[] a = {BigInteger.valueOf(lo), BigInteger.valueOf(hi)};
        BigInteger[] b = {BigInteger.valueOf(o.lo), BigInteger.valueOf(o.hi)};
        BigInteger mn = null, mx = null;
        for (BigInteger x : a) for (BigInteger y : b) {
            BigInteger p = x.multiply(y);
            if (mn == null || p.compareTo(mn) < 0) mn = p;
            if (mx == null || p.compareTo(mx) > 0) mx = p;
        }
        return new Interval(cb(mn), cb(mx), opaque || o.opaque);
    }

    @Override public String toString() {
        String l = lo == -INF ? "-inf" : Long.toString(lo);
        String h = hi == INF ? "+inf" : Long.toString(hi);
        return "[" + l + ", " + h + "]" + (opaque ? " (opaque)" : "");
    }
}
