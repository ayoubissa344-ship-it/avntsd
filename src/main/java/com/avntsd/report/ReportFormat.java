package com.avntsd.report;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Analyzer;
import java.util.List;

/**
 * Extension point for scan report formats.
 *
 * <p>An implementation renders a completed analysis. It MUST be deterministic for equal input,
 * MUST include every finding and every diagnostic it is given, and MUST NOT turn an uncertain
 * finding into a clean result. Invalid-input and no-IR outcomes are rendered by the command itself.
 */
public interface ReportFormat {
    /** Stable lower-case identifier used by {@code --format}, for example {@code sarif}. */
    String id();

    /** Renders a completed analysis, including its trailing newline. */
    String render(Input input);

    /**
     * Data of a completed scan.
     *
     * @param result              analyzer result with findings and analysis diagnostics
     * @param command             full command line recorded in the report
     * @param frontendDiagnostics diagnostics produced while lowering sources to IR
     */
    record Input(Analyzer.Result result, String command, List<Diagnostic> frontendDiagnostics) {
        public Input {
            frontendDiagnostics = List.copyOf(frontendDiagnostics);
        }
    }
}
