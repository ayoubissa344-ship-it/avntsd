package com.avntsd.engine;

import java.util.*;

/** One evaluated (module, function, rule) triple together with its technical evidence. */
public record Finding(String ruleId, String classification, String ruleSeverity, String cwe,
                      String description, String recommendation, Status status, String confidence,
                      String module, String function, String file, int line, int column, String message,
                      List<String> path, Map<String, Object> conflictingValues, Map<String, Object> abstractState,
                      List<String> assumptions, Map<String, Object> stats, Map<String, String> reproducibility,
                      List<String> evidence, String snippet) {

    public enum Status { VIOLATION, POTENTIAL, VERIFIED, INCONCLUSIVE }

    /** Backwards-compatible constructor for findings produced by older integrations. */
    public Finding(String ruleId, String classification, Status status, String confidence,
                   String module, String function, String file, int line, int column, String message,
                   List<String> path, Map<String, Object> conflictingValues, Map<String, Object> abstractState,
                   List<String> assumptions, Map<String, Object> stats, Map<String, String> reproducibility,
                   List<String> evidence, String snippet) {
        this(ruleId, classification, "MEDIUM", null, null, null, status, confidence, module, function,
                file, line, column, message, path, conflictingValues, abstractState, assumptions,
                stats, reproducibility, evidence, snippet);
    }

    public Finding withSnippet(String s) {
        return new Finding(ruleId, classification, ruleSeverity, cwe, description, recommendation,
                status, confidence, module, function, file, line, column, message, path,
                conflictingValues, abstractState, assumptions, stats, reproducibility, evidence, s);
    }

    public boolean shows(String item) { return evidence.contains(item); }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ruleId", ruleId);
        m.put("status", status);
        m.put("classification", classification);
        m.put("ruleSeverity", ruleSeverity);
        if (cwe != null) m.put("cwe", cwe);
        if (description != null) m.put("description", description);
        if (recommendation != null) m.put("recommendation", recommendation);
        m.put("confidence", confidence);
        m.put("module", module);
        m.put("function", function);
        Map<String, Object> loc = new LinkedHashMap<>();
        loc.put("file", file);
        loc.put("line", line);
        loc.put("column", column);
        m.put("location", loc);
        m.put("message", message);
        if (snippet != null) m.put("sourceLine", snippet);
        if (shows("path") && !path.isEmpty()) m.put("path", path);
        if (shows("conflicting_values") && conflictingValues != null) m.put("conflictingValues", conflictingValues);
        if (shows("abstract_state") && abstractState != null) m.put("abstractState", abstractState);
        m.put("assumptions", assumptions);
        m.put("analysisStats", stats);
        m.put("reproducibility", reproducibility);
        return m;
    }
}
