package com.avntsd.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.solver.SmtLib;
import com.avntsd.solver.SolverBackend;
import com.avntsd.solver.SolverRegistry;
import com.avntsd.solver.SolverResult;
import com.avntsd.solver.SolverStatus;
import java.util.*;

/** Inductive-invariant obligation generator and Z3 driver for supported straight-line loop bodies. */
public final class LoopInvariantVerifier {
    private LoopInvariantVerifier() {}

    public enum Phase { PRECONDITION_FEASIBILITY, INITIATION, PRESERVATION, EXIT }
    public enum Verdict { PROVED, COUNTEREXAMPLE, INCONCLUSIVE }
    public record Obligation(Phase phase, String assertion, Set<String> variables) {}
    public record Check(Phase phase, Verdict verdict, String solverStatus, String model, String smt) {}
    public record Result(Verdict verdict, List<Check> checks, String reason) {}

    /**
     * Build the three inductiveness obligations. The transition is a simultaneous assignment map;
     * all expressions on its right-hand side refer to the pre-state.
     */
    public static List<Obligation> obligations(Expr precondition, Expr loopCondition, Expr invariant,
                                                Map<String, Expr> transition, Expr exitProperty) {
        Objects.requireNonNull(loopCondition); Objects.requireNonNull(invariant);
        Objects.requireNonNull(transition); Objects.requireNonNull(exitProperty);
        Expr pre = precondition == null ? new Expr.Num(1) : SmtLib.asBoolean(precondition);
        Expr inv = SmtLib.asBoolean(invariant);
        Expr cond = SmtLib.asBoolean(loopCondition);
        Expr postInv = SmtLib.asBoolean(SmtLib.substitute(invariant, transition));
        Expr exit = SmtLib.asBoolean(exitProperty);
        List<Expr> assertions = List.of(and(pre, not(inv)), and(inv, cond, not(postInv)), and(inv, not(cond), not(exit)));
        List<Phase> phases = List.of(Phase.INITIATION, Phase.PRESERVATION, Phase.EXIT);
        List<Obligation> out = new ArrayList<>();
        for (int i = 0; i < assertions.size(); i++) {
            Expr a = assertions.get(i);
            out.add(new Obligation(phases.get(i), SmtLib.expression(a), Set.copyOf(Expr.vars(a))));
        }
        return List.copyOf(out);
    }

    /**
     * Prove a user-supplied invariant for a single-path, side-effect-free, straight-line body.
     * Branching bodies, nested loops, calls, memory effects and unsupported statements must pass
     * supportedBody=false and are conservatively INCONCLUSIVE.
     */
    public static Result verify(Expr precondition, Expr loopCondition, Expr invariant,
                                Map<String, Expr> transition, Expr exitProperty,
                                boolean supportedBody, String z3, long timeoutMs) {
        return verify(precondition, loopCondition, invariant, transition, exitProperty,
                supportedBody, SolverRegistry.create(z3, timeoutMs));
    }

    /** Same as the executable-based overload, using any {@link SolverBackend}. */
    public static Result verify(Expr precondition, Expr loopCondition, Expr invariant,
                                Map<String, Expr> transition, Expr exitProperty,
                                boolean supportedBody, SolverBackend solver) {
        if (!supportedBody) return new Result(Verdict.INCONCLUSIVE, List.of(),
            "Loop body is outside the supported straight-line scalar transition model.");
        Expr pre = precondition == null ? new Expr.Num(1) : SmtLib.asBoolean(precondition);
        String preSmt = SmtLib.expression(pre);
        SolverResult feasibility = solver.check(Expr.vars(pre), preSmt, false);
        if (feasibility.status() != SolverStatus.SAT) {
            Check check = new Check(Phase.PRECONDITION_FEASIBILITY, Verdict.INCONCLUSIVE,
                    feasibility.status().name(), null, preSmt);
            String reason = feasibility.status() == SolverStatus.UNSAT
                    ? "Precondition is unsatisfiable; refusing a vacuous invariant proof."
                    : "Could not establish precondition satisfiability: " + feasibility.status();
            return new Result(Verdict.INCONCLUSIVE, List.of(check), reason);
        }
        List<Obligation> os = obligations(precondition, loopCondition, invariant, transition, exitProperty);
        List<Check> checks = new ArrayList<>();
        checks.add(new Check(Phase.PRECONDITION_FEASIBILITY, Verdict.PROVED,
                feasibility.status().name(), null, preSmt));
        boolean allProved = true;
        for (Obligation o : os) {
            SolverResult r = solver.check(o.variables(), o.assertion(), true);
            Verdict v = switch (r.status()) {
                case UNSAT -> Verdict.PROVED;
                case SAT -> Verdict.COUNTEREXAMPLE;
                default -> Verdict.INCONCLUSIVE;
            };
            checks.add(new Check(o.phase(), v, r.status().name(), r.model(), o.assertion()));
            if (v != Verdict.PROVED) allProved = false;
            if (v == Verdict.COUNTEREXAMPLE)
                return new Result(Verdict.COUNTEREXAMPLE, List.copyOf(checks),
                    "A counterexample disproves " + o.phase() + ".");
        }
        if (allProved) return new Result(Verdict.PROVED, List.copyOf(checks),
            "Initiation, preservation and exit obligations are all UNSAT.");
        return new Result(Verdict.INCONCLUSIVE, List.copyOf(checks),
            "At least one obligation was not decided by the solver.");
    }

    private static Expr not(Expr e) { return new Expr.Un("!", SmtLib.asBoolean(e)); }
    private static Expr and(Expr... xs) {
        Expr r = SmtLib.asBoolean(xs[0]);
        for (int i = 1; i < xs.length; i++) r = new Expr.Bin("&&", r, SmtLib.asBoolean(xs[i]));
        return r;
    }
}
