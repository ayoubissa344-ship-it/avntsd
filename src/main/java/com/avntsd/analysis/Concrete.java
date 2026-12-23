package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;
import com.avntsd.lang.CppIntegerModel;

/**
 * Deterministic concrete interpreter for the IR. A property violation found here is a real execution
 * of the IR (within its semantics), which is what justifies the VIOLATION status.
 * Runs that hit an unresolved call, an unsupported statement, an uninitialized read, 64-bit overflow
 * or the step limit are ABORTED and prove nothing.
 */
public final class Concrete {
    private Concrete() {}

    public static final int MAX_BLOCKS = 10_000;

    public static final class Abort extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public Abort(String m) { super(m, null, false, false); }
    }

    public record Run(boolean returned, String abortReason, Map<String, Long> vars, Long result, List<String> path, int returnLine) {}

    public static Run run(Ir.Function f, Map<String, Long> inputs) {
        Map<String, Long> vars = new TreeMap<>(inputs);
        Map<String, String> pointerTargets = new TreeMap<>();
        Map<String, Long> heap = new TreeMap<>();
        List<String> path = new ArrayList<>();
        String cur = f.entry();
        try {
            for (int steps = 0; steps < MAX_BLOCKS; steps++) {
                Ir.Block b = f.blocks().get(cur);
                path.add(b.id() + "@L" + b.term().loc().line());
                for (Ir.Stmt s : b.stmts()) {
                    switch (s) {
                        case Ir.Assign a -> vars.put(a.var(), eval(a.expr(), vars));
                        case Ir.Call c -> throw new Abort("unresolved call to '" + c.callee() + "'");
                        case Ir.AddressOf a -> { pointerTargets.put(a.pointer(), a.location()); if (vars.containsKey(a.location())) heap.put(a.location(), vars.get(a.location())); }
                        case Ir.PointerCopy p -> { String target=pointerTargets.get(p.source()); if(target==null) throw new Abort("copy from unknown pointer '"+p.source()+"'"); pointerTargets.put(p.pointer(),target); }
                        case Ir.Load l -> { String target=pointerTargets.get(l.pointer()); if(target==null || !heap.containsKey(target)) throw new Abort("load through unknown or uninitialized pointer '"+l.pointer()+"'"); vars.put(l.target(),heap.get(target)); }
                        case Ir.Store st -> { String target=pointerTargets.get(st.pointer()); if(target==null) throw new Abort("store through unknown pointer '"+st.pointer()+"'"); long value=eval(st.value(),vars); heap.put(target,value); vars.put(target,value); }
                        case Ir.HeapAddress a -> pointerTargets.put(a.pointer(), a.object());
                        case Ir.HeapField a -> throw new Abort("field-sensitive heap operation requires abstract execution");
                        case Ir.HeapIndex a -> throw new Abort("array heap operation requires abstract execution");
                        case Ir.HeapLoad a -> throw new Abort("field/array heap load requires abstract execution");
                        case Ir.HeapStore a -> throw new Abort("field/array heap store requires abstract execution");
                        case Ir.Allocate a -> throw new Abort("dynamic allocation requires abstract execution");
                        case Ir.Deallocate a -> throw new Abort("deallocation lifetime is not concretely modeled");
                        case Ir.Unsupported u -> throw new Abort("unsupported statement: " + u.text());
                    }
                }
                switch (b.term()) {
                    case Ir.Goto g -> cur = g.target();
                    case Ir.Branch br -> cur = eval(br.cond(), vars) != 0 ? br.thenBlock() : br.elseBlock();
                    case Ir.Return r -> {
                        Long res = r.value() == null ? null : eval(r.value(), vars);
                        Map<String, Long> out = new TreeMap<>(vars);
                        if (res != null) out.put("result", res);
                        return new Run(true, null, out, res, path, r.loc().line());
                    }
                }
            }
            return new Run(false, "step limit (" + MAX_BLOCKS + " blocks) exceeded", vars, null, path, 0);
        } catch (Abort a) {
            return new Run(false, a.getMessage(), vars, null, path, 0);
        } catch (ArithmeticException ae) {
            return new Run(false, "64-bit arithmetic overflow", vars, null, path, 0);
        }
    }

    public static long eval(Expr e, Map<String, Long> v) {
        return switch (e) {
            case Expr.Num n -> n.v();
            case Expr.Cast c -> castIntegral(eval(c.value(), v), c.targetType());
            case Expr.Var x -> {
                Long l = v.get(x.name());
                if (l == null) throw new Abort("read of uninitialized variable '" + x.name() + "'");
                yield l;
            }
            case Expr.Un u -> u.op().equals("-") ? Math.negateExact(eval(u.e(), v)) : (eval(u.e(), v) == 0 ? 1 : 0);
            case Expr.Bin b -> switch (b.op()) {
                case "&&" -> (eval(b.l(), v) != 0 && eval(b.r(), v) != 0) ? 1 : 0;
                case "||" -> (eval(b.l(), v) != 0 || eval(b.r(), v) != 0) ? 1 : 0;
                default -> {
                    long a = eval(b.l(), v), c = eval(b.r(), v);
                    yield switch (b.op()) {
                        case "+" -> Math.addExact(a, c);
                        case "-" -> Math.subtractExact(a, c);
                        case "*" -> Math.multiplyExact(a, c);
                        case "<" -> a < c ? 1 : 0;
                        case "<=" -> a <= c ? 1 : 0;
                        case ">" -> a > c ? 1 : 0;
                        case ">=" -> a >= c ? 1 : 0;
                        case "==" -> a == c ? 1 : 0;
                        default -> a != c ? 1 : 0;
                    };
                }
            };
        };
    }

    private static long castIntegral(long value, String targetSpelling) {
        var target = com.avntsd.lang.CppIntegerModel.lp64().resolve(targetSpelling)
                .orElseThrow(() -> new Abort("unsupported concrete integral cast target: " + targetSpelling));
        java.math.BigInteger converted = com.avntsd.lang.CppIntegerModel.lp64()
                .convertValue(java.math.BigInteger.valueOf(value), target);
        try { return converted.longValueExact(); }
        catch (ArithmeticException outOfCarrier) { throw new Abort("converted unsigned value exceeds the concrete signed-64 carrier"); }
    }

    /** Evaluates e; returns empty if it cannot be evaluated (uninitialized variable / overflow). */
    public static OptionalLong tryEval(Expr e, Map<String, Long> v) {
        try { return OptionalLong.of(eval(e, v)); }
        catch (Abort | ArithmeticException x) { return OptionalLong.empty(); }
    }
}
