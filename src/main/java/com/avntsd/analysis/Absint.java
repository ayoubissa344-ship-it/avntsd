package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import com.avntsd.semantic.AbstractHeap;
import com.avntsd.analysis.InterproceduralMemoryEffects;
import java.util.*;
import com.avntsd.lang.CppIntegerModel;

/**
 * Forward interval abstract interpretation with branch refinement, widening, and a shared
 * field/index-sensitive abstract heap. Scalar relations remain non-relational; unsupported
 * memory effects become opaque/top. Integer intervals use mathematical integers; the separate
 * typed C++ bit-vector model handles only its documented fixed-width subset.
 */
public final class Absint {
    private Absint() {}

    public enum Tri { T, F, M }
    /** Three-valued truth; opaque is meaningful only for M (the doubt comes from unseen values). */
    public record B(Tri t, boolean opaque) {}
    public record Analysis(AbsState entry, boolean converged, int iterations, Map<String, AbsState> returns) {}
    public record CrossTuCallEffect(Ir.Function function, InterproceduralMemoryEffects.Summary summary,
                                    String targetTranslationUnit) {
        public CrossTuCallEffect {
            Objects.requireNonNull(function);
            Objects.requireNonNull(summary);
            targetTranslationUnit = targetTranslationUnit == null ? "" : targetTranslationUnit;
        }
    }
    public record ModuleContext(Map<String, InterproceduralMemoryEffects.Summary> summaries,
                                Map<String, Ir.Function> functions,
                                Map<String, CrossTuCallEffect> crossTuCallEffects) {
        public ModuleContext(Map<String, InterproceduralMemoryEffects.Summary> summaries,
                             Map<String, Ir.Function> functions) {
            this(summaries, functions, Map.of());
        }
        public ModuleContext {
            summaries = Collections.unmodifiableMap(new TreeMap<>(summaries));
            functions = Collections.unmodifiableMap(new TreeMap<>(functions));
            crossTuCallEffects = Collections.unmodifiableMap(new TreeMap<>(crossTuCallEffects == null ? Map.of() : crossTuCallEffects));
        }
    }

    public static ModuleContext prepare(Ir.Module module) {
        Map<String, Ir.Function> functions = new TreeMap<>();
        for (Ir.Function candidate : module.functions()) functions.put(candidate.symbol(), candidate);
        Map<String, InterproceduralMemoryEffects.Summary> summaries =
                InterproceduralMemoryEffects.analyze(module).summaries();
        return new ModuleContext(summaries, functions, Map.of());
    }

    static final int MAX_ITER = 20_000;
    static final int WIDEN_AFTER = 2;

    // ---------- expression evaluation ----------

    public static Interval evalInt(Expr e, AbsState s) {
        return switch (e) {
            case Expr.Num n -> Interval.of(n.v());
            case Expr.Cast c -> castInterval(evalInt(c.value(), s), c.targetType());
            case Expr.Var v -> s.get(v.name());
            case Expr.Un u -> u.op().equals("-") ? evalInt(u.e(), s).neg() : fromBool(evalBool(e, s));
            case Expr.Bin b -> switch (b.op()) {
                case "+" -> evalInt(b.l(), s).add(evalInt(b.r(), s));
                case "-" -> evalInt(b.l(), s).sub(evalInt(b.r(), s));
                case "*" -> evalInt(b.l(), s).mul(evalInt(b.r(), s));
                default -> fromBool(evalBool(e, s));
            };
        };
    }

    private static Interval castInterval(Interval source, String targetSpelling) {
        var target = com.avntsd.lang.CppIntegerModel.lp64().resolve(targetSpelling).orElse(null);
        if (target == null) return Interval.uninit();
        if (target.spelling().equals("bool")) {
            if (source.lo() == 0 && source.hi() == 0) return Interval.of(0);
            if (source.hi() < 0 || source.lo() > 0) return Interval.of(1);
            return new Interval(0, 1, source.opaque());
        }
        java.math.BigInteger lo = java.math.BigInteger.valueOf(source.lo());
        java.math.BigInteger hi = java.math.BigInteger.valueOf(source.hi());
        java.math.BigInteger width = hi.subtract(lo);
        if (source.lo() != -Interval.INF && source.hi() != Interval.INF && width.signum() >= 0
                && width.compareTo(java.math.BigInteger.valueOf(4096)) <= 0) {
            java.math.BigInteger min = null, max = null;
            var model = com.avntsd.lang.CppIntegerModel.lp64();
            for (java.math.BigInteger value = lo; value.compareTo(hi) <= 0; value = value.add(java.math.BigInteger.ONE)) {
                java.math.BigInteger converted = model.convertValue(value, target);
                min = min == null || converted.compareTo(min) < 0 ? converted : min;
                max = max == null || converted.compareTo(max) > 0 ? converted : max;
            }
            return new Interval(clampInterval(min), clampInterval(max), source.opaque());
        }
        if (lo.compareTo(target.min()) >= 0 && hi.compareTo(target.max()) <= 0) return source;
        return new Interval(clampInterval(target.min()), clampInterval(target.max()), source.opaque());
    }

