package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.*;

/**
 * Conservative candidate generator for canonical scalar induction loops.
 *
 * <p>This class does not prove an invariant. It recognizes a deliberately narrow shape:
 * one cyclic SCC with a conditional header, one strict upper-bound guard, one unit-step
 * increment, and one unique pre-loop initialization. Every result is explicitly marked
 * as a candidate and carries the structural assumptions that a proof backend must discharge.</p>
 */
public final class LoopInvariantInference {
    private LoopInvariantInference() {}

        public record Candidate(String headerBlock, String inductionVariable, String initialization,
                            String bound, String invariant, String updateBlock,
                            List<String> assumptions, String rationale) {
        public Candidate {
            assumptions = List.copyOf(assumptions);
        }
    }

    public static List<Candidate> infer(Ir.Function function) {
        Objects.requireNonNull(function);
        List<Set<String>> components = stronglyConnectedComponents(function);
        List<Candidate> out = new ArrayList<>();
        for (Set<String> component : components) {
            if (!isCyclic(component, function)) continue;
            Candidate candidate = inferComponent(function, component);
            if (candidate != null) out.add(candidate);
        }
        out.sort(Comparator.comparing(Candidate::headerBlock));
        return List.copyOf(out);
    }

    private static Candidate inferComponent(Ir.Function f, Set<String> component) {
        List<Map.Entry<String, Ir.Branch>> headers = new ArrayList<>();
        for (String id : component) {
            Ir.Term term = f.blocks().get(id).term();
            if (term instanceof Ir.Branch branch) {
                boolean thenInside = component.contains(branch.thenBlock());
                boolean elseInside = component.contains(branch.elseBlock());
                if (thenInside && !elseInside) headers.add(Map.entry(id, branch));
            }
        }
        if (headers.size() != 1) return null;
        var header = headers.getFirst();
        Expr guard = header.getValue().cond();
        if (!(guard instanceof Expr.Bin rawComparison)) return null;
        Expr.Bin comparison = normalizeComparison(rawComparison);
        if (comparison == null || !(comparison.l() instanceof Expr.Var induction)) return null;
        String variable = induction.name();
        if (!Collections.disjoint(Expr.vars(comparison.r()), modifiedVariables(f, component))) return null;

        List<String> updates = new ArrayList<>();
        int direction = 0;
        for (String id : component) {
            for (Ir.Stmt stmt : f.blocks().get(id).stmts()) {
                if (stmt instanceof Ir.Assign assign && assign.var().equals(variable)) {
                    int step = unitStep(assign.expr(), variable);
                    if (step == 0 || (direction != 0 && direction != step)) return null;
                    direction = step;
                    updates.add(id);
                } else if (stmt instanceof Ir.Load load && load.target().equals(variable)) {
                    return null;
                } else if (!(stmt instanceof Ir.Assign)) {
                    // Calls, memory effects, allocations, lifetime changes, and unknown statements
                    // may modify the induction variable through aliases or hidden effects.
                    return null;
                }
            }
        }
        if (updates.size() != 1 || direction == 0) return null;
        if ((comparison.op().equals("<") || comparison.op().equals("<=")) && direction < 0) return null;
        if ((comparison.op().equals(">") || comparison.op().equals(">=")) && direction > 0) return null;
        if (!Set.of("<", "<=", ">", ">=").contains(comparison.op())) return null;
        String updateBlock = updates.getFirst();

        List<Map.Entry<String, Expr>> initializers = new ArrayList<>();
        for (var entry : f.blocks().entrySet()) {
            if (component.contains(entry.getKey())) continue;
            for (Ir.Stmt stmt : entry.getValue().stmts()) {
                if (stmt instanceof Ir.Assign assign && assign.var().equals(variable))
                    initializers.add(Map.entry(entry.getKey(), assign.expr()));
            }
        }
        if (initializers.size() != 1) return null;
        Map.Entry<String, Expr> initializer = initializers.getFirst();
        if (!dominators(f).getOrDefault(header.getKey(), Set.of()).contains(initializer.getKey())) return null;
        Expr initial = initializer.getValue();
        if (!Collections.disjoint(Expr.vars(initial), componentVariables(f, component))) return null;

        String initText = Expr.show(initial);
        String boundText = Expr.show(comparison.r());
        String invariant;
        if (direction > 0 && comparison.op().equals("<"))
            invariant = variable + " >= (" + initText + ") && (" + initText + " >= (" + boundText + ") || " + variable + " <= (" + boundText + "))";
        else if (direction > 0)
            invariant = variable + " >= (" + initText + ") && (" + initText + " > (" + boundText + ") || " + variable + " <= (" + boundText + " + 1))";
        else if (comparison.op().equals(">"))
            invariant = variable + " <= (" + initText + ") && (" + initText + " <= (" + boundText + ") || " + variable + " >= (" + boundText + "))";
        else
            invariant = variable + " <= (" + initText + ") && (" + initText + " < (" + boundText + ") || " + variable + " >= (" + boundText + " - 1))";
        return new Candidate(header.getKey(), variable, initText, boundText, invariant, updateBlock,
                List.of("single cyclic SCC", "one conditional loop header", "normalized monotone comparison", "unit induction step in the matching direction",
                        "one pre-loop initialization that dominates the loop header", "no calls, memory writes, unsupported statements, or other induction-variable writes",
                        "candidate accounts for a skipped loop when the initial value does not satisfy the guard",
                        "bound and initializer are loop-invariant under the recognized scalar IR"),
                "Structural candidate only. Initiation, preservation, exit, integer-overflow, and path-feasibility obligations remain unproved.");
    }

