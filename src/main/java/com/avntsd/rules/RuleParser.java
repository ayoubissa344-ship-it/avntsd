package com.avntsd.rules;

import com.avntsd.diag.Diagnostic;
import com.avntsd.expr.Expr;
import com.avntsd.expr.ExprParser;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Parser + validator for the avntSD rule language (see docs/reference/RULE_LANGUAGE.md for the grammar).
 * Every problem becomes an explicit Diagnostic; a rule with any error is rejected, never silently dropped.
 */
public final class RuleParser {
    private RuleParser() {}

    public static final Set<String> KEYS = new LinkedHashSet<>(List.of(
        "FUNCTION", "AT", "WHEN", "REQUIRE", "VIOLATION", "EVIDENCE",
        "SEVERITY", "CWE", "DESCRIPTION", "RECOMMENDATION"));
    public static final Set<String> SEVERITIES = new LinkedHashSet<>(List.of("CRITICAL", "HIGH", "MEDIUM", "LOW", "INFO"));
    private static final Pattern CWE = Pattern.compile("CWE-[1-9][0-9]{0,5}");
    public static final Set<String> EVIDENCE_ITEMS = new LinkedHashSet<>(List.of("source_location", "conflicting_values", "path", "abstract_state"));
    public static final Set<String> AT_VALUES = new LinkedHashSet<>(List.of("entry", "return"));
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern FUNC = Pattern.compile("\\*|[A-Za-z_][A-Za-z0-9_:]*");

