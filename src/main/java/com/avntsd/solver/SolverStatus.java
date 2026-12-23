package com.avntsd.solver;

/** Outcome of one satisfiability query. Only {@code SAT} and {@code UNSAT} are decisive. */
public enum SolverStatus { SAT, UNSAT, UNKNOWN, TIMEOUT, UNAVAILABLE, ERROR }
