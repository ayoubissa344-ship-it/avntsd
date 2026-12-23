package com.avntsd.analysis;

import com.avntsd.solver.SolverBackend;
import com.avntsd.solver.SolverRegistry;
import com.avntsd.solver.SolverResult;
import java.math.BigInteger;
import java.util.Objects;
import com.avntsd.lang.CppIntegerModel;

/** Small QF_BV proof kernel for fixed-width arithmetic. Inputs are bit-vector terms. */
public final class BitVectorVerification {
    private BitVectorVerification() {}
    public enum Verdict { PROVED, COUNTEREXAMPLE, INCONCLUSIVE }
    public record Result(Verdict verdict, String solverStatus, String query, String solverOutput,
                         String solverVersion, long elapsedMs) {}

    /** Proves that signed addition cannot overflow for the supplied constraints. */
    public static Result proveNoSignedAddOverflow(String solver, long timeoutMs,
                                                   CppIntegerModel.IntegerType type,
                                                   String constraints, String left, String right) {
        return proveNoSignedAddOverflow(SolverRegistry.create(solver, timeoutMs), type, constraints, left, right);
    }

    /** Proves that signed addition cannot overflow for the supplied constraints. */
    public static Result proveNoSignedAddOverflow(SolverBackend solver,
                                                   CppIntegerModel.IntegerType type,
                                                   String constraints, String left, String right) {
        Objects.requireNonNull(type);
        if (!type.signed()) throw new IllegalArgumentException("signed type required");
        String query = header(type.bits(), constraints, solver.timeoutMs()) +
                "(assert " + CppIntegerModel.signedAddOverflow(type, left, right) + ")\n(check-sat)\n";
        return decide(solver, query);
    }

    /** Proves that unsigned addition has the expected modular result under constraints. */
    public static Result proveUnsignedAddResult(String solver, long timeoutMs,
                                                CppIntegerModel.IntegerType type,
                                                String constraints, String left, String right,
                                                BigInteger expected) {
        return proveUnsignedAddResult(SolverRegistry.create(solver, timeoutMs), type, constraints, left, right, expected);
    }

    /** Proves that unsigned addition has the expected modular result under constraints. */
    public static Result proveUnsignedAddResult(SolverBackend solver,
                                                CppIntegerModel.IntegerType type,
                                                String constraints, String left, String right,
                                                BigInteger expected) {
        Objects.requireNonNull(type); Objects.requireNonNull(expected);
        if (type.signed()) throw new IllegalArgumentException("unsigned type required");
        if (expected.signum() < 0 || expected.compareTo(type.max()) > 0)
            throw new IllegalArgumentException("expected result is outside destination type");
        String result = CppIntegerModel.bvAdd(type, left, right);
        String query = header(type.bits(), constraints, solver.timeoutMs()) +
                "(assert (distinct " + result + " (_ bv" + expected + " " + type.bits() + ")))\n(check-sat)\n";
        return decide(solver, query);
    }


    /** Proves that signed subtraction cannot overflow under the supplied constraints. */
    public static Result proveNoSignedSubOverflow(String solver, long timeoutMs,
                                                   CppIntegerModel.IntegerType type,
                                                   String constraints, String left, String right) {
        return proveNoSignedSubOverflow(SolverRegistry.create(solver, timeoutMs), type, constraints, left, right);
    }

    /** Proves that signed subtraction cannot overflow under the supplied constraints. */
    public static Result proveNoSignedSubOverflow(SolverBackend solver,
                                                   CppIntegerModel.IntegerType type,
                                                   String constraints, String left, String right) {
        Objects.requireNonNull(type);
        if (!type.signed()) throw new IllegalArgumentException("signed type required");
        String query = header(type.bits(), constraints, solver.timeoutMs()) +
                "(assert " + CppIntegerModel.signedSubOverflow(type, left, right) + ")\n(check-sat)\n";
        return decide(solver, query);
    }

    /** Proves that unsigned subtraction does not underflow under the supplied constraints. */
    public static Result proveNoUnsignedSubUnderflow(String solver, long timeoutMs,
                                                      CppIntegerModel.IntegerType type,
                                                      String constraints, String left, String right) {
        return proveNoUnsignedSubUnderflow(SolverRegistry.create(solver, timeoutMs), type, constraints, left, right);
    }

    /** Proves that unsigned subtraction does not underflow under the supplied constraints. */
    public static Result proveNoUnsignedSubUnderflow(SolverBackend solver,
                                                      CppIntegerModel.IntegerType type,
                                                      String constraints, String left, String right) {
        Objects.requireNonNull(type);
        if (type.signed()) throw new IllegalArgumentException("unsigned type required");
        String query = header(type.bits(), constraints, solver.timeoutMs()) +
                "(assert " + CppIntegerModel.unsignedSubUnderflow(type, left, right) + ")\n(check-sat)\n";
        return decide(solver, query);
    }

    private static String header(int bits, String constraints, long timeoutMs) {
        if (bits < 1 || bits > 256) throw new IllegalArgumentException("unsupported bit width");
        if (timeoutMs < 1) throw new IllegalArgumentException("timeoutMs must be positive");
        return "(set-logic QF_BV)\n(set-option :timeout " + timeoutMs + ")\n" +
                "(declare-fun x () (_ BitVec " + bits + "))\n" +
                "(declare-fun y () (_ BitVec " + bits + "))\n" +
                (constraints == null || constraints.isBlank() ? "" : "(assert " + constraints + ")\n");
    }
    private static Result decide(SolverBackend solver, String query) {
        Objects.requireNonNull(solver, "solver");
        SolverResult r = solver.checkScript(query);
        Verdict v = switch (r.status()) {
            case UNSAT -> Verdict.PROVED;
            case SAT -> Verdict.COUNTEREXAMPLE;
            default -> Verdict.INCONCLUSIVE;
        };
        return new Result(v, r.status().name(), query, r.output(), r.solverVersion(), r.elapsedMs());
    }
}