    public record Result(List<Rule> rules, List<Diagnostic> diagnostics) {
        public boolean hasErrors() { return diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR); }
    }

    private record Entry(String value, int line, int col) {}

    private static final class Builder {
        String name;
        int line;
        boolean bad;
        final Map<String, Entry> kv = new LinkedHashMap<>();
    }

    public static Result parse(String text, String file) {
        List<Diagnostic> d = new ArrayList<>();
        List<Rule> rules = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Builder cur = null;
        String[] lines = text.split("\\R", -1);
        for (int n = 1; n <= lines.length; n++) {
            String raw = lines[n - 1];
            String t = stripComment(raw).strip();
            if (t.isEmpty()) continue;
            if (t.equals("RULE") || t.startsWith("RULE ") || t.startsWith("RULE\t")) {
                finish(cur, rules, d, file);
                cur = new Builder();
                cur.line = n;
                cur.name = t.substring(4).strip();
                if (!IDENT.matcher(cur.name).matches()) {
                    d.add(Diagnostic.error("R009", "invalid rule name '" + cur.name + "' (expected an identifier)", file, n, raw.indexOf("RULE") + 6));
                    cur.bad = true;
                } else if (!names.add(cur.name)) {
                    d.add(Diagnostic.error("R008", "duplicate rule name '" + cur.name + "'", file, n, raw.indexOf("RULE") + 6));
                    cur.bad = true;
                }
                continue;
            }
            if (cur == null) {
                d.add(Diagnostic.error("R001", "expected 'RULE <Name>' before rule properties", file, n, 1));
                continue;
            }
            int c = raw.indexOf(':');
            if (c < 0) {
                d.add(Diagnostic.error("R001", "expected 'KEY: value', got '" + t + "'", file, n, 1));
                cur.bad = true;
                continue;
            }
            String key = raw.substring(0, c).strip();
            String val = stripComment(raw.substring(c + 1)).strip();
            int col = val.isEmpty() ? c + 2 : raw.indexOf(val, c + 1) + 1;
            if (!KEYS.contains(key)) {
                d.add(Diagnostic.error("R002", "unknown property '" + key + "' (expected one of " + KEYS + ")", file, n, 1));
                cur.bad = true;
                continue;
            }
            if (cur.kv.containsKey(key)) {
                d.add(Diagnostic.error("R004", "duplicate property '" + key + "' in rule '" + cur.name + "'", file, n, 1));
                cur.bad = true;
                continue;
            }
            cur.kv.put(key, new Entry(val, n, col));
        }
        finish(cur, rules, d, file);
        return new Result(rules, d);
    }

    private static String stripComment(String s) {
        int h = s.indexOf('#');
        int sl = s.indexOf("//");
        int cut = (h < 0) ? sl : (sl < 0 ? h : Math.min(h, sl));
        return cut < 0 ? s : s.substring(0, cut);
    }

    private static void finish(Builder b, List<Rule> rules, List<Diagnostic> d, String file) {
        if (b == null) return;
        int before = d.size();
        for (String req : List.of("FUNCTION", "REQUIRE", "VIOLATION")) {
            if (!b.kv.containsKey(req))
                d.add(Diagnostic.error("R003", "rule '" + b.name + "' is missing required property " + req, file, b.line, 1));
        }
        String fn = null, at = "return", violation = null;
        String severity = "MEDIUM", cwe = null, description = null, recommendation = null;
        Expr when = null, require = null;
        List<String> evidence = new ArrayList<>(List.of("source_location"));

        Entry e = b.kv.get("FUNCTION");
        if (e != null) {
            if (!FUNC.matcher(e.value).matches())
                d.add(Diagnostic.error("R010", "invalid FUNCTION '" + e.value + "' (expected a function name or '*')", file, e.line, e.col));
            else fn = e.value;
        }
        e = b.kv.get("AT");
        if (e != null) {
            if (!AT_VALUES.contains(e.value))
                d.add(Diagnostic.error("R010", "invalid AT '" + e.value + "' (expected one of " + AT_VALUES + ")", file, e.line, e.col));
            else at = e.value;
        }
        e = b.kv.get("VIOLATION");
        if (e != null) {
            if (!IDENT.matcher(e.value).matches())
                d.add(Diagnostic.error("R009", "invalid VIOLATION class '" + e.value + "' (expected an identifier)", file, e.line, e.col));
            else violation = e.value;
        }
        e = b.kv.get("WHEN");
        if (e != null) when = expr(e, "WHEN", file, d);
        e = b.kv.get("REQUIRE");
        if (e != null) require = expr(e, "REQUIRE", file, d);
        e = b.kv.get("SEVERITY");
        if (e != null) {
            severity = e.value.toUpperCase(Locale.ROOT);
            if (!SEVERITIES.contains(severity))
                d.add(Diagnostic.error("R011", "invalid SEVERITY '" + e.value + "' (expected one of " + SEVERITIES + ")", file, e.line, e.col));
        }
        e = b.kv.get("CWE");
        if (e != null) {
            cwe = e.value.toUpperCase(Locale.ROOT);
            if (!CWE.matcher(cwe).matches())
                d.add(Diagnostic.error("R012", "invalid CWE '" + e.value + "' (expected CWE-NNN)", file, e.line, e.col));
        }
        e = b.kv.get("DESCRIPTION");
        if (e != null) {
            description = e.value;
            if (description.isBlank()) d.add(Diagnostic.error("R013", "DESCRIPTION must not be empty", file, e.line, e.col));
        }
        e = b.kv.get("RECOMMENDATION");
        if (e != null) {
            recommendation = e.value;
            if (recommendation.isBlank()) d.add(Diagnostic.error("R014", "RECOMMENDATION must not be empty", file, e.line, e.col));
        }
        e = b.kv.get("EVIDENCE");
        if (e != null) {
            evidence = new ArrayList<>();
            for (String item : e.value.split("[\\s,]+")) {
                if (item.isEmpty()) continue;
                if (!EVIDENCE_ITEMS.contains(item))
                    d.add(Diagnostic.error("R007", "unknown EVIDENCE item '" + item + "' (expected " + EVIDENCE_ITEMS + ")", file, e.line, e.col));
                else if (!evidence.contains(item)) evidence.add(item);
            }
            if (!evidence.contains("source_location")) evidence.add(0, "source_location"); // always reported
        }
        if (when != null && Expr.vars(when).contains("result"))
            d.add(Diagnostic.error("R006", "'result' is not defined in WHEN (the precondition is assumed at function entry)", file, b.kv.get("WHEN").line, b.kv.get("WHEN").col));
        if (require != null && at.equals("entry") && Expr.vars(require).contains("result"))
            d.add(Diagnostic.error("R006", "'result' is only defined for AT: return", file, b.kv.get("REQUIRE").line, b.kv.get("REQUIRE").col));

        if (!b.bad && d.size() == before && fn != null && require != null && violation != null)
            rules.add(new Rule(b.name, fn, at, when, require, violation, List.copyOf(evidence), severity,
                    cwe, description, recommendation, file, b.line));
    }

    private static Expr expr(Entry e, String key, String file, List<Diagnostic> d) {
        Expr x;
        try {
            x = ExprParser.parse(e.value);
        } catch (ExprParser.ExprException ex) {
            d.add(Diagnostic.error("R001", "syntax error in " + key + ": " + ex.getMessage(), file, e.line, e.col + ex.col - 1));
            return null;
        }
        try {
            Ty t = typeOf(x);
            if (t != Ty.BOOL) {
                d.add(Diagnostic.error("R005", key + " must be a boolean expression (comparison or logical), but '" + Expr.show(x) + "' is an integer expression", file, e.line, e.col));
                return null;
            }
        } catch (TypeError te) {
            d.add(Diagnostic.error("R005", "type error in " + key + ": " + te.getMessage(), file, e.line, e.col));
            return null;
        }
        return x;
    }

    enum Ty { INT, BOOL }

    static final class TypeError extends Exception {
        private static final long serialVersionUID = 1L;
        TypeError(String m) { super(m); }
    }

    static Ty typeOf(Expr e) throws TypeError {
        return switch (e) {
            case Expr.Num n -> Ty.INT;
            case Expr.Cast c -> typeOf(c.value());
            case Expr.Var v -> Ty.INT;
            case Expr.Un u -> {
                Ty t = typeOf(u.e());
                Ty want = u.op().equals("-") ? Ty.INT : Ty.BOOL;
                if (t != want) throw new TypeError("operator '" + u.op() + "' expects " + name(want) + " operand but '" + Expr.show(u.e()) + "' is " + name(t));
                yield want;
            }
            case Expr.Bin b -> {
                Ty l = typeOf(b.l()), r = typeOf(b.r());
                String op = b.op();
                if (op.equals("&&") || op.equals("||")) {
                    if (l != Ty.BOOL || r != Ty.BOOL)
                        throw new TypeError("operator '" + op + "' expects boolean operands but got " + name(l) + " '" + Expr.show(b.l()) + "' and " + name(r) + " '" + Expr.show(b.r()) + "'");
                    yield Ty.BOOL;
                }
                if (l != Ty.INT || r != Ty.INT)
                    throw new TypeError("operator '" + op + "' expects integer operands but got " + name(l) + " '" + Expr.show(b.l()) + "' and " + name(r) + " '" + Expr.show(b.r()) + "'");
                yield (op.equals("+") || op.equals("-") || op.equals("*")) ? Ty.INT : Ty.BOOL;
            }
        };
    }

    private static String name(Ty t) { return t == Ty.INT ? "integer" : "boolean"; }
}
