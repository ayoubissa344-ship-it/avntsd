package com.avntsd.integration.analysis;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import com.avntsd.rules.Rule;
import com.avntsd.solver.SmtLib;
import com.avntsd.symbolic.SymbolicVerifier;
import com.avntsd.solver.SolverBackend;
import com.avntsd.solver.SolverRegistry;
import com.avntsd.solver.SolverResult;
import com.avntsd.solver.SolverStatus;
import com.avntsd.solver.Z3Solver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SymbolicVerificationTest {
    @Test void encodesComparisonsAndLogicalExpressions() {
        Expr e = new Expr.Bin("&&",
                new Expr.Bin(">=", new Expr.Var("x"), new Expr.Num(0)),
                new Expr.Bin("<", new Expr.Var("x"), new Expr.Num(10)));
        assertEquals("(and (>= |x| 0) (< |x| 10))", SmtLib.expression(e));
    }

    @Test void encodesNegativeNumeralsAsSmtTerms() {
        assertEquals("(- 5)", SmtLib.expression(new Expr.Num(-5)));
        assertEquals("(- 9223372036854775808)", SmtLib.expression(new Expr.Num(Long.MIN_VALUE)));
    }

    @Test void substitutesAssignedExpressionsBeforeEncoding() {
        Expr property = new Expr.Bin(">=", new Expr.Var("y"), new Expr.Num(2));
        Expr substituted = SmtLib.substitute(property,
                Map.of("y", new Expr.Bin("+", new Expr.Var("x"), new Expr.Num(1))));
        assertEquals("(>= (+ |x| 1) 2)", SmtLib.expression(substituted));
    }

    @Test void convertsCxxIntegerTruthinessAndBooleanPromotion() {
        assertEquals("(distinct |flag| 0)", SmtLib.expression(SmtLib.asBoolean(new Expr.Var("flag"))));
        Expr promoted = new Expr.Bin("+", new Expr.Bin(">", new Expr.Var("x"), new Expr.Num(0)), new Expr.Num(1));
        assertEquals("(+ (ite (> |x| 0) 1 0) 1)", SmtLib.expression(promoted));
    }

    @Test void missingSolverIsExplicitlyUnavailable() {
        SolverBackend missing = new Z3Solver("avntsd-z3-binary-that-does-not-exist", 100);
        SolverResult r = missing.check(Set.of("x"), "(> |x| 0)", false);
        assertEquals(SolverStatus.UNAVAILABLE, r.status());
    }

    @Test void symbolicVerificationNeverProvesWhenSolverIsMissing() {
        Ir.Function f = new Ir.Function("identity", List.of("x"), "b0",
                Map.of("b0", new Ir.Block("b0", List.of(), new Ir.Return(new Expr.Var("x"), new Ir.Loc(2, 3)))),
                new Ir.Loc(1, 1));
        Ir.Module m = new Ir.Module("sample", "sample.cpp", List.of(f), "sample.avir.json", "abc");
        Rule rule = new Rule("NonNegative", "identity", "return", null,
                new Expr.Bin(">=", new Expr.Var("result"), new Expr.Num(0)),
                "NegativeResult", List.of("source_location", "path"), "rules.rule", 1);
        SymbolicVerifier.Result r = SymbolicVerifier.verify(m, f, rule,
                "avntsd-z3-binary-that-does-not-exist", 100);
        assertEquals(SymbolicVerifier.Status.INCONCLUSIVE, r.status());
        assertEquals("UNAVAILABLE", r.solverStatus());
        assertNotNull(r.smtQuery());
        assertTrue(r.smtQuery().contains("(not (>= |x| 0))"));
        assertFalse(r.solverQueries().isEmpty());
        assertEquals("PATH_FEASIBILITY", r.solverQueries().getFirst().phase());
    }

    @Test void missingReturnValueCannotBeSilentlyVerified() {
        Ir.Loc loc = new Ir.Loc(9, 1);
        Ir.Function f = new Ir.Function("falls_through", List.of("x"), "b0",
                Map.of("b0", new Ir.Block("b0", List.of(), new Ir.Return(null, loc))), loc);
        Ir.Module m = new Ir.Module("sample", "sample.cpp", List.of(f), "sample.avir.json", "abc");
        Rule rule = new Rule("StateNonNegative", "falls_through", "return", null,
                new Expr.Bin(">=", new Expr.Var("x"), new Expr.Num(0)),
                "NegativeState", List.of("source_location"), "rules.rule", 1);
        SymbolicVerifier.Result r = SymbolicVerifier.verify(m, f, rule,
                "avntsd-z3-binary-that-does-not-exist", 100);
        assertEquals(SymbolicVerifier.Status.INCONCLUSIVE, r.status());
        assertTrue(r.message().contains("return has no value"));
    }

    @Test void z3SatAndUnsatIntegrationWhenInstalled() throws Exception {
        boolean installed;
        try { installed = new ProcessBuilder("z3", "-version").start().waitFor() == 0; }
        catch (Exception e) { installed = false; }
        Assumptions.assumeTrue(installed, "Z3 executable is not installed");
        SolverBackend z3 = SolverRegistry.create("z3", 5000);
        SolverResult sat = z3.check(Set.of("x"), "(> |x| 0)");
        assertEquals(SolverStatus.SAT, sat.status());
        assertNotNull(sat.model());
        SolverResult unsat = z3.check(Set.of("x"), "(and (> |x| 0) (< |x| 0))", false);
        assertEquals(SolverStatus.UNSAT, unsat.status());
    }
}