    private static long clampInterval(java.math.BigInteger value) {
        java.math.BigInteger limit = java.math.BigInteger.valueOf(Interval.INF);
        if (value.compareTo(limit) >= 0) return Interval.INF;
        if (value.compareTo(limit.negate()) <= 0) return -Interval.INF;
        return value.longValue();
    }

    private static Interval fromBool(B b) {
        return switch (b.t()) {
            case T -> Interval.of(1);
            case F -> Interval.of(0);
            case M -> new Interval(0, 1, b.opaque());
        };
    }

    private static Tri flip(Tri t) { return t == Tri.T ? Tri.F : t == Tri.F ? Tri.T : Tri.M; }

    public static B evalBool(Expr e, AbsState s) {
        if (e instanceof Expr.Un u && u.op().equals("!")) {
            B b = evalBool(u.e(), s);
            return new B(flip(b.t()), b.opaque());
        }
        if (e instanceof Expr.Bin b) {
            switch (b.op()) {
                case "&&": {
                    B l = evalBool(b.l(), s), r = evalBool(b.r(), s);
                    if (l.t() == Tri.F || r.t() == Tri.F) return new B(Tri.F, false);
                    if (l.t() == Tri.T && r.t() == Tri.T) return new B(Tri.T, false);
                    return new B(Tri.M, (l.t() == Tri.M && l.opaque()) || (r.t() == Tri.M && r.opaque()));
                }
                case "||": {
                    B l = evalBool(b.l(), s), r = evalBool(b.r(), s);
                    if (l.t() == Tri.T || r.t() == Tri.T) return new B(Tri.T, false);
                    if (l.t() == Tri.F && r.t() == Tri.F) return new B(Tri.F, false);
                    return new B(Tri.M, (l.t() == Tri.M && l.opaque()) || (r.t() == Tri.M && r.opaque()));
                }
                case "<": case "<=": case ">": case ">=": case "==": case "!=":
                    return cmp(b.op(), evalInt(b.l(), s), evalInt(b.r(), s));
                default: break;
            }
        }
        Interval i = evalInt(e, s);
        if (i.lo() == 0 && i.hi() == 0) return new B(Tri.F, false);
        if (i.lo() > 0 || i.hi() < 0) return new B(Tri.T, false);
        return new B(Tri.M, i.opaque());
    }

    private static B cmp(String op, Interval a, Interval b) {
        Tri t = switch (op) {
            case "<" -> a.hi() < b.lo() ? Tri.T : a.lo() >= b.hi() ? Tri.F : Tri.M;
            case "<=" -> a.hi() <= b.lo() ? Tri.T : a.lo() > b.hi() ? Tri.F : Tri.M;
            case ">" -> b.hi() < a.lo() ? Tri.T : b.lo() >= a.hi() ? Tri.F : Tri.M;
            case ">=" -> b.hi() <= a.lo() ? Tri.T : b.lo() > a.hi() ? Tri.F : Tri.M;
            case "==" -> eq(a, b);
            default -> flip(eq(a, b));
        };
        return new B(t, t == Tri.M && (a.opaque() || b.opaque()));
    }

    private static Tri eq(Interval a, Interval b) {
        if (a.lo() == a.hi() && b.lo() == b.hi() && a.lo() == b.lo()) return Tri.T;
        if (a.hi() < b.lo() || b.hi() < a.lo()) return Tri.F;
        return Tri.M;
    }

    // ---------- condition refinement ----------

