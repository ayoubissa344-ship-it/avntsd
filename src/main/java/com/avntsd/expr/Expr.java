package com.avntsd.expr;

import java.util.*;

/** Expression AST shared by the rule language and the IR (integer-valued; booleans are 0/1 comparisons). */
public sealed interface Expr {
    record Num(long v) implements Expr {}
    /** Internal normalized cast inserted by the Clang-backed semantic pipeline. */
    record Cast(String targetType, Expr value) implements Expr {}
    record Var(String name) implements Expr {}
    record Un(String op, Expr e) implements Expr {}          // "-" or "!"
    record Bin(String op, Expr l, Expr r) implements Expr {} // + - * < <= > >= == != && ||

    static String show(Expr e) { return sh(e, true); }

    private static String sh(Expr e, boolean top) {
        return switch (e) {
            case Num n -> Long.toString(n.v());
            case Cast c -> "cast<" + c.targetType() + ">(" + sh(c.value(), true) + ")";
            case Var v -> v.name();
            case Un u -> u.op() + sh(u.e(), false);
            case Bin b -> {
                String s = sh(b.l(), false) + " " + b.op() + " " + sh(b.r(), false);
                yield top ? s : "(" + s + ")";
            }
        };
    }

    static Set<String> vars(Expr e) {
        Set<String> vs = new TreeSet<>();
        walk(e, vs, new TreeSet<>());
        return vs;
    }

    static Set<Long> consts(Expr e) {
        Set<Long> cs = new TreeSet<>();
        walk(e, new TreeSet<>(), cs);
        return cs;
    }

    private static void walk(Expr e, Set<String> vs, Set<Long> cs) {
        switch (e) {
            case Num n -> cs.add(n.v());
            case Cast c -> walk(c.value(), vs, cs);
            case Var v -> vs.add(v.name());
            case Un u -> walk(u.e(), vs, cs);
            case Bin b -> { walk(b.l(), vs, cs); walk(b.r(), vs, cs); }
        }
    }
}
