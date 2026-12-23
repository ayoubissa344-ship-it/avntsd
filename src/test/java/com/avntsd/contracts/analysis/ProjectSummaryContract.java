package com.avntsd.contracts.analysis;

import com.avntsd.analysis.InterproceduralAnalysis;
import com.avntsd.analysis.InterproceduralMemoryEffects;
import com.avntsd.analysis.ProjectFunctionIndex;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Project-level contracts for cross-translation-unit scalar and pointer-effect summaries. */
public final class ProjectSummaryContract {
    private static int checks;
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        checks++;
    }

    private static Ir.Function scalar(String name, String symbol, String param, Ir.Stmt statement, Expr returned) {
        Ir.Loc loc = new Ir.Loc(1, 1);
        List<Ir.Stmt> statements = statement == null ? List.of() : List.of(statement);
        return new Ir.Function(name, List.of(param), "entry", Map.of("entry",
                new Ir.Block("entry", statements, new Ir.Return(returned, loc))), loc,
                Map.of(), Ir.ValueType.unknown("int"), symbol, "external");
    }

    public static void main(String[] args) {
        Ir.Loc loc = new Ir.Loc(1, 1);
        Ir.Function callee = scalar("transform", "_Z9transformi", "value",
                new Ir.Assign("result", new Expr.Bin("+", new Expr.Var("value"), new Expr.Num(5)), loc),
                new Expr.Var("result"));
        Ir.Function caller = scalar("caller", "_Z6calleri", "input",
                new Ir.Call("intermediate", "transform", "_Z9transformi", List.of(new Expr.Var("input")), loc),
                new Expr.Bin("+", new Expr.Var("intermediate"), new Expr.Num(3)));
        Ir.Module first = new Ir.Module("first", "/project/a.cpp", List.of(caller), "a.avir", "a");
        Ir.Module second = new Ir.Module("second", "/project/b.cpp", List.of(callee), "b.avir", "b");
        ProjectFunctionIndex index = new ProjectFunctionIndex(List.of(first, second));
        check(index.resolve(new Ir.Call("x", "transform", "_Z9transformi", List.of(new Expr.Num(2)), loc)).resolved(),
                "project index resolves a cross-translation-unit canonical symbol");

        var projectScalar = InterproceduralAnalysis.analyzeProject(List.of(first, second));
        String callerId = ProjectFunctionIndex.identity(first, caller);
        var callerSummary = projectScalar.summaries().get(callerId);
        check(callerSummary != null && callerSummary.complete(), "caller summary substitutes the uniquely resolved cross-TU callee");
        check(callerSummary.returnExpression() != null && Expr.vars(callerSummary.returnExpression()).contains("input"),
                "substituted project summary retains the caller input variable");

        Ir.ValueType pointer = Ir.ValueType.pointer("int *", "int");
        Ir.Function touch = new Ir.Function("touch", List.of("pointer"), "entry", Map.of("entry",
                new Ir.Block("entry", List.of(new Ir.Store("pointer", new Expr.Num(7), loc)), new Ir.Return(null, loc))),
                loc, Map.of("pointer", pointer), Ir.ValueType.unknown("void"), "_Z5touchPi", "external");
        Ir.Function memoryCaller = new Ir.Function("memory_caller", List.of("p"), "entry", Map.of("entry",
                new Ir.Block("entry", List.of(new Ir.Call(null, "touch", "_Z5touchPi", List.of(new Expr.Var("p")), loc)), new Ir.Return(null, loc))),
                loc, Map.of("p", pointer), Ir.ValueType.unknown("void"), "_Z13memory_callerp", "external");
        Ir.Module memoryA = new Ir.Module("memory-a", "/project/memory_a.cpp", List.of(memoryCaller), "ma.avir", "ma");
        Ir.Module memoryB = new Ir.Module("memory-b", "/project/memory_b.cpp", List.of(touch), "mb.avir", "mb");
        var memory = InterproceduralMemoryEffects.analyzeProject(List.of(memoryA, memoryB));
        var memorySummary = memory.summaries().get(ProjectFunctionIndex.identity(memoryA, memoryCaller));
        check(memorySummary != null && memorySummary.complete(), "cross-TU memory caller summary remains complete for supported straight-line transfer");
        check(memorySummary.effects().stream().anyMatch(effect -> effect.parameter().equals("p")
                        && effect.kind() == InterproceduralMemoryEffects.Kind.WRITE),
                "cross-TU write effect is substituted to the caller pointer parameter");

        Ir.Function conflicting = scalar("transform", "_Z9transformi", "value",
                new Ir.Assign("result", new Expr.Bin("-", new Expr.Var("value"), new Expr.Num(1)), loc),
                new Expr.Var("result"));
        Ir.Module third = new Ir.Module("third", "/project/c.cpp", List.of(conflicting), "c.avir", "c");
        var ambiguous = InterproceduralAnalysis.analyzeProject(List.of(first, second, third));
        var ambiguousCaller = ambiguous.summaries().get(callerId);
        check(ambiguousCaller != null && !ambiguousCaller.complete()
                        && ambiguousCaller.reason().contains("multiple project definitions"),
                "duplicate project canonical definitions prevent scalar summary substitution");

        Ir.Function conflictingTouch = new Ir.Function("touch", List.of("pointer"), "entry", Map.of("entry",
                new Ir.Block("entry", List.of(new Ir.Store("pointer", new Expr.Num(9), loc)), new Ir.Return(null, loc))),
                loc, Map.of("pointer", pointer), Ir.ValueType.unknown("void"), "_Z5touchPi", "external");
        Ir.Module memoryC = new Ir.Module("memory-c", "/project/memory_c.cpp", List.of(conflictingTouch), "mc.avir", "mc");
        var ambiguousMemory = InterproceduralMemoryEffects.analyzeProject(List.of(memoryA, memoryB, memoryC));
        var ambiguousMemoryCaller = ambiguousMemory.summaries().get(ProjectFunctionIndex.identity(memoryA, memoryCaller));
        check(ambiguousMemoryCaller != null && !ambiguousMemoryCaller.complete(),
                "ambiguous cross-TU memory callee keeps caller summary incomplete");
        check(ambiguousMemoryCaller.effects().stream().anyMatch(effect -> effect.parameter().equals("p")
                        && effect.kind() == InterproceduralMemoryEffects.Kind.UNKNOWN),
                "ambiguous cross-TU pointer call contributes UNKNOWN instead of a guessed effect");

        System.out.println("PROJECT SUMMARY CONTRACT PASS: " + checks + " assertions");
    }
}
