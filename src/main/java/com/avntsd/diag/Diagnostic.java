package com.avntsd.diag;

import java.util.LinkedHashMap;
import java.util.Map;

/** An explicit diagnostic for invalid or unsupported input. Nothing is ever silently ignored. */
public record Diagnostic(Severity severity, String code, String message, String file, int line, int col) {
    public enum Severity { ERROR, WARNING }

    public static Diagnostic error(String code, String msg, String file, int line, int col) {
        return new Diagnostic(Severity.ERROR, code, msg, file, line, col);
    }
    public static Diagnostic warning(String code, String msg, String file, int line, int col) {
        return new Diagnostic(Severity.WARNING, code, msg, file, line, col);
    }
    public String format() {
        return file + ":" + line + ":" + col + ": " + severity.name().toLowerCase() + "[" + code + "]: " + message;
    }
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("severity", severity.name());
        m.put("code", code);
        m.put("message", message);
        m.put("file", file);
        m.put("line", line);
        m.put("column", col);
        return m;
    }
}
