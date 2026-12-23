package com.avntsd.solver;

/**
 * Result of one solver query.
 *
 * @param status        decisive outcome or the reason no decision was reached
 * @param model         solver model text for {@code SAT}, otherwise {@code null}
 * @param output        raw solver output retained for evidence
 * @param elapsedMs     wall-clock duration including solver start-up
 * @param solverVersion first line of the solver's version banner, {@code "unavailable"} if it did not start
 */
public record SolverResult(SolverStatus status, String model, String output, long elapsedMs, String solverVersion) {}