    public static AbsState assume(Expr c, boolean truth, AbsState s) {
        if (s.isBottom()) return s;
        B b = evalBool(c, s);
        if ((b.t() == Tri.T && !truth) || (b.t() == Tri.F && truth)) return AbsState.BOTTOM;
        if (c instanceof Expr.Un u && u.op().equals("!")) return assume(u.e(), !truth, s);
        if (c instanceof Expr.Bin bin) {
            String op = bin.op();
            if (op.equals("&&")) {
                if (truth) return assume(bin.r(), true, assume(bin.l(), true, s));
                return assume(bin.l(), false, s).join(assume(bin.r(), false, assume(bin.l(), true, s)));
            }
            if (op.equals("||")) {
                if (!truth) return assume(bin.r(), false, assume(bin.l(), false, s));
                return assume(bin.l(), true, s).join(assume(bin.r(), true, assume(bin.l(), false, s)));
            }
            if (List.of("<", "<=", ">", ">=", "==", "!=").contains(op))
                return refineCmp(truth ? op : negate(op), bin.l(), bin.r(), s);
        }
        return s;
    }

    private static String negate(String op) {
        return switch (op) {
            case "<" -> ">=";
            case "<=" -> ">";
            case ">" -> "<=";
            case ">=" -> "<";
            case "==" -> "!=";
            default -> "==";
        };
    }

    private static long dec(long v) { return v == Interval.INF ? v : v - 1; }
    private static long inc(long v) { return v == -Interval.INF ? v : v + 1; }
    private static Interval cap(Interval a, long lo, long hi) { return a.meet(new Interval(lo, hi, false)); }
    private static Interval trim(Interval a, long c) {
        if (a.lo() == c) return a.lo() == a.hi() ? null : new Interval(inc(a.lo()), a.hi(), a.opaque());
        if (a.hi() == c) return new Interval(a.lo(), dec(a.hi()), a.opaque());
        return a;
    }

    private static AbsState refineCmp(String op, Expr l, Expr r, AbsState s) {
        Interval a = evalInt(l, s), b = evalInt(r, s);
        final long INF = Interval.INF;
        Interval na = a, nb = b;
        switch (op) {
            case "<": na = cap(a, -INF, dec(b.hi())); nb = cap(b, inc(a.lo()), INF); break;
            case "<=": na = cap(a, -INF, b.hi()); nb = cap(b, a.lo(), INF); break;
            case ">": na = cap(a, inc(b.lo()), INF); nb = cap(b, -INF, dec(a.hi())); break;
            case ">=": na = cap(a, b.lo(), INF); nb = cap(b, -INF, a.hi()); break;
            case "==": { Interval m = a.meet(b); na = m; nb = m; break; }
            default:
                if (b.lo() == b.hi()) na = trim(a, b.lo());
                if (na != null && a.lo() == a.hi()) nb = trim(b, a.lo());
        }
        if (na == null || nb == null) return AbsState.BOTTOM;
        if (l instanceof Expr.Var v) s = s.with(v.name(), na);
        if (r instanceof Expr.Var v) s = s.with(v.name(), nb);
        return s;
    }

    // ---------- fixpoint ----------

    private static String encodeMemoryValue(Interval value) {
        return "avntsd.interval|" + value.lo() + "|" + value.hi() + "|" + value.opaque();
    }

    private static Interval decodeMemoryValue(AbstractHeap.Values values) {
        if (values == null || values.top() || values.atoms().isEmpty()) return Interval.uninit();
        Interval joined = null;
        for (String atom : values.atoms()) {
            try {
                String[] parts = atom.split("\\|", -1);
                if (parts.length != 4 || !parts[0].equals("avntsd.interval")) return Interval.uninit();
                Interval current = new Interval(Long.parseLong(parts[1]), Long.parseLong(parts[2]), Boolean.parseBoolean(parts[3]));
                joined = joined == null ? current : joined.join(current);
            } catch (RuntimeException malformed) { return Interval.uninit(); }
        }
        return joined == null ? Interval.uninit() : joined;
    }

