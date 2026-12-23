package com.avntsd.report;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Engine;
import com.avntsd.engine.Finding;
import com.avntsd.json.Json;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;

/** SARIF 2.1.0 export for code-scanning platforms and CI systems. */
public final class SarifReport {
    private SarifReport() {}

    public static String fromFindings(List<Finding> findings, List<Diagnostic> diagnostics, String command) {
        List<Map<String, Object>> values = findings.stream().map(Finding::toMap).toList();
        return render(values, diagnostics.stream().map(Diagnostic::toMap).toList(), command);
    }

    public static String fromSymbolicFindings(List<Map<String, Object>> findings,
                                               List<Diagnostic> diagnostics, String command) {
        return render(findings, diagnostics.stream().map(Diagnostic::toMap).toList(), command);
    }

    private static String render(List<Map<String, Object>> findings,
                                 List<Map<String, Object>> diagnostics, String command) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String status : List.of("VIOLATION", "POTENTIAL", "VERIFIED", "INCONCLUSIVE")) counts.put(status, 0);
        LinkedHashMap<String, Integer> ruleIndexes = new LinkedHashMap<>();
        List<Map<String, Object>> rules = new ArrayList<>();
        List<Map<String, Object>> results = new ArrayList<>();

        for (Map<String, Object> finding : findings) {
            String status = string(finding.get("status"), "INCONCLUSIVE").toUpperCase(Locale.ROOT);
            counts.merge(status, 1, Integer::sum);
            if (status.equals("VERIFIED")) continue;
            String ruleId = string(finding.get("ruleId"), "AVNTSD-GENERAL");
            int ruleIndex = ruleIndexes.computeIfAbsent(ruleId, id -> {
                int next = rules.size();
                Map<String, Object> descriptor = new LinkedHashMap<>();
                descriptor.put("id", id);
                descriptor.put("name", id);
                String severity = string(finding.get("ruleSeverity"), "MEDIUM").toUpperCase(Locale.ROOT);
                String description = string(finding.get("description"), string(finding.get("classification"), "Static analysis finding"));
                descriptor.put("shortDescription", Map.of("text", description));
                descriptor.put("defaultConfiguration", Map.of("level", severityLevel(severity)));
                List<String> tags = new ArrayList<>(List.of("security", "static-analysis"));
                if (finding.get("cwe") instanceof String cwe) tags.add("external/cwe/" + cwe.toLowerCase(Locale.ROOT));
                Map<String, Object> ruleProperties = new LinkedHashMap<>();
                ruleProperties.put("tags", tags);
                ruleProperties.put("avntsdSeverity", severity);
                if (finding.get("cwe") != null) ruleProperties.put("cwe", finding.get("cwe"));
                descriptor.put("properties", ruleProperties);
                if (finding.get("cwe") instanceof String cwe && cwe.matches("CWE-[1-9][0-9]{0,5}"))
                    descriptor.put("helpUri", "https://cwe.mitre.org/data/definitions/" + cwe.substring(4) + ".html");
                if (finding.get("recommendation") instanceof String recommendation && !recommendation.isBlank())
                    descriptor.put("help", Map.of("text", recommendation));
                rules.add(descriptor);
                return next;
            });

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ruleId", ruleId);
            result.put("ruleIndex", ruleIndex);
            String ruleSeverity = string(finding.get("ruleSeverity"), "MEDIUM").toUpperCase(Locale.ROOT);
            result.put("level", level(status, ruleSeverity));
            result.put("kind", kind(status));
            result.put("message", Map.of("text", string(finding.get("message"), "avntSD finding")));

            String file = string(finding.get("file"), "");
            int line = integer(finding.get("line"), 0);
            int column = integer(finding.get("column"), 0);
            Object locationObject = finding.get("location");
            if (locationObject instanceof Map<?, ?> loc) {
                file = string(loc.get("file"), file);
                line = integer(loc.get("line"), line);
                column = integer(loc.get("column"), column);
            }
            if (!file.isBlank()) {
                Map<String, Object> artifact = new LinkedHashMap<>();
                artifact.put("uri", uri(file));
                artifact.put("uriBaseId", "%SRCROOT%");
                Map<String, Object> physical = new LinkedHashMap<>();
                physical.put("artifactLocation", artifact);
                if (line > 0) {
                    Map<String, Object> region = new LinkedHashMap<>();
                    region.put("startLine", line);
                    if (column > 0) region.put("startColumn", column);
                    Object sourceLine = finding.get("sourceLine");
                    if (sourceLine instanceof String source && !source.isBlank())
                        region.put("snippet", Map.of("text", source));
                    physical.put("region", region);
                }
                Map<String, Object> loc = new LinkedHashMap<>();
                loc.put("physicalLocation", physical);
                result.put("locations", List.of(loc));
            }

            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("avntsdStatus", status);
            copy(finding, properties, "classification", "confidence", "function", "solverStatus",
                    "solverVersion", "solverTimeMs", "pathsChecked", "explorationComplete",
                    "path", "counterexampleModel", "nativeReplay", "interproceduralSummary",
                    "assumptions", "irSha256", "ruleSha256", "sourceSha256", "ruleFile", "ruleLine",
                    "solverQueries", "analysisStats", "reproducibility", "abstractState", "conflictingValues", "evidence");
            if (!properties.isEmpty()) result.put("properties", properties);
            Object function = finding.get("function");
            if (function instanceof String name && !name.isBlank()) {
                result.put("logicalLocations", List.of(Map.of("name", name, "kind", "function")));
            }
            results.add(result);
        }

        List<Map<String, Object>> notifications = new ArrayList<>();
        boolean executionSuccessful = true;
        for (Map<String, Object> diagnostic : diagnostics) {
            String severity = string(diagnostic.get("severity"), "WARNING");
            if (severity.equalsIgnoreCase("ERROR")) executionSuccessful = false;
            Map<String, Object> notification = new LinkedHashMap<>();
            notification.put("level", severity.equalsIgnoreCase("ERROR") ? "error" : "warning");
            notification.put("descriptor", Map.of("id", string(diagnostic.get("code"), "AVNTSD-DIAGNOSTIC")));
            notification.put("message", Map.of("text", string(diagnostic.get("message"), "Analysis diagnostic")));
            notifications.add(notification);
        }

        Map<String, Object> driver = new LinkedHashMap<>();
        driver.put("name", "avntSD");
        driver.put("semanticVersion", Engine.VERSION);
        driver.put("rules", rules);
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("tool", Map.of("driver", driver));
        run.put("results", results);
        run.put("originalUriBaseIds", Map.of("%SRCROOT%", Map.of("uri", sourceRoot())));
        Map<String, Object> invocation = new LinkedHashMap<>();
        invocation.put("executionSuccessful", executionSuccessful);
        invocation.put("commandLine", command);
        if (!notifications.isEmpty()) invocation.put("toolExecutionNotifications", notifications);
        run.put("invocations", List.of(invocation));
        run.put("properties", Map.of("avntsdSummary", counts, "totalFindings", findings.size()));

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("$schema", "https://json.schemastore.org/sarif-2.1.0.json");
        root.put("version", "2.1.0");
        root.put("runs", List.of(run));
        return Json.write(root, true);
    }

    private static String level(String status, String severity) {
        return switch (status) {
            case "VIOLATION" -> severityLevel(severity);
            case "POTENTIAL" -> "warning";
            default -> "note";
        };
    }

    private static String severityLevel(String severity) {
        return switch (severity) {
            case "CRITICAL", "HIGH" -> "error";
            case "LOW", "INFO" -> "note";
            default -> "warning";
        };
    }

    private static String kind(String status) {
        return switch (status) {
            case "VIOLATION" -> "fail";
            case "POTENTIAL" -> "review";
            default -> "informational";
        };
    }

    private static void copy(Map<String, Object> from, Map<String, Object> to, String... keys) {
        for (String key : keys) if (from.containsKey(key) && from.get(key) != null) to.put(key, from.get(key));
    }

    private static String string(Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static int integer(Object value, int fallback) {
        if (value instanceof Number n) return n.intValue();
        try { return value == null ? fallback : Integer.parseInt(String.valueOf(value)); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    private static String sourceRoot() {
        String uri = Path.of("").toAbsolutePath().normalize().toUri().toString();
        return uri.endsWith("/") ? uri : uri + "/";
    }

    private static String uri(String file) {
        try {
            Path path = Path.of(file);
            Path cwd = Path.of("").toAbsolutePath().normalize();
            if (path.isAbsolute()) {
                Path normalized = path.normalize();
                if (normalized.startsWith(cwd))
                    return new URI(null, null, cwd.relativize(normalized).toString().replace('\\', '/'), null).toASCIIString();
                return normalized.toUri().toString();
            }
            return new URI(null, null, path.normalize().toString().replace('\\', '/'), null).toASCIIString();
        } catch (Exception ignored) {
            return file.replace('\\', '/').replace(" ", "%20");
        }
    }
}
