package com.avntsd.contracts.analysis;

import com.avntsd.analysis.InterproceduralMemoryEffects;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Checks nested may-effect propagation through pointer parameters and field paths. */
public final class InterproceduralMemoryEffectsContract {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        Ir.Loc loc = new Ir.Loc(1, 1);
        Ir.ValueType pointer = Ir.ValueType.pointer("int *", "int");
        Ir.ValueType recordPointer = Ir.ValueType.pointer("Record *", "Record");

        Ir.Function leaf = new Ir.Function("leaf_write", List.of("object"), "leaf", Map.of(
                "leaf", new Ir.Block("leaf", List.of(
                        new Ir.HeapField("member", "object", "length", false, loc),
                        new Ir.HeapStore("member", new Expr.Num(4), loc)
                ), new Ir.Return(null, loc))
        ), loc, Map.of("object", recordPointer), Ir.ValueType.unknown("void"));

        Ir.Function middle = new Ir.Function("middle", List.of("value"), "middle", Map.of(
                "middle", new Ir.Block("middle", List.of(
                        new Ir.PointerCopy("alias", "value", loc),
                        new Ir.Call(null, "leaf_write", List.of(new Expr.Var("alias")), loc)
                ), new Ir.Return(null, loc))
        ), loc, Map.of("value", recordPointer), Ir.ValueType.unknown("void"));

        Ir.Function root = new Ir.Function("root", List.of("argument"), "root", Map.of(
                "root", new Ir.Block("root", List.of(
                        new Ir.Call(null, "middle", List.of(new Expr.Var("argument")), loc)
                ), new Ir.Return(null, loc))
        ), loc, Map.of("argument", recordPointer), Ir.ValueType.unknown("void"));

        Ir.Function reader = new Ir.Function("reader", List.of("pointer"), "reader", Map.of(
                "reader", new Ir.Block("reader", List.of(new Ir.Load("loaded", "pointer", loc)), new Ir.Return(null, loc))
        ), loc, Map.of("pointer", pointer), Ir.ValueType.unknown("void"));

        Ir.Module module = new Ir.Module("memory-effects", "memory-effects.cpp",
                List.of(leaf, middle, root, reader), "memory-effects.avir.json", "test-hash");
        var result = InterproceduralMemoryEffects.analyze(module);
        var rootSummary = result.summaries().get("root");
        check(rootSummary.complete(), "acyclic nested call chain should produce a complete may-effect summary");
        check(rootSummary.effects().stream().anyMatch(e -> e.parameter().equals("argument")
                        && e.path().equals(".field(length)") && e.kind() == InterproceduralMemoryEffects.Kind.WRITE),
                "nested callee field write must be mapped back to the root formal parameter");
        check(result.summaries().get("reader").effects().stream()
                        .anyMatch(e -> e.parameter().equals("pointer") && e.kind() == InterproceduralMemoryEffects.Kind.READ),
                "direct pointer load must be summarized as a read effect");

        Ir.Function recursive = new Ir.Function("recursive", List.of("p"), "recursive", Map.of(
                "recursive", new Ir.Block("recursive", List.of(
                        new Ir.Store("p", new Expr.Num(1), loc),
                        new Ir.Call(null, "recursive", List.of(new Expr.Var("p")), loc)
                ), new Ir.Return(null, loc))
        ), loc, Map.of("p", pointer), Ir.ValueType.unknown("void"));
        var recursiveResult = InterproceduralMemoryEffects.analyze(new Ir.Module("rec", "rec.cpp",
                List.of(recursive), "rec.avir.json", "rec-hash"));
        check(!recursiveResult.summaries().get("recursive").complete(),
                "recursive memory effects must not be advertised as complete");
        check(recursiveResult.summaries().get("recursive").effects().stream()
                        .anyMatch(e -> e.parameter().equals("p") && e.kind() == InterproceduralMemoryEffects.Kind.WRITE),
                "direct effects remain visible even when recursion makes the summary incomplete");
        System.out.println("INTERPROCEDURAL MEMORY EFFECTS CONTRACT PASS: " + checks + " assertions");
    }
}
