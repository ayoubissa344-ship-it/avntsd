package com.avntsd.engine;

import com.avntsd.analysis.*;
import com.avntsd.engine.Finding.Status;
import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import com.avntsd.rules.Rule;
import com.avntsd.util.ProductInfo;
import java.util.*;

/**
 * Evaluates one rule against one function.
 *
 * Decision procedure (documented in docs/architecture/OVERVIEW.md):
 *  1. Rules that mention identifiers the function does not have -> INCONCLUSIVE (never silently skipped).
 *  2. Bounded deterministic concrete search over the IR. A reproduced violation -> VIOLATION.
 *  3. Otherwise interval abstract interpretation over all return sites (or entry):
 *       every site definitely satisfies the property          -> VERIFIED (within model)
 *       some site may/must violate, doubt not from unseen data -> POTENTIAL
 *       doubt only from unseen data (unresolved calls, ...)    -> INCONCLUSIVE
 */
public final class Engine {
    private Engine() {}

    public static final String VERSION = ProductInfo.VERSION;
    static final int MAX_EXEC = 50_000;

    public record Context(String command, String irPath, String irSha256, String rulePath, String ruleSha256) {}

    public static final List<String> ASSUMPTIONS = List.of(
        "The interval domain uses mathematical integers. Fixed-width C++ conversion and overflow semantics are handled only by the separately documented typed bit-vector subset; the interval domain itself does not model overflow.",
        "The interval path carries a field/index-sensitive local abstract heap for represented address, pointer-copy, load/store, allocation and deallocation operations. Unresolved or unsupported memory effects become opaque/top; globals, arbitrary pointer arithmetic, full ownership and all object-lifetime rules remain unsupported.",
        "Complete same-module pointer-parameter summaries and build-compatible cross-TU canonical external-call effects are applied to the interval abstract heap. Cross-TU value propagation and Memory SSA evidence are limited to represented pointer-parameter paths and supported constant writes; incomplete summaries or unsupported argument mappings invalidate heap precision. Global/static objects, general points-to sets and arbitrary alias sets remain outside the model.",
        "Functions containing recognized exception syntax, concurrency APIs, coroutine constructs, or setjmp/longjmp control transfer are excluded by frontend coverage gates; full source-derived semantics are not integrated.",
        "Abstract domain is non-relational intervals: relations such as x == y are lost unless both are constants.",
        "VIOLATION means a concrete execution of the IR reproduced it. VERIFIED holds only for the IR as given, which is only as faithful as the frontend that produced it.",
        "Only the stated rule is checked; VERIFIED says nothing about any other property of the program.");

    private record Witness(Map<String, Long> inputs, Map<String, Long> vars, List<String> path, int line) {}
    private record Search(Witness witness, int executed, int aborted, int filtered, boolean capped, int candidates) {}
    private record Site(String blockId, AbsState state, int line) {}

    public static Finding evaluate(Ir.Module m, Ir.Function f, Rule r, Context ctx) {
        return evaluate(m, f, r, ctx, Absint.prepare(m));
    }