    private static AbsState transfer(Ir.Stmt st, AbsState s,
                                     Map<String, InterproceduralMemoryEffects.Summary> summaries,
                                     Map<String, Ir.Function> functions,
                                     Map<String, CrossTuCallEffect> crossTuCallEffects,
                                     String blockId, int statementIndex) {
        if (s.isBottom()) return s;
        AbstractHeap.State heap = s.heap();
        return switch (st) {
            case Ir.Assign a -> s.with(a.var(), evalInt(a.expr(), s));
            case Ir.Call c -> {
                AbstractHeap.State afterCall = applyCallEffects(c, heap, summaries, functions, crossTuCallEffects, blockId, statementIndex);
                yield (c.var() == null ? s : s.with(c.var(), Interval.uninit())).withHeap(afterCall);
            }
            case Ir.AddressOf a -> s.withHeap(heap.addressOf(a.pointer(), AbstractHeap.Location.local(a.location())));
            case Ir.PointerCopy p -> s.withHeap(heap.copyPointer(p.pointer(), p.source()));
            case Ir.Load l -> s.with(l.target(), decodeMemoryValue(heap.load(l.pointer())));
            case Ir.Store store -> s.withHeap(heap.store(store.pointer(), AbstractHeap.Values.atom(encodeMemoryValue(evalInt(store.value(), s)))));
            case Ir.HeapAddress a -> s.withHeap(heap.addressOf(a.pointer(), AbstractHeap.Location.local(a.object())));
            case Ir.HeapField f -> s.withHeap(heap.deriveField(f.pointer(), f.source(), f.field(), f.unionMember()));
            case Ir.HeapIndex i -> s.withHeap(heap.deriveIndex(i.pointer(), i.source(), i.boundsProven() ? i.index() : null));
            case Ir.HeapLoad l -> s.with(l.target(), decodeMemoryValue(heap.load(l.pointer())));
            case Ir.HeapStore store -> s.withHeap(heap.store(store.pointer(), AbstractHeap.Values.atom(encodeMemoryValue(evalInt(store.value(), s)))));
            case Ir.Allocate a -> s.withHeap(heap.allocate(a.pointer(), a.site()));
            case Ir.Deallocate d -> s.withHeap(heap.deallocate(d.pointer()));
            case Ir.Unsupported u -> s.havoc();
        };
    }

    private static AbstractHeap.State applyCallEffects(Ir.Call call, AbstractHeap.State initial,
            Map<String, InterproceduralMemoryEffects.Summary> summaries,
            Map<String, Ir.Function> functions,
            Map<String, CrossTuCallEffect> crossTuCallEffects,
            String blockId, int statementIndex) {
        Ir.Function callee = null;
        InterproceduralMemoryEffects.Summary summary = null;
        if (call.calleeSymbol() != null && !call.calleeSymbol().isBlank()) {
            CrossTuCallEffect crossTu = crossTuCallEffects.get(call.calleeSymbol());
            if (crossTu != null) {
                callee = crossTu.function();
                summary = crossTu.summary();
            } else {
                callee = functions.get(call.calleeSymbol());
                summary = callee == null ? null : summaries.get(callee.symbol());
            }
        } else {
            callee = functions.get(call.callee());
            summary = callee == null ? null : summaries.get(callee.symbol());
        }
        if (callee == null || summary == null || !summary.complete()) return initial.havocAll();
        Map<String,Set<Integer>> mutatingFormalsByActual = new HashMap<>();
        for (InterproceduralMemoryEffects.Effect effect : summary.effects()) {
            if (effect.kind() == InterproceduralMemoryEffects.Kind.READ) continue;
            int parameterIndex = callee.params().indexOf(effect.parameter());
            if (parameterIndex < 0 || parameterIndex >= call.args().size()) return initial.havocAll();
            Expr actual = call.args().get(parameterIndex);
            if (!(actual instanceof Expr.Var variable)) return initial.havocAll();
            mutatingFormalsByActual.computeIfAbsent(variable.name(), ignored -> new TreeSet<>()).add(parameterIndex);
        }
        if (mutatingFormalsByActual.values().stream().anyMatch(formals -> formals.size() > 1)) return initial.havocAll();
        AbstractHeap.State state = initial;
        int serial = 0;
        for (InterproceduralMemoryEffects.Effect effect : summary.effects()) {
            int parameterIndex = callee.params().indexOf(effect.parameter());
            if (parameterIndex < 0 || parameterIndex >= call.args().size()) return initial.havocAll();
            Expr actual = call.args().get(parameterIndex);
            if (!(actual instanceof Expr.Var variable)) return initial.havocAll();
            String rootPointer = variable.name();
            String targetPointer = rootPointer;
            String path = effect.path();
            int offset = 0;
            while (offset < path.length()) {
                String derived = "__avntsd_effect_" + blockId + "_" + statementIndex + "_" + (serial++);
                if (path.startsWith(".field(", offset) || path.startsWith(".union(", offset)) {
                    boolean union = path.startsWith(".union(", offset);
                    int open = path.indexOf('(', offset), close = path.indexOf(')', open + 1);
                    if (close < 0) return initial.havocAll();
                    String field = path.substring(open + 1, close);
                    state = state.deriveField(derived, targetPointer, field, union);
                    targetPointer = derived;
                    offset = close + 1;
                } else if (path.charAt(offset) == '[') {
                    int close = path.indexOf(']', offset);
                    if (close < 0) return initial.havocAll();
                    String indexText = path.substring(offset + 1, close);
                    Integer index = null;
                    if (!indexText.equals("*")) {
                        try { index = Integer.valueOf(indexText); }
                        catch (NumberFormatException invalid) { return initial.havocAll(); }
                    }
                    state = state.deriveIndex(derived, targetPointer, index);
                    targetPointer = derived;
                    offset = close + 1;
                } else return initial.havocAll();
            }
            switch (effect.kind()) {
                case READ -> { }
                case WRITE -> state = state.store(targetPointer, effect.constantWriteValue() == null
                        ? AbstractHeap.Values.unknownTop()
                        : AbstractHeap.Values.atom(encodeMemoryValue(Interval.of(effect.constantWriteValue()))));
                case ESCAPE, UNKNOWN -> state = state.store(targetPointer, AbstractHeap.Values.unknownTop());
                case DEALLOCATE -> state = state.deallocate(targetPointer);
            }
        }
        return state;
    }

