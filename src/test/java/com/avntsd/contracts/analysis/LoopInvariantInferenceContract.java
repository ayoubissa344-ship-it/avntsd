package com.avntsd.contracts.analysis;

import com.avntsd.analysis.LoopInvariantInference;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/** Dependency-free executable contract for the automatic loop-candidate recognizer. */
public final class LoopInvariantInferenceContract {
    public static void main(String[] args) {
        Ir.Function canonical = function(1);
        List<LoopInvariantInference.Candidate> inferred = LoopInvariantInference.infer(canonical);
        require(inferred.size() == 1, "canonical loop should produce one candidate");
        var candidate = inferred.getFirst();
        require(candidate.inductionVariable().equals("i"), "induction variable");
        require(candidate.initialization().equals("0"), "initialization");
        require(candidate.bound().equals("10"), "bound");
        require(candidate.invariant().equals("i >= (0) && (0 >= (10) || i <= (10))"), "candidate expression accounts for a skipped loop");
        require(candidate.rationale().contains("remain unproved"), "must not claim proof");
        require(LoopInvariantInference.infer(function(2)).isEmpty(), "non-unit step must be rejected");
        require(LoopInvariantInference.infer(nonDominatingInitialization()).isEmpty(), "conditional initialization must not be accepted");
        var descending = LoopInvariantInference.infer(descendingLoop());
        require(descending.size()==1 && descending.getFirst().invariant().contains("i >= (0)"), "descending loop candidate");
        var reversed = LoopInvariantInference.infer(reversedGuardLoop());
        require(reversed.size()==1 && reversed.getFirst().bound().equals("10"), "reversed comparison normalization");
        System.out.println("LOOP INVARIANT INFERENCE CONTRACT PASS: 10 assertions");
    }

    private static Ir.Function function(long step) {
        Map<String, Ir.Block> blocks = new LinkedHashMap<>();
        blocks.put("b0", new Ir.Block("b0", List.of(new Ir.Assign("i", new Expr.Num(0), new Ir.Loc(1, 1))), new Ir.Goto("b1", new Ir.Loc(1, 1))));
        blocks.put("b1", new Ir.Block("b1", List.of(), new Ir.Branch(
                new Expr.Bin("<", new Expr.Var("i"), new Expr.Num(10)), "b2", "b3", new Ir.Loc(2, 1))));
        blocks.put("b2", new Ir.Block("b2", List.of(new Ir.Assign("i", new Expr.Bin("+", new Expr.Var("i"), new Expr.Num(step)), new Ir.Loc(3, 1))), new Ir.Goto("b1", new Ir.Loc(3, 1))));
        blocks.put("b3", new Ir.Block("b3", List.of(), new Ir.Return(new Expr.Var("i"), new Ir.Loc(4, 1))));
        return new Ir.Function("count", List.of(), "b0", blocks, new Ir.Loc(1, 1),
                Map.of("i", Ir.ValueType.integer("int", 32, true)), Ir.ValueType.integer("int", 32, true));
    }



    private static Ir.Function descendingLoop() {
        Map<String, Ir.Block> blocks = new LinkedHashMap<>();
        blocks.put("b0", new Ir.Block("b0", List.of(new Ir.Assign("i", new Expr.Num(10), new Ir.Loc(1,1))), new Ir.Goto("b1", new Ir.Loc(1,1))));
        blocks.put("b1", new Ir.Block("b1", List.of(), new Ir.Branch(new Expr.Bin(">",new Expr.Var("i"),new Expr.Num(0)),"b2","b3",new Ir.Loc(2,1))));
        blocks.put("b2", new Ir.Block("b2", List.of(new Ir.Assign("i",new Expr.Bin("-",new Expr.Var("i"),new Expr.Num(1)),new Ir.Loc(3,1))),new Ir.Goto("b1",new Ir.Loc(3,1))));
        blocks.put("b3", new Ir.Block("b3", List.of(),new Ir.Return(new Expr.Var("i"),new Ir.Loc(4,1))));
        return new Ir.Function("down",List.of(),"b0",blocks,new Ir.Loc(1,1),Map.of("i",Ir.ValueType.integer("int",32,true)),Ir.ValueType.integer("int",32,true));
    }

    private static Ir.Function reversedGuardLoop() {
        Map<String, Ir.Block> blocks = new LinkedHashMap<>();
        blocks.put("b0", new Ir.Block("b0", List.of(new Ir.Assign("i", new Expr.Num(0), new Ir.Loc(1,1))), new Ir.Goto("b1", new Ir.Loc(1,1))));
        blocks.put("b1", new Ir.Block("b1", List.of(), new Ir.Branch(new Expr.Bin(">",new Expr.Num(10),new Expr.Var("i")),"b2","b3",new Ir.Loc(2,1))));
        blocks.put("b2", new Ir.Block("b2", List.of(new Ir.Assign("i",new Expr.Bin("+",new Expr.Var("i"),new Expr.Num(1)),new Ir.Loc(3,1))),new Ir.Goto("b1",new Ir.Loc(3,1))));
        blocks.put("b3", new Ir.Block("b3", List.of(),new Ir.Return(new Expr.Var("i"),new Ir.Loc(4,1))));
        return new Ir.Function("reverse",List.of(),"b0",blocks,new Ir.Loc(1,1),Map.of("i",Ir.ValueType.integer("int",32,true)),Ir.ValueType.integer("int",32,true));
    }

    private static Ir.Function nonDominatingInitialization() {
        Map<String, Ir.Block> blocks = new LinkedHashMap<>();
        blocks.put("b0", new Ir.Block("b0", List.of(), new Ir.Branch(new Expr.Var("flag"), "b1", "b2", new Ir.Loc(1, 1))));
        blocks.put("b1", new Ir.Block("b1", List.of(new Ir.Assign("i", new Expr.Num(0), new Ir.Loc(2, 1))), new Ir.Goto("b2", new Ir.Loc(2, 1))));
        blocks.put("b2", new Ir.Block("b2", List.of(), new Ir.Branch(new Expr.Bin("<", new Expr.Var("i"), new Expr.Num(10)), "b3", "b4", new Ir.Loc(3, 1))));
        blocks.put("b3", new Ir.Block("b3", List.of(new Ir.Assign("i", new Expr.Bin("+", new Expr.Var("i"), new Expr.Num(1)), new Ir.Loc(4, 1))), new Ir.Goto("b2", new Ir.Loc(4, 1))));
        blocks.put("b4", new Ir.Block("b4", List.of(), new Ir.Return(new Expr.Var("i"), new Ir.Loc(5, 1))));
        return new Ir.Function("conditional_init", List.of("flag"), "b0", blocks, new Ir.Loc(1, 1),
                Map.of("flag", Ir.ValueType.integer("int", 32, true), "i", Ir.ValueType.integer("int", 32, true)),
                Ir.ValueType.integer("int", 32, true));
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
