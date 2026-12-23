package com.avntsd.ir;

import java.io.IOException;

/**
 * Extension point for source-language frontends.
 *
 * <p>A frontend turns project sources into normalized IR files ({@code *.avir.json}) that every
 * analysis consumes. Implementations MUST be stateless or thread-safe, MUST NOT execute project
 * code, and MUST report every construct they cannot lower as a diagnostic instead of dropping it
 * silently: an unsupported construct is an uncertainty, never a clean result.
 */
public interface Frontend {
    /** Stable lower-case identifier used for registration, for example {@code clang}. */
    String id();

    /** Lowers the sources selected by {@code request} and reports every rejected construct. */
    FrontendResult generate(FrontendRequest request) throws IOException;
}
