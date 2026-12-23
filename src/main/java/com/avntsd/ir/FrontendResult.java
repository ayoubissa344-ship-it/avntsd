package com.avntsd.ir;

import com.avntsd.diag.Diagnostic;
import java.nio.file.Path;
import java.util.List;

/**
 * Output of one source-frontend run: the normalized IR modules that were produced and every
 * diagnostic for input that was rejected or only partially lowered.
 */
public record FrontendResult(List<Path> irFiles, List<Diagnostic> diagnostics) {
    public FrontendResult {
        irFiles = List.copyOf(irFiles);
        diagnostics = List.copyOf(diagnostics);
    }

    /** {@code true} when at least one diagnostic has severity {@code ERROR}. */
    public boolean hasErrors() {
        return diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
    }
}