    private static Expr.Bin normalizeComparison(Expr.Bin b) {
        if (b.l() instanceof Expr.Var) return b;
        if (b.r() instanceof Expr.Var v) {
            String op = switch (b.op()) { case ">" -> "<"; case ">=" -> "<="; case "<" -> ">"; case "<=" -> ">="; default -> b.op(); };
            return new Expr.Bin(op, new Expr.Var(v.name()), b.l());
        }
        return null;
    }

    private static int unitStep(Expr expression, String variable) {
        if (!(expression instanceof Expr.Bin b) || !(b.l() instanceof Expr.Var v) || !v.name().equals(variable)
                || !(b.r() instanceof Expr.Num n) || n.v() != 1) return 0;
        return b.op().equals("+") ? 1 : b.op().equals("-") ? -1 : 0;
    }

    private static Set<String> modifiedVariables(Ir.Function f, Set<String> component) {
        Set<String> modified = new HashSet<>();
        for (String id : component) for (Ir.Stmt stmt : f.blocks().get(id).stmts()) {
            if (stmt instanceof Ir.Assign a) modified.add(a.var());
            else if (stmt instanceof Ir.Load l) modified.add(l.target());
        }
        return modified;
    }

    private static Set<String> componentVariables(Ir.Function f, Set<String> component) {
        Set<String> vars = new HashSet<>();
        for (String id : component) {
            Ir.Block block = f.blocks().get(id);
            for (Ir.Stmt stmt : block.stmts()) {
                if (stmt instanceof Ir.Assign a) vars.addAll(Expr.vars(a.expr()));
                else if (stmt instanceof Ir.Load l) vars.add(l.pointer());
            }
            if (block.term() instanceof Ir.Branch b) vars.addAll(Expr.vars(b.cond()));
        }
        return vars;
    }


    private static Map<String, Set<String>> dominators(Ir.Function f) {
        Set<String> reachable = new LinkedHashSet<>();
        Deque<String> work = new ArrayDeque<>(); work.add(f.entry());
        while (!work.isEmpty()) {
            String id = work.removeFirst();
            if (!reachable.add(id)) continue;
            for (String successor : f.successors(id)) if (f.blocks().containsKey(successor)) work.addLast(successor);
        }
        Map<String, Set<String>> predecessors = new HashMap<>();
        for (String id : reachable) predecessors.put(id, new HashSet<>());
        for (String id : reachable) for (String successor : f.successors(id))
            if (reachable.contains(successor)) predecessors.get(successor).add(id);
        Map<String, Set<String>> dom = new HashMap<>();
        for (String id : reachable) dom.put(id, id.equals(f.entry()) ? new HashSet<>(Set.of(id)) : new HashSet<>(reachable));
        boolean changed;
        do {
            changed = false;
            for (String id : reachable) {
                if (id.equals(f.entry())) continue;
                Set<String> next = new HashSet<>(reachable);
                if (predecessors.get(id).isEmpty()) next.clear();
                else for (String predecessor : predecessors.get(id)) next.retainAll(dom.get(predecessor));
                next.add(id);
                if (!next.equals(dom.get(id))) { dom.put(id, next); changed = true; }
            }
        } while (changed);
        Map<String, Set<String>> frozen = new HashMap<>();
        dom.forEach((id, set) -> frozen.put(id, Set.copyOf(set)));
        return Map.copyOf(frozen);
    }

    private static boolean isCyclic(Set<String> component, Ir.Function f) {
        if (component.size() > 1) return true;
        String only = component.iterator().next();
        return f.successors(only).contains(only);
    }

    private static List<Set<String>> stronglyConnectedComponents(Ir.Function f) {
        Map<String, Integer> index = new HashMap<>(), low = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>(); Set<String> onStack = new HashSet<>();
        List<Set<String>> result = new ArrayList<>(); int[] next = {0};
        for (String id : f.blocks().keySet()) if (!index.containsKey(id))
            visit(id, f, index, low, stack, onStack, result, next);
        return result;
    }

    private static void visit(String id, Ir.Function f, Map<String, Integer> index, Map<String, Integer> low,
                              Deque<String> stack, Set<String> onStack, List<Set<String>> result, int[] next) {
        index.put(id, next[0]); low.put(id, next[0]++); stack.push(id); onStack.add(id);
        for (String successor : f.successors(id)) {
            if (!f.blocks().containsKey(successor)) continue;
            if (!index.containsKey(successor)) {
                visit(successor, f, index, low, stack, onStack, result, next);
                low.put(id, Math.min(low.get(id), low.get(successor)));
            } else if (onStack.contains(successor)) low.put(id, Math.min(low.get(id), index.get(successor)));
        }
        if (low.get(id).equals(index.get(id))) {
            Set<String> component = new TreeSet<>(); String member;
            do { member = stack.pop(); onStack.remove(member); component.add(member); } while (!member.equals(id));
            result.add(Collections.unmodifiableSet(component));
        }
    }
}
