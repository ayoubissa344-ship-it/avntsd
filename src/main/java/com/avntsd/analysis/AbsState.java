package com.avntsd.analysis;

import com.avntsd.semantic.AbstractHeap;
import java.util.*;

/** Abstract state: variable -> Interval, or BOTTOM (unreachable). Immutable. */
public final class AbsState {
    public static final AbsState BOTTOM = new AbsState(new TreeMap<>(), AbstractHeap.State.empty(), true);

    private final TreeMap<String, Interval> vars;
    private final AbstractHeap.State heap;
    private final boolean bottom;

    private AbsState(TreeMap<String, Interval> vars, AbstractHeap.State heap, boolean bottom) {
        this.vars = vars;
        this.heap = Objects.requireNonNull(heap);
        this.bottom = bottom;
    }

    public static AbsState empty() { return new AbsState(new TreeMap<>(), AbstractHeap.State.empty(), false); }
    public AbstractHeap.State heap() { return heap; }
    public AbsState withHeap(AbstractHeap.State next) {
        return bottom ? this : new AbsState(new TreeMap<>(vars), next, false);
    }
    public boolean isBottom() { return bottom; }

    /** Reading a variable with no recorded value yields an opaque top (uninitialized on some path). */
    public Interval get(String n) {
        Interval i = vars.get(n);
        return i == null ? Interval.uninit() : i;
    }

    public AbsState with(String n, Interval i) {
        if (bottom) return this;
        TreeMap<String, Interval> m = new TreeMap<>(vars);
        m.put(n, i);
        return new AbsState(m, heap, false);
    }

    public AbsState join(AbsState o) {
        if (bottom) return o;
        if (o.bottom) return this;
        TreeMap<String, Interval> m = new TreeMap<>();
        Set<String> keys = new TreeSet<>(vars.keySet());
        keys.addAll(o.vars.keySet());
        for (String k : keys) m.put(k, get(k).join(o.get(k)));
        return new AbsState(m, heap.join(o.heap), false);
    }

    /** this = old state, joined = old joined with new. */
    public AbsState widen(AbsState joined) {
        if (bottom) return joined;
        if (joined.bottom) return this;
        TreeMap<String, Interval> m = new TreeMap<>();
        for (String k : joined.vars.keySet()) m.put(k, get(k).widen(joined.get(k)));
        return new AbsState(m, heap.widen(joined.heap, 32), false);
    }

    /** Any unsupported statement may change anything. */
    public AbsState havoc() {
        if (bottom) return this;
        TreeMap<String, Interval> m = new TreeMap<>();
        for (String k : vars.keySet()) m.put(k, Interval.uninit());
        return new AbsState(m, heap.havocAll(), false);
    }

    public Map<String, Interval> vars() { return Collections.unmodifiableMap(vars); }

    @Override public boolean equals(Object o) {
        return o instanceof AbsState s && s.bottom == bottom && s.vars.equals(vars) && s.heap.equals(heap);
    }
    @Override public int hashCode() { return Objects.hash(vars, heap, bottom); }
    @Override public String toString() { return bottom ? "BOTTOM" : vars + " heap=" + heap; }
}
