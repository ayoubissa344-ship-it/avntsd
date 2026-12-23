package com.avntsd.contracts.analysis;

import com.avntsd.analysis.FunctionIndex;
import com.avntsd.analysis.InterproceduralAnalysis;
import com.avntsd.analysis.InterproceduralMemoryEffects;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Contract for canonical-symbol resolution across overloaded functions and summaries. */
public final class FunctionSymbolResolutionContract {
    private static int checks;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        Ir.Loc loc = new Ir.Loc(1, 1);
        Ir.Function pickInt = new Ir.Function("pick", List.of("value"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Assign("result", new Expr.Bin("+", new Expr.Var("value"), new Expr.Num(1)), loc)),
                        new Ir.Return(new Expr.Var("result"), loc))), loc, Map.of(), Ir.ValueType.unknown("int"), "_Z4picki", "external");
        Ir.Function pickLong = new Ir.Function("pick", List.of("value"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Assign("result", new Expr.Bin("+", new Expr.Var("value"), new Expr.Num(2)), loc)),
                        new Ir.Return(new Expr.Var("result"), loc))), loc, Map.of(), Ir.ValueType.unknown("long"), "_Z4pickl", "external");
        Ir.Function exactIntCaller = new Ir.Function("call_int", List.of("input"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Call("output", "pick", "_Z4picki", List.of(new Expr.Var("input")), loc)),
                        new Ir.Return(new Expr.Var("output"), loc))), loc, Map.of(), Ir.ValueType.unknown("int"), "_Z9call_inti", "external");
        Ir.Function exactLongCaller = new Ir.Function("call_long", List.of("input"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Call("output", "pick", "_Z4pickl", List.of(new Expr.Var("input")), loc)),
                        new Ir.Return(new Expr.Var("output"), loc))), loc, Map.of(), Ir.ValueType.unknown("long"), "_Z10call_longl", "external");
        Ir.Function legacyCaller = new Ir.Function("call_legacy", List.of("input"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Call("output", "pick", List.of(new Expr.Var("input")), loc)),
                        new Ir.Return(new Expr.Var("output"), loc))), loc, Map.of(), Ir.ValueType.unknown("int"), "_Z12call_legacyi", "external");
        Ir.Module module = new Ir.Module("symbol-keyed", "symbol-keyed.cpp",
                List.of(pickInt, pickLong, exactIntCaller, exactLongCaller, legacyCaller), "symbol-keyed.avir.json", "test-hash");

        FunctionIndex index = FunctionIndex.of(module);
        var exact = index.resolve(new Ir.Call("r", "pick", "_Z4picki", List.of(new Expr.Num(3)), loc));
        check(exact.resolved() && exact.function() == pickInt, "canonical symbol resolves the int overload");
        var legacy = index.resolve(new Ir.Call("r", "pick", List.of(new Expr.Num(3)), loc));
        check(legacy.status() == FunctionIndex.Status.AMBIGUOUS && legacy.candidates().size() == 2,
                "legacy display-name call must be ambiguous when overloads share the name");

        var analysis = InterproceduralAnalysis.analyze(module);
        check(analysis.summaries().get(pickInt.symbol()).complete(), "int overload summary is keyed by canonical symbol");
        check(analysis.summaries().get(pickLong.symbol()).complete(), "long overload summary is keyed by canonical symbol");
        check(analysis.summaries().get(exactIntCaller.symbol()).complete(), "int caller consumes the matching overload summary");
        check(analysis.summaries().get(exactLongCaller.symbol()).complete(), "long caller consumes the matching overload summary");
        check(!analysis.summaries().get(legacyCaller.symbol()).complete(), "ambiguous legacy caller gets no guessed summary");
        check(analysis.callGraph().edges().get(exactIntCaller.symbol()).contains(pickInt.symbol()), "int call graph edge targets int symbol");
        check(analysis.callGraph().edges().get(exactLongCaller.symbol()).contains(pickLong.symbol()), "long call graph edge targets long symbol");
        check(!analysis.callGraph().ambiguous().get(legacyCaller.symbol()).isEmpty(), "legacy overload call is explicitly ambiguous");

        Ir.ValueType pointer = Ir.ValueType.pointer("int *", "int");
        Ir.Function writeInt = new Ir.Function("touch", List.of("pointer"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Store("pointer", new Expr.Num(9), loc)), new Ir.Return(null, loc))),
                loc, Map.of("pointer", pointer), Ir.ValueType.unknown("void"), "_Z5touchPi", "external");
        Ir.Function readLong = new Ir.Function("touch", List.of("pointer"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Load("value", "pointer", loc)), new Ir.Return(null, loc))),
                loc, Map.of("pointer", pointer), Ir.ValueType.unknown("void"), "_Z5touchPl", "external");
        Ir.Function writeCaller = new Ir.Function("write_caller", List.of("p"), "entry", Map.of(
                "entry", new Ir.Block("entry", List.of(new Ir.Call(null, "touch", "_Z5touchPi", List.of(new Expr.Var("p")), loc)), new Ir.Return(null, loc))),
                loc, Map.of("p", pointer), Ir.ValueType.unknown("void"), "_Z12write_callerp", "external");
        Ir.Module memoryModule = new Ir.Module("overloaded-memory", "overloaded-memory.cpp",
                List.of(writeInt, readLong, writeCaller), "overloaded-memory.avir.json", "memory-hash");
        var memory = InterproceduralMemoryEffects.analyze(memoryModule);
        var callerMemory = memory.summaries().get(writeCaller.symbol());
        check(callerMemory.complete(), "memory summary resolves the intended pointer overload");
        check(callerMemory.effects().stream().anyMatch(effect -> effect.parameter().equals("p")
                        && effect.kind() == InterproceduralMemoryEffects.Kind.WRITE),
                "memory effects are propagated from the exact overload rather than display-name collision");

        System.out.println("FUNCTION SYMBOL RESOLUTION CONTRACT PASS: " + checks + " assertions");
    }
}