    public static Finding evaluate(Ir.Module m, Ir.Function f, Rule r, Context ctx,
                                   Absint.ModuleContext analysisContext) {
        Map<String, String> repro = new LinkedHashMap<>();
        repro.put("tool", "avntSD " + VERSION);
        repro.put("command", ctx.command());
        repro.put("irFile", ctx.irPath());
        repro.put("irSha256", ctx.irSha256());
        repro.put("ruleFile", ctx.rulePath());
        repro.put("ruleSha256", ctx.ruleSha256());
        repro.put("ruleLine", Integer.toString(r.line()));
        Map<String, Object> stats = new LinkedHashMap<>();

        // 1. identifiers
        Set<String> used = new TreeSet<>(Expr.vars(r.require()));
        if (r.when() != null) used.addAll(Expr.vars(r.when()));
        boolean valueReturn = f.blocks().values().stream().anyMatch(b -> b.term() instanceof Ir.Return rt && rt.value() != null);
        Set<String> known = f.variables();
        List<String> unknown = new ArrayList<>();
        for (String u : used) {
            if (u.equals("result")) { if (!valueReturn) unknown.add("result (function never returns a value)"); }
            else if (!known.contains(u)) unknown.add(u);
        }
        if (!unknown.isEmpty())
            return mk(r, m, f, Status.INCONCLUSIVE, "NONE", f.loc().line(),
                "Rule was NOT evaluated: it references identifiers not defined in '" + f.name() + "': " + unknown + ".",
                List.of(), null, null, stats, repro);

        // 2. concrete search
        Search s = search(f, r);
        stats.put("concreteExecutions", s.executed);
        stats.put("concreteAborted", s.aborted);
        stats.put("inputsFilteredByWhen", s.filtered);
        stats.put("candidateValuesPerParameter", s.candidates);
        stats.put("searchCapped", s.capped);
        if (s.witness != null) {
            Witness w = s.witness;
            Map<String, Object> cv = new LinkedHashMap<>();
            cv.put("inputs", new LinkedHashMap<String, Object>(w.inputs));
            Map<String, Object> obs = new LinkedHashMap<>();
            for (String v : Expr.vars(r.require())) obs.put(v, w.vars.get(v));
            cv.put("observed", obs);
            cv.put("required", Expr.show(r.require()));
            return mk(r, m, f, Status.VIOLATION, "CONCRETE_WITNESS", w.line,
                "Property '" + Expr.show(r.require()) + "' is violated: executing '" + f.name() + "' on inputs " + w.inputs
                    + " yields " + obs + ".", w.path, cv, null, stats, repro);
        }

        // 3. abstract interpretation
        Absint.Analysis an = Absint.analyze(analysisContext, f, r.when());
        stats.put("abstractIterations", an.iterations());
        if (an.entry().isBottom())
            return mk(r, m, f, Status.INCONCLUSIVE, "NONE", f.loc().line(),
                "WHEN precondition '" + Expr.show(r.when()) + "' is unsatisfiable in the interval domain; the property would hold only vacuously.",
                List.of(), null, null, stats, repro);
        if (!an.converged())
            return mk(r, m, f, Status.INCONCLUSIVE, "NONE", f.loc().line(),
                "Abstract interpretation did not converge within the iteration limit.", List.of(), null, null, stats, repro);

        List<Site> sites = new ArrayList<>();
        if (r.at().equals("entry")) sites.add(new Site("entry", an.entry(), f.loc().line()));
        else for (String id : f.blocks().keySet())
            if (an.returns().containsKey(id)) sites.add(new Site(id, an.returns().get(id), f.blocks().get(id).term().loc().line()));
        stats.put("checkedSites", sites.size());
        if (sites.isEmpty())
            return mk(r, m, f, Status.INCONCLUSIVE, "NONE", f.loc().line(),
                "No return site of '" + f.name() + "' is reachable under the analysis; nothing was checked.", List.of(), null, null, stats, repro);

        Site potential = null, opaque = null;
        boolean potentialDefinite = false;
        for (Site st : sites) {
            Absint.B b = Absint.evalBool(r.require(), st.state);
            if (b.t() == Absint.Tri.F) {
                if (potential == null || !potentialDefinite) { potential = st; potentialDefinite = true; }
            } else if (b.t() == Absint.Tri.M) {
                if (b.opaque()) { if (opaque == null) opaque = st; }
                else if (potential == null) potential = st;
            }
        }
        if (potential != null) {
            Map<String, Object> as = absView(r, potential);
            String why = potentialDefinite
                ? "every value in the abstract state at that site violates the property, but no concrete execution reproduced it (the abstract state may be unreachable: non-relational imprecision)"
                : "the interval analysis cannot exclude a violation at that site";
            return mk(r, m, f, Status.POTENTIAL, "ABSTRACT_MAY_ONLY", potential.line,
                "Possible violation of '" + Expr.show(r.require()) + "' at " + describe(potential) + ": " + why + ". No counterexample among "
                    + s.executed + " concrete executions (" + s.aborted + " aborted). Treat as a lead, not a finding.",
                path(f, potential), null, as, stats, repro);
        }
        if (opaque != null) {
            return mk(r, m, f, Status.INCONCLUSIVE, "NONE", opaque.line,
                "Cannot decide '" + Expr.show(r.require()) + "' at " + describe(opaque)
                    + ": the checked values depend on data the analysis cannot see (unresolved call, uninitialized read or unsupported statement).",
                path(f, opaque), null, absView(r, opaque), stats, repro);
        }
        return mk(r, m, f, Status.VERIFIED, "ABSTRACT_PROOF", f.loc().line(),
            "Property '" + Expr.show(r.require()) + "' holds at all " + sites.size() + " checked " + (r.at().equals("entry") ? "entry" : "return")
                + " site(s)" + (r.when() != null ? " assuming '" + Expr.show(r.when()) + "'" : "")
                + ", by interval abstract interpretation, within the stated assumptions.",
            List.of(), null, absView(r, sites.get(0)), stats, repro);
    }

    private static String describe(Site s) { return s.blockId.equals("entry") ? "function entry" : "return in block " + s.blockId; }

