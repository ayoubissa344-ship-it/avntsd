package com.avntsd.contracts.analysis;

import com.avntsd.analysis.Absint;
import com.avntsd.analysis.Interval;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Verifies that pointer and local-memory facts participate in the ordinary interval-analysis state. */
public final class AbstractInterpretationMemoryContract {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        Ir.Loc loc = new Ir.Loc(1, 1);
        Ir.Function roundTrip = new Ir.Function("memory_round_trip", List.of(), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.AddressOf("p", "local_value", loc),
                        new Ir.PointerCopy("alias", "p", loc),
                        new Ir.Store("p", new Expr.Num(41), loc),
                        new Ir.Load("loaded", "alias", loc)
                ), new Ir.Return(new Expr.Var("loaded"), loc))
        ), loc);
        Absint.Analysis analysis = Absint.analyze(roundTrip, null);
        Interval result = analysis.returns().get("entry").get("result");
        check(result.equals(Interval.of(41)), "ordinary abstract interpretation must load a value stored through an alias");
        check(analysis.returns().get("entry").heap().load("p").atoms().size() == 1,
                "return state must retain the same local memory facts");

        Ir.Function branchJoin = new Ir.Function("memory_join", List.of("condition"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.AddressOf("p", "slot", loc)),
                        new Ir.Branch(new Expr.Var("condition"), "left", "right", loc)),
                "left", new Ir.Block("left", List.of(new Ir.Store("p", new Expr.Num(10), loc)), new Ir.Goto("join", loc)),
                "right", new Ir.Block("right", List.of(new Ir.Store("p", new Expr.Num(20), loc)), new Ir.Goto("join", loc)),
                "join", new Ir.Block("join", List.of(new Ir.Load("value", "p", loc)), new Ir.Return(new Expr.Var("value"), loc))
        ), loc);
        Absint.Analysis joined = Absint.analyze(branchJoin, null);
        Interval merged = joined.returns().get("join").get("result");
        check(merged.lo() == 10 && merged.hi() == 20 && !merged.opaque(),
                "memory values from both predecessor paths must join without being discarded");

        Ir.Function unknownEffect = new Ir.Function("unknown_effect", List.of(), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.AddressOf("p", "slot", loc),
                        new Ir.Store("p", new Expr.Num(7), loc),
                        new Ir.Call(null, "external_mutator", List.of(), loc),
                        new Ir.Load("value", "p", loc)
                ), new Ir.Return(new Expr.Var("value"), loc))
        ), loc);
        Interval afterCall = Absint.analyze(unknownEffect, null).returns().get("entry").get("result");
        check(afterCall.opaque(), "unresolved external call must invalidate memory precision");

        Ir.Function unprovenIndex = new Ir.Function("unproven_index", List.of(), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.HeapAddress("base", "array", loc),
                        new Ir.HeapIndex("element", "base", 0, false, loc),
                        new Ir.HeapStore("element", new Expr.Num(99), loc),
                        new Ir.HeapLoad("loaded", "element", loc)
                ), new Ir.Return(new Expr.Var("loaded"), loc))
        ), loc);
        Interval unproven = Absint.analyze(unprovenIndex, null).returns().get("entry").get("result");
        check(unproven.opaque(), "constant index without a bounds proof must not become a precise memory cell");
        System.out.println("ABSTRACT INTERPRETATION MEMORY CONTRACT PASS: " + checks + " assertions");
    }
}
