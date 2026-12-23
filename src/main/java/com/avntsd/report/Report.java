package com.avntsd.report;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Analyzer;
import com.avntsd.engine.Engine;
import com.avntsd.engine.Finding;
import com.avntsd.json.Json;
import java.util.*;

public final class Report {
    private Report() {}

    public static final String NOTICE =
        "VERIFIED means the stated property was established within the analysis model and its assumptions. "
      + "The absence of VIOLATION findings is not a proof that the program is correct.";

    public static Map<Finding.Status, Integer> summary(List<Finding> fs) {
        Map<Finding.Status, Integer> m = new EnumMap<>(Finding.Status.class);
        for (Finding.Status s : Finding.Status.values()) m.put(s, 0);
        for (Finding f : fs) m.merge(f.status(), 1, Integer::sum);
        return m;
    }

    public static String json(Analyzer.Result r, String command) { return json(r, command, List.of()); }

    public static String json(Analyzer.Result r, String command, List<Diagnostic> extraDiagnostics) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", "avntsd-report/1");
        Map<String, Object> tool = new LinkedHashMap<>();
        tool.put("name", "avntSD");
        tool.put("version", Engine.VERSION);
        root.put("tool", tool);
        root.put("command", command);
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("irModules", r.irInputs());
        inputs.put("ruleFiles", r.ruleInputs());
        root.put("inputs", inputs);
        Map<String, Object> sum = new LinkedHashMap<>();
        summary(r.findings()).forEach((k, v) -> sum.put(k.name(), v));
        root.put("summary", sum);
        List<Diagnostic> allDiagnostics = new ArrayList<>(extraDiagnostics);
        allDiagnostics.addAll(r.diagnostics());
        root.put("diagnostics", allDiagnostics.stream().map(Diagnostic::toMap).toList());
        root.put("findings", r.findings().stream().map(Finding::toMap).toList());
        if (r.projectMemorySsa() != null) {
            root.put("crossTuMemorySsa", r.projectMemorySsa().report());
            root.put("memoryEvidenceGraph", Map.of("nodes", r.projectMemorySsa().evidenceNodes(), "edges", r.projectMemorySsa().evidenceEdges()));
        }
        root.put("notice", NOTICE);
        return Json.write(root, true);
    }

    public static String text(Analyzer.Result r, String command) {
        StringBuilder b = new StringBuilder();
        b.append("avntSD ").append(Engine.VERSION).append(" - analysis report\n");
        b.append("command: ").append(command).append('\n');
        b.append("modules: ").append(r.irInputs().size()).append("   rule files: ").append(r.ruleInputs().size())
         .append("   findings: ").append(r.findings().size()).append("\n\n");
        for (Diagnostic d : r.diagnostics()) b.append(d.format()).append('\n');
        if (!r.diagnostics().isEmpty()) b.append('\n');
        for (Finding f : r.findings()) {
            b.append('[').append(f.status()).append("] ").append(f.ruleId());
            if (!f.classification().equals("NONE")) b.append(" / ").append(f.classification());
            b.append(" [").append(f.ruleSeverity()).append(']');
            if (f.cwe() != null) b.append(" ").append(f.cwe());
            b.append('\n');
            b.append("  function: ").append(f.function()).append("   location: ").append(f.file()).append(':').append(f.line()).append(':').append(f.column()).append('\n');
            if (f.snippet() != null) b.append(String.format("  %4d | %s%n", f.line(), f.snippet().stripTrailing()));
            b.append("  confidence: ").append(f.confidence()).append('\n');
            b.append("  ").append(f.message()).append('\n');
            if (f.shows("conflicting_values") && f.conflictingValues() != null) {
                b.append("  conflicting values: ").append(f.conflictingValues()).append('\n');
            }
            if (f.shows("path") && !f.path().isEmpty()) b.append("  path: ").append(String.join(" -> ", f.path())).append('\n');
            if (f.shows("abstract_state") && f.abstractState() != null) b.append("  abstract state: ").append(f.abstractState()).append('\n');
            b.append('\n');
        }
        Map<Finding.Status, Integer> s = summary(r.findings());
        b.append("Summary: ");
        StringJoiner j = new StringJoiner(", ");
        s.forEach((k, v) -> j.add(v + " " + k));
        b.append(j).append('\n');
        b.append("Note: ").append(NOTICE).append('\n');
        b.append("Assumptions common to all findings (see --format json for the full list): non-relational scalar intervals, mathematical integer interval arithmetic, represented local abstract-memory operations only, and fail-closed handling of unsupported effects.\n");
        return b.toString();
    }
}