    private static final class Solver {
        final Map<String, AbsState> in = new HashMap<>();
        final Map<String, Integer> visits = new HashMap<>();
        final Deque<String> wl = new ArrayDeque<>();

        void push(String target, AbsState st) {
            if (st.isBottom()) return;
            AbsState old = in.get(target);
            if (old == null) {
                in.put(target, st);
                visits.put(target, 1);
                wl.add(target);
                return;
            }
            AbsState j = old.join(st);
            if (visits.get(target) > WIDEN_AFTER) j = old.widen(j);
            if (!j.equals(old)) {
                in.put(target, j);
                visits.merge(target, 1, Integer::sum);
                if (!wl.contains(target)) wl.add(target);
            }
        }
    }

    public static Analysis analyze(Ir.Function f, Expr when) {
        return analyze(f, when, Map.of(), Map.of(), Map.of());
    }

    /** Analyze one function with complete, same-module pointer-effect summaries. */
    public static Analysis analyze(Ir.Module module, Ir.Function function, Expr when) {
        return analyze(prepare(module), function, when);
    }

    public static Analysis analyze(ModuleContext context, Ir.Function function, Expr when) {
        return analyze(function, when, context.summaries(), context.functions(), context.crossTuCallEffects());
    }

    private static Analysis analyze(Ir.Function f, Expr when,
            Map<String, InterproceduralMemoryEffects.Summary> summaries,
            Map<String, Ir.Function> functions,
            Map<String, CrossTuCallEffect> crossTuCallEffects) {
        AbsState s0 = AbsState.empty();
        for (String p : f.params()) s0 = s0.with(p, Interval.top());
        if (when != null) s0 = assume(when, true, s0);
        Map<String, AbsState> returns = new HashMap<>();
        if (s0.isBottom()) return new Analysis(s0, true, 0, returns);
        Solver sv = new Solver();
        sv.in.put(f.entry(), s0);
        sv.visits.put(f.entry(), 1);
        sv.wl.add(f.entry());
        int it = 0;
        boolean conv = true;
        while (!sv.wl.isEmpty()) {
            if (++it > MAX_ITER) { conv = false; break; }
            String id = sv.wl.poll();
            Ir.Block b = f.blocks().get(id);
            AbsState s = sv.in.get(id);
            for (int statementIndex = 0; statementIndex < b.stmts().size(); statementIndex++)
                s = transfer(b.stmts().get(statementIndex), s, summaries, functions,
                        crossTuCallEffects, id, statementIndex);
            switch (b.term()) {
                case Ir.Goto g -> sv.push(g.target(), s);
                case Ir.Branch br -> {
                    sv.push(br.thenBlock(), assume(br.cond(), true, s));
                    sv.push(br.elseBlock(), assume(br.cond(), false, s));
                }
                case Ir.Return r -> returns.put(id, r.value() == null ? s : s.with("result", evalInt(r.value(), s)));
            }
        }
        return new Analysis(s0, conv, it, returns);
    }
}