    private static Map<String, Object> absView(Rule r, Site s) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (String v : Expr.vars(r.require())) m.put(v, s.state.get(v).toString());
        return m;
    }

    private static List<String> path(Ir.Function f, Site s) {
        if (s.blockId.equals("entry")) return List.of("entry");
        Map<String, String> prev = new HashMap<>();
        Deque<String> q = new ArrayDeque<>();
        q.add(f.entry());
        prev.put(f.entry(), null);
        while (!q.isEmpty()) {
            String c = q.poll();
            if (c.equals(s.blockId)) break;
            for (String n : f.successors(c)) if (!prev.containsKey(n)) { prev.put(n, c); q.add(n); }
        }
        LinkedList<String> p = new LinkedList<>();
        for (String c = s.blockId; c != null; c = prev.get(c)) p.addFirst(c + "@L" + f.blocks().get(c).term().loc().line());
        p.addFirst("(one syntactic path; feasibility not established)");
        return p;
    }

    // ---------- bounded concrete search ----------

    private static Search search(Ir.Function f, Rule r) {
        int n = f.params().size();
        int per = n <= 2 ? 41 : n == 3 ? 25 : n == 4 ? 12 : 7;
        List<Long> cand = candidates(f, r, per);
        int[] ix = new int[n];
        int executed = 0, aborted = 0, filtered = 0;
        boolean capped = false;
        while (true) {
            if (executed >= MAX_EXEC) { capped = true; break; }
            Map<String, Long> in = new LinkedHashMap<>();
            for (int i = 0; i < n; i++) in.put(f.params().get(i), cand.get(ix[i]));
            boolean run = true;
            if (r.when() != null) {
                OptionalLong w = Concrete.tryEval(r.when(), in);
                if (w.isEmpty() || w.getAsLong() == 0) { filtered++; run = false; }
            }
            if (run) {
                executed++;
                if (r.at().equals("entry")) {
                    OptionalLong ok = Concrete.tryEval(r.require(), in);
                    if (ok.isEmpty()) aborted++;
                    else if (ok.getAsLong() == 0)
                        return new Search(new Witness(in, new TreeMap<>(in), List.of("entry"), f.loc().line()), executed, aborted, filtered, false, cand.size());
                } else {
                    Concrete.Run res = Concrete.run(f, in);
                    if (!res.returned()) aborted++;
                    else {
                        OptionalLong ok = Concrete.tryEval(r.require(), res.vars());
                        if (ok.isEmpty()) aborted++;
                        else if (ok.getAsLong() == 0)
                            return new Search(new Witness(in, res.vars(), res.path(), res.returnLine()), executed, aborted, filtered, false, cand.size());
                    }
                }
            }
            int k = n - 1;
            while (k >= 0) { if (++ix[k] < cand.size()) break; ix[k] = 0; k--; }
            if (k < 0) break;
        }
        return new Search(null, executed, aborted, filtered, capped, cand.size());
    }

    private static List<Long> candidates(Ir.Function f, Rule r, int per) {
        TreeSet<Long> set = new TreeSet<>();
        for (long v : new long[]{0, 1, -1, 2, -2, 3, -3, 5, -5, 10, -10, 100, -100, 1000}) set.add(v);
        Set<Long> cs = new TreeSet<>(Expr.consts(r.require()));
        if (r.when() != null) cs.addAll(Expr.consts(r.when()));
        for (Ir.Block b : f.blocks().values()) {
            for (Ir.Stmt st : b.stmts()) {
                if (st instanceof Ir.Assign a) cs.addAll(Expr.consts(a.expr()));
                if (st instanceof Ir.Call c) for (Expr e : c.args()) cs.addAll(Expr.consts(e));
            }
            if (b.term() instanceof Ir.Branch br) cs.addAll(Expr.consts(br.cond()));
            if (b.term() instanceof Ir.Return rt && rt.value() != null) cs.addAll(Expr.consts(rt.value()));
        }
        for (long c : cs) if (Math.abs(c) < 1_000_000_000L) { set.add(c - 1); set.add(c); set.add(c + 1); }
        List<Long> l = new ArrayList<>(set);
        l.sort(Comparator.<Long>comparingLong(Math::abs).thenComparingLong(x -> x));
        return l.size() > per ? new ArrayList<>(l.subList(0, per)) : l;
    }

    private static Finding mk(Rule r, Ir.Module m, Ir.Function f, Status st, String conf, int line, String msg,
                              List<String> path, Map<String, Object> cv, Map<String, Object> as,
                              Map<String, Object> stats, Map<String, String> repro) {
        int column = f.loc().line() == line ? f.loc().col() : 0;
        for (Ir.Block block : f.blocks().values()) {
            if (block.term().loc().line() == line && block.term().loc().col() > 0) column = block.term().loc().col();
            for (Ir.Stmt stmt : block.stmts()) if (stmt.loc().line() == line && stmt.loc().col() > 0) column = stmt.loc().col();
        }
        return new Finding(r.id(), r.violation(), r.severity(), r.cwe(), r.description(), r.recommendation(),
            st, conf, m.name(), f.name(), m.sourceFile(), line, column, msg,
            path, cv, as, ASSUMPTIONS, stats, repro, r.evidence(), null);
    }
}
