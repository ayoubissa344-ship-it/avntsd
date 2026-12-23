package com.avntsd.solver;

import java.util.Set;

/**
 * Extension point for SMT solvers.
 *
 * <p>Verification engines depend on this interface only. An implementation MUST be thread-safe,
 * MUST bound every query by {@code timeoutMs()}, and MUST map every failure (missing binary,
 * timeout, malformed output, resource limit) to a non-decisive {@link SolverStatus}. It MUST NOT
 * report {@code UNSAT} or {@code SAT} unless the solver said so.
 */
public interface SolverBackend {
    /** Stable lower-case identifier used for registration, for example {@code z3}. */
    String id();

    /** Per-query wall-clock budget in milliseconds. */
    long timeoutMs();

    /**
     * Checks one boolean assertion over unbounded integer variables.
     *
     * @param intVariables names declared with sort {@code Int}
     * @param assertion    SMT-LIB2 boolean term
     * @param fetchModel   request a model when the result is {@code SAT}
     */
    SolverResult check(Set<String> intVariables, String assertion, boolean fetchModel);

    /** Checks an assertion and requests a model on {@code SAT}. */
    default SolverResult check(Set<String> intVariables, String assertion) {
        return check(intVariables, assertion, true);
    }

    /**
     * Executes a complete caller-authored SMT-LIB2 script, such as a typed QF_BV query, without
     * adding declarations. The script MUST contain {@code (check-sat)}.
     */
    SolverResult checkScript(String smtLib2Script);
}
