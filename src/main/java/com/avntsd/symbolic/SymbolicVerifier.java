package com.avntsd.symbolic;

import com.avntsd.expr.Expr;
import com.avntsd.expr.ExprParser;
import com.avntsd.ir.Ir;
import com.avntsd.analysis.InterproceduralAnalysis;
import com.avntsd.rules.Rule;
import com.avntsd.semantic.TypedSmtLib;
import com.avntsd.semantic.AbstractHeap;
import java.util.*;
import com.avntsd.solver.SmtLib;
import com.avntsd.solver.SolverBackend;
import com.avntsd.solver.SolverRegistry;
import com.avntsd.solver.SolverResult;
import com.avntsd.solver.SolverStatus;

/**
 * Bounded path-sensitive symbolic verification for the IR subset.
 * Paths containing calls/unsupported statements, uninitialized reads, cycles,
 * or path-budget exhaustion are never used to claim a proof.
 */
public final class SymbolicVerifier {
    private SymbolicVerifier() {}
    private static final int MAX_PATHS = 256;
    private static final int MAX_DEPTH = 512;

    public enum Status { VIOLATION, VERIFIED, INCONCLUSIVE }
    public record SolverQuery(String phase, String path, String status, String smt) {}
    public record Result(Status status, String solverStatus, String classification, String message,
                         String function, String ruleId, int line, List<String> path,
                         String counterexampleModel, String smtQuery, int pathsChecked,
                         boolean explorationComplete, long solverTimeMs, String solverVersion,
                         List<String> assumptions, List<SolverQuery> solverQueries) {}

    private record State(String block, Map<String, Expr> env, Set<String> assigned,
                         Map<String, Set<String>> pointerTargets, Map<String, Expr> heap, AbstractHeap.State abstractHeap, List<Expr> evaluated,
                         List<Expr> conditions, List<String> path, Set<String> visited,
                         boolean opaque, String opaqueReason) {}
    private record ReturnPath(Map<String, Expr> env, Set<String> assigned, List<Expr> conditions,
                              List<String> path, boolean opaque, String opaqueReason, int line,
                              Expr returnValue, List<Expr> evaluated) {}
    private static final class Exploration {
        final List<ReturnPath> returns = new ArrayList<>();
        boolean complete = true;
        String incompleteReason = null;
    }

    private static final List<String> ASSUMPTIONS = List.of(
        "Clang-typed source functions use the LP64 QF_BV path for the supported integral expression subset; legacy hand-authored IR uses SMT mathematical integers.",
        "The LP64 profile assumes the selected target ABI and plain-char signedness; other ABIs or unrepresented conversions are INCONCLUSIVE.",
        "The verified object is the normalized avntSD IR; frontend lowering fidelity and excluded C++ constructs remain external assumptions.",
        "The AbstractHeap state models local addresses, pointer copies, derived field/array paths, allocation-site summaries, and scalar heap loads/stores. Symbolic loads require one known stored expression. Dynamic allocation sites remain summaries; deallocation invalidates lifetime facts and makes the path INCONCLUSIVE. Pointer arithmetic, globals, full object construction/destruction, and external pointer effects remain outside the supported profile.",
        "Legacy mathematical-integer IR may use complete acyclic scalar summaries. Typed source calls may use only acyclic, side-effect-free scalar summaries with explicit argument and return conversions; other calls remain INCONCLUSIVE.",
        "Loops/cycles are not summarized. Encountering a cycle makes path exploration incomplete.",
        "Only the selected rule is checked. VERIFIED does not establish whole-program correctness.");

    /** Verifies with a Z3 executable; shorthand for {@link #verify(Ir.Module, Ir.Function, Rule, SolverBackend)}. */
    public static Result verify(Ir.Module module, Ir.Function function, Rule rule,
                                String z3Executable, long timeoutMs) {
        return verify(module, function, rule, SolverRegistry.create(z3Executable, timeoutMs));
    }

    /** Verifies with any registered {@link SolverBackend}. */
    public static Result verify(Ir.Module module, Ir.Function function, Rule rule, SolverBackend solver) {
        return verify(module, function, rule, solver, InterproceduralAnalysis.analyze(module).summaries());
    }

    /** Verifies with a Z3 executable and precomputed same-module scalar call summaries. */
    public static Result verify(Ir.Module module, Ir.Function function, Rule rule,
                                String z3Executable, long timeoutMs,
                                Map<String, InterproceduralAnalysis.Summary> summaries) {
        return verify(module, function, rule, SolverRegistry.create(z3Executable, timeoutMs), summaries);
    }

