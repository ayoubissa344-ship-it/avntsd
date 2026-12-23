package com.avntsd.ir;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.regex.Pattern;

/** Registry of {@link Frontend} implementations. The built-in source frontend is {@code clang}. */
public final class FrontendRegistry {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final Map<String, Frontend> FRONTENDS = new ConcurrentSkipListMap<>();

    static {
        register(new ClangSourceFrontend());
    }

    private FrontendRegistry() {}

    /** Registers a frontend under its own {@code Frontend.id()}. */
    public static void register(Frontend frontend) {
        Objects.requireNonNull(frontend, "frontend");
        String id = frontend.id();
        if (id == null || !ID.matcher(id).matches())
            throw new IllegalArgumentException("frontend id must match " + ID.pattern() + ": " + id);
        if (FRONTENDS.putIfAbsent(id, frontend) != null)
            throw new IllegalArgumentException("frontend already registered: " + id);
    }

    /** Registered identifiers in sorted order. */
    public static Set<String> ids() {
        return Collections.unmodifiableSet(FRONTENDS.keySet());
    }

    /** Returns the frontend registered under {@code id}. */
    public static Frontend get(String id) {
        Frontend frontend = id == null ? null : FRONTENDS.get(id);
        if (frontend == null)
            throw new IllegalArgumentException("unknown frontend '" + id + "'; registered: " + ids());
        return frontend;
    }

    /** Returns the default C/C++ source frontend. */
    public static Frontend source() {
        return get(ClangSourceFrontend.ID);
    }
}
