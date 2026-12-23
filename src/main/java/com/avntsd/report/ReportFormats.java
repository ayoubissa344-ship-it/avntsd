package com.avntsd.report;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Registry of {@link ReportFormat} implementations; the built-in formats are {@code text}, {@code json} and {@code sarif}. */
public final class ReportFormats {
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,31}");
    private static final Map<String, ReportFormat> FORMATS = new LinkedHashMap<>();

    static {
        register(new Builtin("text", in -> {
            StringBuilder sb = new StringBuilder();
            in.frontendDiagnostics().forEach(d -> sb.append(d.format()).append('\n'));
            return sb.append(Report.text(in.result(), in.command())).toString();
        }));
        register(new Builtin("json", in -> Report.json(in.result(), in.command(), in.frontendDiagnostics()) + "\n"));
        register(new Builtin("sarif", in ->
            SarifReport.fromFindings(in.result().findings(), in.frontendDiagnostics(), in.command()) + "\n"));
    }

    private ReportFormats() {}

    private record Builtin(String id, java.util.function.Function<ReportFormat.Input, String> renderer) implements ReportFormat {
        @Override public String render(ReportFormat.Input input) { return renderer.apply(input); }
    }

    /** Registers a format under its own identifier; duplicates and malformed identifiers are rejected. */
    public static synchronized void register(ReportFormat format) {
        Objects.requireNonNull(format, "format");
        String id = format.id();
        if (id == null || !ID.matcher(id).matches())
            throw new IllegalArgumentException("report format id must match " + ID.pattern() + ": " + id);
        if (FORMATS.putIfAbsent(id, format) != null)
            throw new IllegalArgumentException("report format already registered: " + id);
    }

    /** Registered identifiers in registration order. */
    public static synchronized List<String> ids() {
        return new ArrayList<>(FORMATS.keySet());
    }

    /** Returns the format registered under {@code id}, or {@code null}. */
    public static synchronized ReportFormat find(String id) {
        return FORMATS.get(id);
    }

    /** Human-readable list such as {@code text, json, or sarif}. */
    public static String describe() {
        List<String> ids = ids();
        if (ids.size() == 1) return ids.getFirst();
        return String.join(", ", ids.subList(0, ids.size() - 1)) + ", or " + ids.getLast();
    }
}
