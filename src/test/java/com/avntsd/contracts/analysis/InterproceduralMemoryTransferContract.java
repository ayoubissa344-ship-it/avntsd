package com.avntsd.contracts.analysis;

import com.avntsd.analysis.Absint;
import com.avntsd.analysis.Interval;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Verifies that complete nested memory summaries are consumed by the ordinary interval transfer. */
public final class InterproceduralMemoryTransferContract {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        Ir.Loc loc = new Ir.Loc(1, 1);
        Ir.ValueType intPointer = Ir.ValueType.pointer("int *", "int");
        Ir.ValueType recordPointer = Ir.ValueType.pointer("Record *", "Record");

        Ir.Function reader = new Ir.Function("read_only", List.of("p"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Load("discard", "p", loc)), new Ir.Return(null, loc))
        ), loc, Map.of("p", intPointer), Ir.ValueType.unknown("void"));
        Ir.Function readCaller = new Ir.Function("read_caller", List.of(), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.AddressOf("p", "slot", loc),
                        new Ir.Store("p", new Expr.Num(41), loc),
                        new Ir.Call(null, "read_only", List.of(new Expr.Var("p")), loc),
                        new Ir.Load("result_value", "p", loc)
                ), new Ir.Return(new Expr.Var("result_value"), loc))
        ), loc);
        Ir.Module readModule = new Ir.Module("read-effects", "read-effects.cpp", List.of(reader, readCaller), "read.avir", "hash");
        Interval afterRead = Absint.analyze(readModule, readCaller, null).returns().get("entry").get("result");
        check(afterRead.equals(Interval.of(41)), "complete read-only callee summary must preserve the caller's local memory fact");

        Ir.Function leaf = new Ir.Function("leaf_write", List.of("object"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.HeapField("member", "object", "length", false, loc),
                        new Ir.HeapStore("member", new Expr.Num(4), loc)
                ), new Ir.Return(null, loc))
        ), loc, Map.of("object", recordPointer), Ir.ValueType.unknown("void"));
        Ir.Function middle = new Ir.Function("middle_write", List.of("object"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.Call(null, "leaf_write", List.of(new Expr.Var("object")), loc)
                ), new Ir.Return(null, loc))
        ), loc, Map.of("object", recordPointer), Ir.ValueType.unknown("void"));
        Ir.Function writeCaller = new Ir.Function("write_caller", List.of(), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(
                        new Ir.HeapAddress("object", "record", loc),
                        new Ir.HeapField("member", "object", "length", false, loc),
                        new Ir.HeapStore("member", new Expr.Num(41), loc),
                        new Ir.Call(null, "middle_write", List.of(new Expr.Var("object")), loc),
                        new Ir.HeapLoad("result_value", "member", loc)
                ), new Ir.Return(new Expr.Var("result_value"), loc))
        ), loc);
        Ir.Module writeModule = new Ir.Module("write-effects", "write-effects.cpp", List.of(leaf, middle, writeCaller), "write.avir", "hash");
        Interval afterWrite = Absint.analyze(writeModule, writeCaller, null).returns().get("entry").get("result");
        check(afterWrite.equals(Interval.of(4)), "nested field write must replace the stale caller-side field value with the proven constant 4");

        Ir.Function globalReader = new Ir.Function("global_reader", List.of("p"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Assign("x", new Expr.Var("global_state"), loc)), new Ir.Return(null, loc))
        ), loc, Map.of("p", intPointer, "x", Ir.ValueType.integer("int", 32, true)), Ir.ValueType.unknown("void"));
        Ir.Module globalModule = new Ir.Module("global", "global.cpp", List.of(globalReader), "global.avir", "hash");
        check(!com.avntsd.analysis.InterproceduralMemoryEffects.analyze(globalModule).summaries().get("global_reader").complete(),
                "unmodeled global references must prevent a complete summary from being applied");
        System.out.println("INTERPROCEDURAL MEMORY TRANSFER CONTRACT PASS: " + checks + " assertions");
    }
}