    /** Verify with conservative, precomputed same-module scalar call summaries. */
    public static Result verify(Ir.Module module, Ir.Function function, Rule rule,
                                SolverBackend solver,
                                Map<String, InterproceduralAnalysis.Summary> summaries) {
        Objects.requireNonNull(solver, "solver");
        long timeoutMs = solver.timeoutMs();
        Objects.requireNonNull(summaries, "summaries");
        if (isTyped(function))
            return verifyTyped(module, function, rule, solver);
        Set<String> params = new HashSet<>(function.params());
        Map<String, Expr> initial = new TreeMap<>();
        for (String v : function.variables()) initial.put(v, new Expr.Var(v));
        List<SolverQuery> solverQueries = new ArrayList<>();
        long priorSolverTime = 0;
        String priorSolverVersion = "unavailable";

        if (rule.when() != null) {
            Set<String> bad = new TreeSet<>(Expr.vars(rule.when())); bad.removeAll(params);
            if (!bad.isEmpty()) return inconclusive(function, rule,
                "WHEN references non-parameter state at function entry: " + bad,
                "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0);
        }
        if (rule.when() != null) {
            String preSmt = SmtLib.expression(SmtLib.asBoolean(rule.when()));
            SolverResult pre = solver.check(Expr.vars(rule.when()), preSmt, false);
            solverQueries.add(new SolverQuery("WHEN_FEASIBILITY", "entry", pre.status().name(), preSmt));
            priorSolverTime += pre.elapsedMs();
            priorSolverVersion = pre.solverVersion();
            if (pre.status() == SolverStatus.UNSAT)
                return new Result(Status.INCONCLUSIVE, "UNSAT_PRECONDITION", "INCOMPLETE_ANALYSIS",
                    "WHEN precondition is unsatisfiable; verification would be vacuous.", function.name(), rule.id(),
                    function.loc().line(), List.of("entry"), null, preSmt, 0, true, pre.elapsedMs(),
                    pre.solverVersion(), ASSUMPTIONS, List.copyOf(solverQueries));
            if (pre.status() != SolverStatus.SAT)
                return new Result(Status.INCONCLUSIVE, pre.status().name(), "INCOMPLETE_ANALYSIS",
                    "Could not establish satisfiability of WHEN precondition: " + pre.status(), function.name(), rule.id(),
                    function.loc().line(), List.of("entry"), null, preSmt,
                    0, true, pre.elapsedMs(), pre.solverVersion(), ASSUMPTIONS, List.copyOf(solverQueries));
        }

        if (rule.at().equals("entry")) {
            Set<String> bad = new TreeSet<>(Expr.vars(rule.require())); bad.removeAll(params);
            if (!bad.isEmpty()) return inconclusive(function, rule,
                "Entry property references values not available at function entry: " + bad,
                "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0, solverQueries);
            Expr pre = rule.when() == null ? new Expr.Num(1) : rule.when();
            Expr req = SmtLib.asBoolean(rule.require());
            return checkSingle(function, rule, solver,
                and(List.of(pre, not(req))), "ENTRY_PROPERTY", List.of("entry"), function.loc().line(),
                solverQueries, priorSolverTime, priorSolverVersion);
        }

        Exploration ex = new Exploration();
        State start = new State(function.entry(), new TreeMap<>(initial), new TreeSet<>(params),
                new TreeMap<>(), new TreeMap<>(), AbstractHeap.State.empty(), new ArrayList<>(),
                rule.when() == null ? new ArrayList<>() : new ArrayList<>(List.of(SmtLib.asBoolean(rule.when()))),
                new ArrayList<>(), new TreeSet<>(), false, null);
        walk(function, start, ex, rule, summaries, Map.of());
        if (ex.returns.isEmpty())
            return inconclusive(function, rule,
                ex.incompleteReason == null ? "No return path could be analyzed." : ex.incompleteReason,
                "NOT_RUN", List.of(), null, 0, ex.complete, 0, "unavailable", 0, solverQueries);

        long time = priorSolverTime; String solverVersion = priorSolverVersion;
        boolean allProved = ex.complete; String firstUnknown = null; String firstUnknownStatus = "PARTIAL_OR_UNKNOWN";
        String lastSmt = null; List<String> lastPath = List.of(); int lastLine = function.loc().line();
        List<String> pathEvidence = new ArrayList<>();
        int feasibleReturns = 0;
        for (ReturnPath rp : ex.returns) {
            if (rp.opaque()) {
                allProved = false; pathEvidence.add(String.join(" -> ", rp.path()) + " => INCONCLUSIVE: " + rp.opaqueReason());
                if (firstUnknown == null) firstUnknown = rp.opaqueReason(); continue;
            }
            if (rp.returnValue() == null && Expr.vars(rule.require()).contains("result")) {
                allProved = false; pathEvidence.add(String.join(" -> ", rp.path()) + " => INCONCLUSIVE: missing result");
                if (firstUnknown == null) firstUnknown = "rule references result but this return has no value"; continue;
            }
            Map<String, Expr> env = new TreeMap<>(rp.env());
            if (rp.returnValue() != null) env.put("result", rp.returnValue());
            Expr property = SmtLib.asBoolean(SmtLib.substitute(rule.require(), env));
            Set<String> reads = new TreeSet<>(Expr.vars(property));
            reads.removeAll(rp.assigned());
            if (!reads.isEmpty()) { allProved = false; pathEvidence.add(String.join(" -> ", rp.path()) + " => INCONCLUSIVE: undefined reads " + reads);
                if (firstUnknown == null) firstUnknown = "read-before-definition or unmodeled state at return: " + reads; continue; }
            List<Expr> constraints = new ArrayList<>(rp.conditions());
            constraints.add(not(property));
            Expr queryExpr = and(constraints);
            Set<String> variables = Expr.vars(queryExpr);
            lastSmt = SmtLib.expression(queryExpr); lastPath = rp.path(); lastLine = rp.line();
            Expr reachExpr = and(rp.conditions());
            String reachSmt = SmtLib.expression(reachExpr);
            SolverResult reach = solver.check(Expr.vars(reachExpr), reachSmt, false);
            solverQueries.add(new SolverQuery("PATH_FEASIBILITY", String.join(" -> ", rp.path()), reach.status().name(), reachSmt));
            time += reach.elapsedMs(); solverVersion = reach.solverVersion();
            if (reach.status() == SolverStatus.UNSAT) { pathEvidence.add(String.join(" -> ", rp.path()) + " => INFEASIBLE (path constraints UNSAT)"); continue; }
            if (reach.status() != SolverStatus.SAT) {
                allProved = false; pathEvidence.add(String.join(" -> ", rp.path()) + " => INCONCLUSIVE path feasibility: " + reach.status());
                if (firstUnknown == null) { firstUnknown = "Could not establish path feasibility: " + reach.status(); firstUnknownStatus = reach.status().name(); } continue;
            }
            feasibleReturns++;
            SolverResult sr = solver.check(variables, lastSmt, true);
            solverQueries.add(new SolverQuery("PROPERTY_COUNTEREXAMPLE", String.join(" -> ", rp.path()), sr.status().name(), lastSmt));
            time += sr.elapsedMs(); solverVersion = sr.solverVersion();
            if (sr.status() == SolverStatus.SAT) {
                return new Result(Status.VIOLATION, "SAT", "SMT_COUNTEREXAMPLE",
                    "Z3 found a satisfying path condition under which the required property is false.",
                    function.name(), rule.id(), rp.line(), rp.path(), sr.model(), lastSmt,
                    ex.returns.size(), ex.complete, time, solverVersion, ASSUMPTIONS, List.copyOf(solverQueries));
            }
            if (sr.status() == SolverStatus.UNSAT) {
                pathEvidence.add(String.join(" -> ", rp.path()) + " => VIOLATION QUERY UNSAT");
            } else {
                allProved = false; pathEvidence.add(String.join(" -> ", rp.path()) + " => INCONCLUSIVE property query: " + sr.status());
                if (firstUnknown == null) { firstUnknown = "Z3 returned " + sr.status() + " for path " + rp.path(); firstUnknownStatus = sr.status().name(); }
            }
        }
        if (allProved && feasibleReturns > 0)
            return new Result(Status.VERIFIED, "UNSAT_ALL_PATHS", "SMT_PROOF",
                "The negation of the required property is UNSAT on every explored feasible return path.",
                function.name(), rule.id(), function.loc().line(), pathEvidence,
                null, null, ex.returns.size(), true, time, solverVersion, ASSUMPTIONS, List.copyOf(solverQueries));
        String message = firstUnknown == null ? (ex.incompleteReason == null ? "Not every return path was proved." : ex.incompleteReason) : firstUnknown;
        return new Result(Status.INCONCLUSIVE, firstUnknownStatus, "INCOMPLETE_ANALYSIS", message,
            function.name(), rule.id(), lastLine, pathEvidence.isEmpty() ? lastPath : pathEvidence, null, lastSmt, ex.returns.size(), ex.complete, time, solverVersion, ASSUMPTIONS, List.copyOf(solverQueries));
    }

    /** Fixed-width symbolic verification for Clang-derived typed IR. */
    private static Result verifyTyped(Ir.Module module, Ir.Function function, Rule rule,
                                      SolverBackend solver) {
        long timeoutMs = solver.timeoutMs();
        Set<String> params = new TreeSet<>(function.params());
        // Declared outside the try block so that every return, including a late encoding rejection, reports it.
        List<SolverQuery> queries = new ArrayList<>();
        try {
            if (function.returnType().kind() != Ir.TypeKind.INTEGER)
                return inconclusive(function, rule, "typed verification requires a supported integral return type", "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0);
            for (String param : params) {
                Ir.ValueType t = function.variableTypes().get(param);
                if (t == null || (!t.isInteger() && !t.isPointer()))
                    return inconclusive(function, rule, "missing or unsupported type metadata for parameter '" + param + "'", "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0);
            }
            if (rule.when() != null) {
                Set<String> bad = new TreeSet<>(Expr.vars(rule.when())); bad.removeAll(params);
                if (!bad.isEmpty()) return inconclusive(function, rule, "WHEN references non-parameter state at entry: " + bad, "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0);
                TypedSmtLib.Context preContext = new TypedSmtLib.Context(function.variableTypes(), function.returnType());
                String pre = preContext.booleanExpression(rule.when());
                if (preContext.overflowCount() > 0)
                    return inconclusive(function, rule, "WHEN expression may itself have signed overflow; constrain the precondition to defined expressions", "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0);
                String smt = preContext.script(List.of(pre), false, timeoutMs, false);
                SolverResult feasibility = solver.checkScript(smt);
                queries.add(new SolverQuery("WHEN_FEASIBILITY", "entry", feasibility.status().name(), smt));
                if (feasibility.status() == SolverStatus.UNSAT)
                    return new Result(Status.INCONCLUSIVE, "UNSAT_PRECONDITION", "INCOMPLETE_ANALYSIS", "WHEN precondition is unsatisfiable; verification would be vacuous.", function.name(), rule.id(), function.loc().line(), List.of("entry"), null, smt, 0, true, feasibility.elapsedMs(), feasibility.solverVersion(), ASSUMPTIONS, List.copyOf(queries));
                if (feasibility.status() != SolverStatus.SAT)
                    return inconclusive(function, rule, "could not establish typed WHEN feasibility: " + feasibility.status(), feasibility.status().name(), List.of("entry"), null, 0, true, feasibility.elapsedMs(), feasibility.solverVersion(), 0, queries);
            }
            if (rule.at().equals("entry")) {
                TypedSmtLib.Context context = new TypedSmtLib.Context(function.variableTypes(), function.returnType());
                List<String> assertions = new ArrayList<>();
                if (rule.when() != null) assertions.add(context.booleanExpression(rule.when()));
                String property = context.booleanExpression(rule.require());
                assertions.add("(not " + property + ")");
                String smt = context.script(assertions, true, timeoutMs, true);
                SolverResult sr = solver.checkScript(smt);
                return typedSingleResult(function, rule, sr, smt, "ENTRY_PROPERTY", List.of("entry"), queries);
            }
            Map<String, Expr> initial = new TreeMap<>();
            for (String variable : function.variables()) initial.put(variable, new Expr.Var(variable));
            List<Expr> initialConditions = new ArrayList<>();
            if (rule.when() != null) initialConditions.add(SmtLib.asBoolean(rule.when()));
            Exploration exploration = new Exploration();
            State start = new State(function.entry(), initial, new TreeSet<>(params), new TreeMap<>(), new TreeMap<>(), AbstractHeap.State.empty(), new ArrayList<>(), initialConditions, new ArrayList<>(), new TreeSet<>(), false, null);
            Map<String, TypedSummary> typedSummaries = buildTypedSummaries(module);
            walk(function, start, exploration, rule, Map.of(), typedSummaries);
            if (exploration.returns.isEmpty())
                return inconclusive(function, rule, exploration.incompleteReason == null ? "no return path could be analyzed" : exploration.incompleteReason, "NOT_RUN", List.of(), null, 0, exploration.complete, 0, "unavailable", 0, queries);

            long totalTime = 0; String solverVersion = "unavailable"; boolean allProved = exploration.complete;
            String unknown = null; String lastSmt = null; List<String> evidence = new ArrayList<>(); int feasible = 0;
            for (ReturnPath path : exploration.returns) {
                if (path.opaque()) { allProved = false; if (unknown == null) unknown = path.opaqueReason(); evidence.add(String.join(" -> ", path.path()) + " => INCONCLUSIVE: " + path.opaqueReason()); continue; }
                Map<String, Expr> env = new TreeMap<>(path.env());
                if (path.returnValue() != null) env.put("result", path.returnValue());
                Expr propertyExpr = SmtLib.substitute(rule.require(), env);
                Set<String> unresolved = new TreeSet<>(Expr.vars(propertyExpr));
                unresolved.removeAll(params);
                if (!unresolved.isEmpty()) { allProved = false; if (unknown == null) unknown = "rule reads state that is not modeled at return: " + unresolved; continue; }
                TypedSmtLib.Context context = new TypedSmtLib.Context(function.variableTypes(), function.returnType());
                for (Expr operation : path.evaluated()) context.encode(operation);
                List<String> pathTerms = new ArrayList<>();
                for (Expr condition : path.conditions()) pathTerms.add(context.booleanExpression(condition));
                int programOverflowCount = context.overflowCount();
                String pathSmt = context.script(pathTerms, false, timeoutMs, false);
                SolverResult reach = solver.checkScript(pathSmt);
                queries.add(new SolverQuery("PATH_FEASIBILITY", String.join(" -> ", path.path()), reach.status().name(), pathSmt));
                totalTime += reach.elapsedMs(); solverVersion = reach.solverVersion();
                if (reach.status() == SolverStatus.UNSAT) { evidence.add(String.join(" -> ", path.path()) + " => infeasible path"); continue; }
                if (reach.status() != SolverStatus.SAT) { allProved = false; if (unknown == null) unknown = "path feasibility is " + reach.status(); continue; }
                feasible++;
                if (programOverflowCount > 0) {
                    String overflowSmt = context.overflowScript(pathTerms, timeoutMs, programOverflowCount);
                    SolverResult ub = solver.checkScript(overflowSmt);
                    queries.add(new SolverQuery("SIGNED_OVERFLOW", String.join(" -> ", path.path()), ub.status().name(), overflowSmt));
                    totalTime += ub.elapsedMs(); solverVersion = ub.solverVersion();
                    if (ub.status() == SolverStatus.SAT)
                        return new Result(Status.VIOLATION, "SAT", "CPP_UNDEFINED_BEHAVIOR", "A feasible execution reaches signed integer overflow in the modeled source expression.", function.name(), rule.id(), path.line(), path.path(), ub.model(), overflowSmt, exploration.returns.size(), exploration.complete, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
                    if (ub.status() != SolverStatus.UNSAT) { allProved = false; if (unknown == null) unknown = "could not discharge signed-overflow obligations: " + ub.status(); continue; }
                }
                String property = context.booleanExpression(propertyExpr);
                List<String> counterexample = new ArrayList<>(pathTerms); counterexample.add("(not " + property + ")");
                lastSmt = context.script(counterexample, true, timeoutMs, true, programOverflowCount);
                SolverResult sr = solver.checkScript(lastSmt);
                queries.add(new SolverQuery("PROPERTY_COUNTEREXAMPLE", String.join(" -> ", path.path()), sr.status().name(), lastSmt));
                totalTime += sr.elapsedMs(); solverVersion = sr.solverVersion();
                if (sr.status() == SolverStatus.SAT)
                    return new Result(Status.VIOLATION, "SAT", "SMT_COUNTEREXAMPLE", "Z3 found a defined execution that violates the required property.", function.name(), rule.id(), path.line(), path.path(), sr.model(), lastSmt, exploration.returns.size(), exploration.complete, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
                if (sr.status() != SolverStatus.UNSAT) { allProved = false; if (unknown == null) unknown = "property query returned " + sr.status(); }
                else evidence.add(String.join(" -> ", path.path()) + " => property negation UNSAT under defined execution");
            }
            if (allProved && feasible > 0)
                return new Result(Status.VERIFIED, "UNSAT_ALL_PATHS", "SMT_PROOF", "The property holds on every explored feasible return path under the documented LP64 integer model.", function.name(), rule.id(), function.loc().line(), evidence, null, null, exploration.returns.size(), true, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
            return new Result(Status.INCONCLUSIVE, "PARTIAL_OR_UNKNOWN", "INCOMPLETE_ANALYSIS", unknown == null ? "not every return path was proved" : unknown, function.name(), rule.id(), function.loc().line(), evidence, null, lastSmt, exploration.returns.size(), exploration.complete, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
        } catch (IllegalArgumentException | IllegalStateException unsupported) {
            return inconclusive(function, rule, "typed semantic encoding is unsupported for this path: " + unsupported.getMessage(), "NOT_RUN", List.of("entry"), null, 0, true, 0, "unavailable", 0, queries);
        }
    }

    private static Result typedSingleResult(Ir.Function f, Rule r, SolverResult sr, String smt, String phase, List<String> path, List<SolverQuery> priorQueries) {
        List<SolverQuery> queries = new ArrayList<>(priorQueries);
        queries.add(new SolverQuery(phase, String.join(" -> ", path), sr.status().name(), smt));
        Status status = sr.status() == SolverStatus.SAT ? Status.VIOLATION : sr.status() == SolverStatus.UNSAT ? Status.VERIFIED : Status.INCONCLUSIVE;
        String classification = sr.status() == SolverStatus.SAT ? "SMT_COUNTEREXAMPLE" : sr.status() == SolverStatus.UNSAT ? "SMT_PROOF" : "INCOMPLETE_ANALYSIS";
        return new Result(status, sr.status().name(), classification, "Typed entry-property query completed under the LP64 model.", f.name(), r.id(), f.loc().line(), path, sr.model(), smt, 1, true, sr.elapsedMs(), sr.solverVersion(), ASSUMPTIONS, List.copyOf(queries));
    }

    private static Result checkSingle(Ir.Function f, Rule r, SolverBackend solver,
                                      Expr assertion, String phase, List<String> path, int line,
                                      List<SolverQuery> priorQueries, long priorTime, String priorVersion) {
        String smt = SmtLib.expression(assertion);
        SolverResult sr = solver.check(Expr.vars(assertion), smt);
        List<SolverQuery> queries = new ArrayList<>(priorQueries);
        queries.add(new SolverQuery(phase, String.join(" -> ", path), sr.status().name(), smt));
        long totalTime = priorTime + sr.elapsedMs();
        String solverVersion = sr.solverVersion().equals("unavailable") ? priorVersion : sr.solverVersion();
        if (sr.status() == SolverStatus.SAT)
            return new Result(Status.VIOLATION, "SAT", "SMT_COUNTEREXAMPLE",
                "Z3 found a satisfying model that violates the required entry property.", f.name(), r.id(), line,
                path, sr.model(), smt, 1, true, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
        if (sr.status() == SolverStatus.UNSAT)
            return new Result(Status.VERIFIED, "UNSAT", "SMT_PROOF",
                "The negation of the entry property is UNSAT under the stated precondition.", f.name(), r.id(), line,
                path, null, smt, 1, true, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
        return new Result(Status.INCONCLUSIVE, sr.status().name(), "INCOMPLETE_ANALYSIS",
            "Z3 could not decide entry property: " + sr.status(), f.name(), r.id(), line, path,
            null, smt, 1, true, totalTime, solverVersion, ASSUMPTIONS, List.copyOf(queries));
    }

    private record TypedSummary(List<String> parameters, Map<String, Ir.ValueType> parameterTypes,
                                Ir.ValueType returnType, Expr returnExpression,
                                List<Expr> evaluated, boolean complete, String reason) {}

    private static void walk(Ir.Function f, State in, Exploration ex, Rule rule,
                             Map<String, InterproceduralAnalysis.Summary> summaries,
                             Map<String, TypedSummary> typedSummaries) {
        if (ex.returns.size() >= MAX_PATHS) { ex.complete=false; ex.incompleteReason="Path limit reached ("+MAX_PATHS+")."; return; }
        if (in.path().size() >= MAX_DEPTH) { ex.complete=false; ex.incompleteReason="Path depth limit reached."; return; }
        if (in.visited().contains(in.block())) { ex.complete=false; ex.incompleteReason="Cycle detected; loops are not summarized."; return; }
        Ir.Block block=f.blocks().get(in.block());
        if (block==null) { ex.complete=false; ex.incompleteReason="IR references missing block '"+in.block()+"'."; return; }
        Map<String,Expr> env=new TreeMap<>(in.env()); Set<String> assigned=new TreeSet<>(in.assigned());
        Map<String,Set<String>> pointerTargets=new TreeMap<>(); in.pointerTargets().forEach((k,v)->pointerTargets.put(k,new TreeSet<>(v)));
        Map<String,Expr> heap=new TreeMap<>(in.heap()); AbstractHeap.State abstractHeap=in.abstractHeap(); List<Expr> evaluated=new ArrayList<>(in.evaluated());
        List<Expr> conds=new ArrayList<>(in.conditions()); List<String> path=new ArrayList<>(in.path());path.add(block.id()+"@L"+block.term().loc().line());
        Set<String> visited=new TreeSet<>(in.visited());visited.add(block.id());
        boolean opaque=in.opaque();String reason=in.opaqueReason();int index=0;
        for(Ir.Stmt st:block.stmts()) {
            if(st instanceof Ir.Assign a) {
                Expr rhs=SmtLib.substitute(a.expr(),env);
                Set<String> used=new TreeSet<>(Expr.vars(rhs));used.removeAll(assigned);
                if(!used.isEmpty()){opaque=true;if(reason==null)reason="assignment reads undefined or unmodeled values: "+used;}
                Ir.ValueType assignedType = f.variableTypes().get(a.var());
                if (assignedType != null && assignedType.isInteger()) rhs = new Expr.Cast(assignedType.spelling(), rhs);
                env.put(a.var(),rhs); assigned.add(a.var()); evaluated.add(rhs);
                // Keep the abstract memory cell coherent with ordinary writes to an aliased local.
                for (Map.Entry<String, Set<String>> pointer : pointerTargets.entrySet()) {
                    if (pointer.getValue().size() == 1 && pointer.getValue().contains(a.var())) {
                        heap.put(a.var(), rhs);
                        abstractHeap = abstractHeap.store(pointer.getKey(), AbstractHeap.Values.atom(Expr.show(rhs)));
                    }
                }
            } else if(st instanceof Ir.Call c) {
                if (isTyped(f)) {
                    TypedSummary summary = typedSummaries.get(summaryKey(c));
                    List<Expr> actuals = new ArrayList<>();
                    Set<String> missing = new TreeSet<>();
                    for (Expr arg : c.args()) {
                        Expr actual = SmtLib.substitute(arg, env);
                        actuals.add(actual);
                        Set<String> used = new TreeSet<>(Expr.vars(actual)); used.removeAll(assigned); missing.addAll(used);
                    }
                    if (c.var() == null) {
                        opaque = true; if (reason == null) reason = "typed call without a result may have side effects: '" + c.callee() + "'";
                    } else if (!missing.isEmpty()) {
                        opaque = true; if (reason == null) reason = "typed call arguments read unmodeled values: " + missing;
                        env.put(c.var(), new Expr.Var("avntsd_unmodeled_call_" + safe(block.id()) + "_" + index)); assigned.add(c.var());
                    } else if (summary == null || !summary.complete()) {
                        opaque = true; if (reason == null) reason = "typed scalar summary unavailable for '" + c.callee() + "'" + (summary == null ? "" : ": " + summary.reason());
                        env.put(c.var(), new Expr.Var("avntsd_unmodeled_call_" + safe(block.id()) + "_" + index)); assigned.add(c.var());
                    } else if (summary.parameters().size() != actuals.size()) {
                        opaque = true; if (reason == null) reason = "typed call arity mismatch for '" + c.callee() + "'";
                        env.put(c.var(), new Expr.Var("avntsd_unmodeled_call_" + safe(block.id()) + "_" + index)); assigned.add(c.var());
                    } else {
                        Map<String, Expr> substitutions = new TreeMap<>();
                        for (int ai = 0; ai < actuals.size(); ai++) {
                            Ir.ValueType parameterType = summary.parameterTypes().get(summary.parameters().get(ai));
                            Expr actual = actuals.get(ai);
                            if (parameterType == null || !parameterType.isInteger()) {
                                opaque = true; if (reason == null) reason = "typed call parameter is not a supported integral type: '" + summary.parameters().get(ai) + "'";
                                break;
                            }
                            substitutions.put(summary.parameters().get(ai), new Expr.Cast(parameterType.spelling(), actual));
                        }
                        if (!opaque) {
                            for (Expr operation : summary.evaluated()) evaluated.add(SmtLib.substitute(operation, substitutions));
                            Expr value = SmtLib.substitute(summary.returnExpression(), substitutions);
                            Ir.ValueType targetType = f.variableTypes().get(c.var());
                            if (targetType != null && targetType.isInteger()) value = new Expr.Cast(targetType.spelling(), value);
                            env.put(c.var(), value); assigned.add(c.var()); evaluated.add(value);
                        }
                    }
                    index++; continue;
                }
                InterproceduralAnalysis.Summary summary = summaries.get(summaryKey(c));
                List<Expr> actuals = new ArrayList<>();
                Set<String> missing = new TreeSet<>();
                for (Expr arg : c.args()) {
                    Expr actual = SmtLib.substitute(arg, env);
                    actuals.add(actual);
                    Set<String> used = new TreeSet<>(Expr.vars(actual));
                    used.removeAll(assigned);
                    missing.addAll(used);
                }
                if (c.var() == null) {
                    opaque = true;
                    if (reason == null) reason = "call without a result may have unmodeled side effects: '" + c.callee() + "' at line " + c.loc().line();
                } else if (!missing.isEmpty()) {
                    opaque = true;
                    if (reason == null) reason = "call arguments read undefined or unmodeled values: " + missing;
                    env.put(c.var(), new Expr.Var("avntsd_call_" + safe(block.id()) + "_" + index));
                    assigned.add(c.var());
                } else if (summary == null || !summary.complete()) {
                    opaque = true;
                    if (reason == null) reason = "callee summary unavailable for '" + c.callee() + "'" +
                            (summary == null ? "" : ": " + summary.reason());
                    env.put(c.var(), new Expr.Var("avntsd_call_" + safe(block.id()) + "_" + index));
                    assigned.add(c.var());
                } else if (summary.parameters().size() != actuals.size()) {
                    opaque = true;
                    if (reason == null) reason = "callee argument count mismatch for '" + c.callee() + "'";
                    env.put(c.var(), new Expr.Var("avntsd_call_" + safe(block.id()) + "_" + index));
                    assigned.add(c.var());
                } else {
                    Map<String, Expr> substitutions = new TreeMap<>();
                    for (int ai = 0; ai < actuals.size(); ai++)
                        substitutions.put(summary.parameters().get(ai), actuals.get(ai));
                    Expr value = SmtLib.substitute(summary.returnExpression(), substitutions);
                    env.put(c.var(), value);
                    assigned.add(c.var());
                }
            } else if (st instanceof Ir.AddressOf a) {
                abstractHeap = abstractHeap.addressOf(a.pointer(), AbstractHeap.Location.local(a.location()));
                if (!env.containsKey(a.location()) || !assigned.contains(a.location())) {
                    pointerTargets.put(a.pointer(), new TreeSet<>(Set.of(a.location())));
                    heap.remove(a.location());
                } else {
                    pointerTargets.put(a.pointer(), new TreeSet<>(Set.of(a.location())));
                    heap.put(a.location(), env.get(a.location()));
                    abstractHeap = abstractHeap.store(a.pointer(), AbstractHeap.Values.atom(Expr.show(env.get(a.location()))));
                }
            } else if (st instanceof Ir.PointerCopy p) {
                abstractHeap = abstractHeap.copyPointer(p.pointer(), p.source());
                Set<String> targets = pointerTargets.get(p.source());
                pointerTargets.put(p.pointer(), targets == null ? new TreeSet<>(Set.of(PointsToUnknown.VALUE)) : new TreeSet<>(targets));
            } else if (st instanceof Ir.Load l) {
                Set<String> targets = pointerTargets.get(l.pointer());
                if (targets == null || targets.size() != 1 || targets.contains(PointsToUnknown.VALUE)) {
                    AbstractHeap.Lifetime life=abstractHeap.lifetime(l.pointer());
                    AbstractHeap.Targets abstractTargets=abstractHeap.pointers().getOrDefault(l.pointer(),AbstractHeap.Targets.unknownTop());
                    AbstractHeap.Values abstractValue=abstractHeap.load(l.pointer());
                    if(life!=AbstractHeap.Lifetime.LIVE) { opaque=true; if(reason==null) reason="load through pointer with lifetime state "+life+" at line "+l.loc().line(); }
                    if(abstractTargets.top() || abstractTargets.locations().size()!=1 || abstractValue.top() || abstractValue.atoms().size()!=1) {
                        opaque=true; if(reason==null) reason="load through unknown, uninitialized, or may-alias pointer '"+l.pointer()+"' at line "+l.loc().line();
                        env.put(l.target(),new Expr.Var("avntsd_unknown_load_"+safe(block.id())+"_"+index));
                    } else {
                        try { Expr value=ExprParser.parse(abstractValue.atoms().iterator().next()); Ir.ValueType loadedType=f.variableTypes().get(l.target()); if(loadedType!=null&&loadedType.isInteger())value=new Expr.Cast(loadedType.spelling(),value); env.put(l.target(),value); evaluated.add(value); }
                        catch(RuntimeException parseError) { opaque=true; if(reason==null)reason="abstract heap load value is not a supported symbolic expression"; env.put(l.target(),new Expr.Var("avntsd_unparsed_load_"+safe(block.id())+"_"+index)); }
                    }
                    assigned.add(l.target());
                } else {
                    String location = targets.iterator().next(); Expr value = heap.get(location);
                    AbstractHeap.Values abstractValue = abstractHeap.load(l.pointer());
                    if (abstractValue.top() || abstractValue.atoms().size() != 1
                            || value == null || !assigned.contains(location)
                            || !abstractValue.atoms().contains(Expr.show(value))) {
                        opaque = true; if (reason == null) reason = "load from uninitialized or unmodeled memory location '" + location + "' at line " + l.loc().line();
                        env.put(l.target(), new Expr.Var("avntsd_unknown_load_" + safe(block.id()) + "_" + index));
                    } else {
                        Ir.ValueType loadedType = f.variableTypes().get(l.target());
                        if (loadedType != null && loadedType.isInteger()) value = new Expr.Cast(loadedType.spelling(), value);
                        env.put(l.target(), value); evaluated.add(value);
                    }
                    assigned.add(l.target());
                }
            } else if (st instanceof Ir.Store stx) {
                Expr value = SmtLib.substitute(stx.value(), env);
                Set<String> used = new TreeSet<>(Expr.vars(value)); used.removeAll(assigned);
                if (!used.isEmpty()) { opaque = true; if (reason == null) reason = "store value reads undefined or unmodeled values: " + used; }
                Set<String> targets = pointerTargets.get(stx.pointer());
                if (targets == null || targets.size() != 1 || targets.contains(PointsToUnknown.VALUE)) {
                    AbstractHeap.Lifetime life=abstractHeap.lifetime(stx.pointer());
                    AbstractHeap.Targets abstractTargets=abstractHeap.pointers().getOrDefault(stx.pointer(),AbstractHeap.Targets.unknownTop());
                    if(life!=AbstractHeap.Lifetime.LIVE) { opaque=true; if(reason==null) reason="store through pointer with lifetime state "+life+" at line "+stx.loc().line(); }
                    if(abstractTargets.top() || abstractTargets.locations().isEmpty() || abstractTargets.locations().size()!=1 || abstractTargets.locations().iterator().next().summary()) {
                        opaque=true; if(reason==null) reason="store through unknown or summarized pointer '"+stx.pointer()+"' at line "+stx.loc().line();
                        abstractHeap=abstractHeap.store(stx.pointer(),AbstractHeap.Values.atom(Expr.show(value)));
                    } else {
                        abstractHeap=abstractHeap.store(stx.pointer(),AbstractHeap.Values.atom(Expr.show(value)));
                        evaluated.add(value);
                    }
                } else {
                    String location = targets.iterator().next();
                    Ir.ValueType locationType = f.variableTypes().get(location);
                    if (locationType != null && locationType.isInteger()) value = new Expr.Cast(locationType.spelling(), value);
                    abstractHeap = abstractHeap.store(stx.pointer(), AbstractHeap.Values.atom(Expr.show(value)));
                    heap.put(location, value); env.put(location, value); assigned.add(location); evaluated.add(value);
                }
            } else if (st instanceof Ir.HeapAddress a) {
                abstractHeap = abstractHeap.addressOf(a.pointer(), AbstractHeap.Location.local(a.object()));
                Expr current = env.get(a.object());
                if (current != null && assigned.contains(a.object()))
                    abstractHeap = abstractHeap.store(a.pointer(), AbstractHeap.Values.atom(Expr.show(current)));
            } else if (st instanceof Ir.HeapField a) {
                abstractHeap = abstractHeap.deriveField(a.pointer(), a.source(), a.field(), a.unionMember());
                if (a.unionMember()) { opaque=true; if(reason==null) reason="union active-member and object-representation semantics are not modeled at line "+a.loc().line(); }
            } else if (st instanceof Ir.HeapIndex a) {
                abstractHeap = abstractHeap.deriveIndex(a.pointer(), a.source(), a.index());
                if (!a.boundsProven()) { opaque=true; if(reason==null) reason="array index bounds are not established at line "+a.loc().line(); }
            } else if (st instanceof Ir.Allocate a) {
                abstractHeap = abstractHeap.allocateFresh(a.pointer(), a.site());
            } else if (st instanceof Ir.HeapStore stx) {
                AbstractHeap.Lifetime life = abstractHeap.lifetime(stx.pointer());
                if (life != AbstractHeap.Lifetime.LIVE) { opaque=true; if(reason==null) reason="heap store through pointer with lifetime state "+life+" at line "+stx.loc().line(); }
                Expr value = SmtLib.substitute(stx.value(), env);
                Set<String> used = new TreeSet<>(Expr.vars(value)); used.removeAll(assigned);
                if (!used.isEmpty()) { opaque=true; if(reason==null) reason="heap store reads undefined or unmodeled values: "+used; }
                abstractHeap = abstractHeap.store(stx.pointer(), AbstractHeap.Values.atom(Expr.show(value)));
                evaluated.add(value);
                AbstractHeap.Targets targets = abstractHeap.pointers().getOrDefault(stx.pointer(), AbstractHeap.Targets.unknownTop());
                if (targets.top() || targets.locations().isEmpty()) { opaque=true; if(reason==null) reason="heap store has unknown target at line "+stx.loc().line(); }
                else if (targets.locations().size()!=1 || targets.locations().iterator().next().summary()) { opaque=true; if(reason==null) reason="heap store target is summarized or may-alias at line "+stx.loc().line(); }
            } else if (st instanceof Ir.HeapLoad l) {
                AbstractHeap.Lifetime life = abstractHeap.lifetime(l.pointer());
                if (life != AbstractHeap.Lifetime.LIVE) { opaque=true; if(reason==null) reason="heap load through pointer with lifetime state "+life+" at line "+l.loc().line(); }
                AbstractHeap.Values values = abstractHeap.load(l.pointer());
                if (values.top() || values.atoms().size()!=1) {
                    opaque=true; if(reason==null) reason="heap load is unknown, uninitialized, or may-alias at line "+l.loc().line();
                    env.put(l.target(), new Expr.Var("avntsd_unknown_heap_load_"+safe(block.id())+"_"+index));
                } else {
                    try {
                        Expr value = ExprParser.parse(values.atoms().iterator().next());
                        Ir.ValueType loadedType=f.variableTypes().get(l.target());
                        if(loadedType!=null && loadedType.isInteger()) value=new Expr.Cast(loadedType.spelling(),value);
                        env.put(l.target(),value); evaluated.add(value);
                    } catch(RuntimeException parseFailure) {
                        opaque=true; if(reason==null) reason="heap value cannot be reconstructed as a symbolic expression at line "+l.loc().line();
                        env.put(l.target(),new Expr.Var("avntsd_unparsed_heap_load_"+safe(block.id())+"_"+index));
                    }
                }
                assigned.add(l.target());
            } else if (st instanceof Ir.Deallocate d) {
                AbstractHeap.Lifetime life = abstractHeap.lifetime(d.pointer());
                AbstractHeap.DeallocationValidity validity=abstractHeap.deallocationValidity(d.pointer());
                if (life != AbstractHeap.Lifetime.LIVE || validity != AbstractHeap.DeallocationValidity.VALID) {
                    opaque=true; if(reason==null) reason="deallocation is not proven valid (lifetime="+life+", target="+validity+") at line "+d.loc().line();
                }
                abstractHeap = abstractHeap.deallocate(d.pointer());
                pointerTargets.remove(d.pointer()); heap.clear();
            } else if(st instanceof Ir.Unsupported u) {
                opaque=true;if(reason==null)reason="unsupported statement at line "+u.loc().line()+": "+u.text();
                // Unknown memory/state effect: invalidate local assignment facts conservatively.
                assigned.removeAll(env.keySet());
                pointerTargets.clear(); heap.clear(); abstractHeap = abstractHeap.havocAll();
            }
            index++;
        }
        if(block.term() instanceof Ir.Return ret) {
            if (ret.value() == null) {
                opaque = true;
                if (reason == null) reason = "return has no value; this IR does not carry enough return-type metadata to prove a return contract";
            }
            Expr rv=ret.value()==null?null:SmtLib.substitute(ret.value(),env);
            if(rv!=null){
                if (f.returnType().isInteger()) rv = new Expr.Cast(f.returnType().spelling(), rv);
                evaluated.add(rv);
                Set<String> used=new TreeSet<>(Expr.vars(rv));used.removeAll(assigned);if(!used.isEmpty()){opaque=true;if(reason==null)reason="return reads undefined or unmodeled values: "+used;}
            }
            ex.returns.add(new ReturnPath(env,assigned,conds,path,opaque,reason,ret.loc().line(),rv,List.copyOf(evaluated)));
        } else if(block.term() instanceof Ir.Goto go) {
            walk(f,new State(go.target(),env,assigned,pointerTargets,heap,abstractHeap,evaluated,conds,path,visited,opaque,reason),ex,rule,summaries,typedSummaries);
        } else if(block.term() instanceof Ir.Branch br) {
            Expr c=SmtLib.substitute(br.cond(),env);
            Set<String> used=new TreeSet<>(Expr.vars(c));used.removeAll(assigned);
            boolean branchOpaque=opaque;String branchReason=reason;
            if(!used.isEmpty()){branchOpaque=true;if(branchReason==null)branchReason="branch condition reads undefined or unmodeled values: "+used;}
            Expr bool=SmtLib.asBoolean(c); List<Expr> branchEvaluated = new ArrayList<>(evaluated); branchEvaluated.add(bool);
            List<Expr> thenC=new ArrayList<>(conds);thenC.add(bool);
            walk(f,new State(br.thenBlock(),env,assigned,pointerTargets,heap,abstractHeap,new ArrayList<>(branchEvaluated),thenC,path,visited,branchOpaque,branchReason),ex,rule,summaries,typedSummaries);
            List<Expr> elseC=new ArrayList<>(conds);elseC.add(not(bool));
            walk(f,new State(br.elseBlock(),env,assigned,pointerTargets,heap,abstractHeap,new ArrayList<>(branchEvaluated),elseC,path,visited,opaque,reason),ex,rule,summaries,typedSummaries);
        }
    }

    private static Map<String, TypedSummary> buildTypedSummaries(Ir.Module module) {
        Map<String, Ir.Function> functions = new TreeMap<>();
        for (Ir.Function function : module.functions()) functions.put(function.symbol(), function);
        Map<String, TypedSummary> cache = new TreeMap<>();
        Set<String> active = new HashSet<>();
        for (Ir.Function function : module.functions()) typedSummary(function, functions, cache, active);
        return Collections.unmodifiableMap(cache);
    }

    private static TypedSummary typedSummary(Ir.Function function, Map<String, Ir.Function> functions,
                                             Map<String, TypedSummary> cache, Set<String> active) {
        TypedSummary cached = cache.get(function.symbol());
        if (cached != null) return cached;
        if (!active.add(function.symbol())) return new TypedSummary(function.params(), Map.of(), function.returnType(), null, List.of(), false, "recursive call cycle");
        try {
            if (!function.returnType().isInteger()) return putBad(function, cache, "return type is not an integral scalar");
            Map<String, Ir.ValueType> parameterTypes = new TreeMap<>();
            for (String parameter : function.params()) {
                Ir.ValueType type = function.variableTypes().get(parameter);
                if (type == null || !type.isInteger()) return putBad(function, cache, "parameter is not a typed integral scalar: " + parameter);
                parameterTypes.put(parameter, type);
            }
            Map<String, Expr> env = new TreeMap<>();
            Set<String> initialized = new HashSet<>();
            for (String parameter : function.params()) { env.put(parameter, new Expr.Var(parameter)); initialized.add(parameter); }
            List<Expr> evaluated = new ArrayList<>();
            Set<String> visited = new HashSet<>();
            String blockId = function.entry();
            for (int step = 0; step <= function.blocks().size(); step++) {
                if (!visited.add(blockId)) return putBad(function, cache, "cycle or loop in typed callee");
                Ir.Block block = function.blocks().get(blockId);
                if (block == null) return putBad(function, cache, "missing CFG block in typed callee");
                for (Ir.Stmt statement : block.stmts()) {
                    if (statement instanceof Ir.Assign assign) {
                        Ir.ValueType target = function.variableTypes().get(assign.var());
                        if (target == null || !target.isInteger()) return putBad(function, cache, "assignment target is not an integral scalar: " + assign.var());
                        Set<String> reads = new TreeSet<>(Expr.vars(assign.expr())); reads.removeAll(initialized);
                        if (!reads.isEmpty()) return putBad(function, cache, "assignment reads uninitialized state: " + reads);
                        Expr value = new Expr.Cast(target.spelling(), SmtLib.substitute(assign.expr(), env));
                        env.put(assign.var(), value); initialized.add(assign.var()); evaluated.add(value);
                    } else if (statement instanceof Ir.Call call) {
                        if (call.var() == null) return putBad(function, cache, "void or resultless call may have side effects: " + call.callee());
                        Ir.Function calleeFunction = functions.get(call.calleeSymbol() == null || call.calleeSymbol().isBlank() ? call.callee() : call.calleeSymbol());
                        if (calleeFunction == null) return putBad(function, cache, "external or unresolved call: " + call.callee());
                        TypedSummary callee = typedSummary(calleeFunction, functions, cache, active);
                        if (!callee.complete()) return putBad(function, cache, "callee summary unavailable: " + call.callee() + " (" + callee.reason() + ")");
                        if (call.args().size() != callee.parameters().size()) return putBad(function, cache, "callee arity mismatch: " + call.callee());
                        Ir.ValueType target = function.variableTypes().get(call.var());
                        if (target == null || !target.isInteger()) return putBad(function, cache, "call result target is not an integral scalar: " + call.var());
                        Map<String, Expr> substitutions = new TreeMap<>();
                        for (int ai = 0; ai < call.args().size(); ai++) {
                            Expr argument = call.args().get(ai);
                            Set<String> reads = new TreeSet<>(Expr.vars(argument)); reads.removeAll(initialized);
                            if (!reads.isEmpty()) return putBad(function, cache, "call argument reads uninitialized state: " + reads);
                            Expr actual = SmtLib.substitute(argument, env);
                            String parameter = callee.parameters().get(ai);
                            Ir.ValueType parameterType = callee.parameterTypes().get(parameter);
                            if (parameterType == null || !parameterType.isInteger()) return putBad(function, cache, "callee argument type is unsupported: " + parameter);
                            substitutions.put(parameter, new Expr.Cast(parameterType.spelling(), actual));
                        }
                        for (Expr operation : callee.evaluated()) evaluated.add(SmtLib.substitute(operation, substitutions));
                        Expr value = new Expr.Cast(target.spelling(), SmtLib.substitute(callee.returnExpression(), substitutions));
                        env.put(call.var(), value); initialized.add(call.var()); evaluated.add(value);
                    } else {
                        return putBad(function, cache, "memory, pointer, or unsupported statement in typed callee");
                    }
                }
                switch (block.term()) {
                    case Ir.Return ret -> {
                        if (ret.value() == null) return putBad(function, cache, "valueless return in typed callee");
                        Set<String> reads = new TreeSet<>(Expr.vars(ret.value())); reads.removeAll(initialized);
                        if (!reads.isEmpty()) return putBad(function, cache, "return reads uninitialized state: " + reads);
                        Expr returned = new Expr.Cast(function.returnType().spelling(), SmtLib.substitute(ret.value(), env));
                        evaluated.add(returned);
                        TypedSummary summary = new TypedSummary(function.params(), Map.copyOf(parameterTypes), function.returnType(), returned, List.copyOf(evaluated), true, "acyclic scalar path with typed conversions");
                        cache.put(function.symbol(), summary); return summary;
                    }
                    case Ir.Goto go -> blockId = go.target();
                    case Ir.Branch ignored -> { return putBad(function, cache, "branching typed callee is not summarized"); }
                }
            }
            return putBad(function, cache, "typed callee path bound exceeded");
        } finally {
            active.remove(function.symbol());
        }
    }

    private static TypedSummary putBad(Ir.Function function, Map<String, TypedSummary> cache, String reason) {
        TypedSummary summary = new TypedSummary(function.params(), Map.of(), function.returnType(), null, List.of(), false, reason);
        cache.put(function.symbol(), summary);
        return summary;
    }

    private static String summaryKey(Ir.Call call) {
        return call.calleeSymbol() == null || call.calleeSymbol().isBlank() ? call.callee() : call.calleeSymbol();
    }

    private static boolean isTyped(Ir.Function function) { return function.returnType().kind() != Ir.TypeKind.UNKNOWN || function.variableTypes().values().stream().anyMatch(t -> t.kind() != Ir.TypeKind.UNKNOWN); }

    private static final class PointsToUnknown { static final String VALUE = "<unknown-location>"; }
    private static String safe(String s){return s.replaceAll("[^A-Za-z0-9_]","_");}
    private static Expr not(Expr e){return new Expr.Un("!",e);}
    private static Expr and(List<Expr> xs){if(xs.isEmpty())return new Expr.Bin("==",new Expr.Num(1),new Expr.Num(1));Expr r=xs.get(0);for(int i=1;i<xs.size();i++)r=new Expr.Bin("&&",r,xs.get(i));return SmtLib.asBoolean(r);}
    private static Result inconclusive(Ir.Function f,Rule r,String msg,String solver,List<String>path,String model,int checked,
                                       boolean complete,long time,String version,int paths){
        return inconclusive(f,r,msg,solver,path,model,checked,complete,time,version,paths,List.of());
    }
    private static Result inconclusive(Ir.Function f,Rule r,String msg,String solver,List<String>path,String model,int checked,
                                       boolean complete,long time,String version,int paths,List<SolverQuery>queries){
        return new Result(Status.INCONCLUSIVE,solver,"INCOMPLETE_ANALYSIS",msg,f.name(),r.id(),f.loc().line(),path,model,null,
                checked,complete,time,version,ASSUMPTIONS,List.copyOf(queries));
    }
}
