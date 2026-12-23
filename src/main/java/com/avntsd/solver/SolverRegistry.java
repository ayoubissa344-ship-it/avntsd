package com.avntsd.solver;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Pattern;

/** Registry of {@link SolverBackend} factories. The built-in backend is {@code z3}. */
public final class SolverRegistry {
    /** Identifier of the backend used when none is requested. */
    public static final String DEFAULT_ID = "z3";

    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final Map<String, Factory> FACTORIES = new ConcurrentSkipListMap<>();

    static {
        FACTORIES.put(DEFAULT_ID, Z3Solver::new);
    }

    private SolverRegistry() {}

    /** Creates a configured backend instance. */
    @FunctionalInterface
    public interface Factory {
        SolverBackend create(String executable, long timeoutMs);
    }

    /** Registers a backend factory under a new identifier. */
    public static void register(String id, Factory factory) {
        Objects.requireNonNull(factory, "factory");
        if (id == null || !ID.matcher(id).matches())
            throw new IllegalArgumentException("solver id must match " + ID.pattern() + ": " + id);
        if (FACTORIES.putIfAbsent(id, factory) != null)
            throw new IllegalArgumentException("solver already registered: " + id);
    }

    /** Registered identifiers in sorted order. */
    public static Set<String> ids() {
        return Collections.unmodifiableSet(FACTORIES.keySet());
    }

    /** Creates the backend registered under {@code id}. */
    public static SolverBackend create(String id, String executable, long timeoutMs) {
        Factory factory = id == null ? null : FACTORIES.get(id);
        if (factory == null)
            throw new IllegalArgumentException("unknown solver backend '" + id + "'; registered: " + ids());
        return factory.create(Objects.requireNonNull(executable, "executable"), timeoutMs);
    }

    /** Creates the default backend for the given executable. */
    public static SolverBackend create(String executable, long timeoutMs) {
        return create(DEFAULT_ID, executable, timeoutMs);
    }
}
