package com.avntsd.json;

import java.util.*;

/** Minimal strict JSON reader/writer (the runtime core remains dependency-free; Jackson can replace this implementation behind the seam). */
public final class Json {
    private Json() {}

    public static final class JsonException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public JsonException(String m) { super(m); }
    }

    public static Object parse(String s) {
        P p = new P(s);
        p.ws();
        Object v = p.value();
        p.ws();
        if (p.i != s.length()) throw p.err("unexpected trailing content");
        return v;
    }

    private static final class P {
        final String s;
        int i = 0;
        P(String s) { this.s = s; }

        JsonException err(String m) {
            int line = 1, col = 1;
            for (int k = 0; k < Math.min(i, s.length()); k++) {
                if (s.charAt(k) == '\n') { line++; col = 1; } else col++;
            }
            return new JsonException(m + " (line " + line + ", col " + col + ")");
        }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }

        Object value() {
            if (i >= s.length()) throw err("unexpected end of input");
            char c = s.charAt(i);
            switch (c) {
                case '{': return obj();
                case '[': return arr();
                case '"': return str();
                case 't': return lit("true", Boolean.TRUE);
                case 'f': return lit("false", Boolean.FALSE);
                case 'n': return lit("null", null);
                default:
                    if (c == '-' || Character.isDigit(c)) return num();
                    throw err("unexpected character '" + c + "'");
            }
        }
        Object lit(String w, Object v) {
            if (s.startsWith(w, i)) { i += w.length(); return v; }
            throw err("invalid literal");
        }
        Map<String, Object> obj() {
            i++;
            Map<String, Object> m = new LinkedHashMap<>();
            ws();
            if (peek('}')) { i++; return m; }
            while (true) {
                ws();
                if (!peek('"')) throw err("expected string key");
                String k = str();
                ws();
                if (!peek(':')) throw err("expected ':'");
                i++;
                ws();
                m.put(k, value());
                ws();
                if (peek(',')) { i++; continue; }
                if (peek('}')) { i++; return m; }
                throw err("expected ',' or '}'");
            }
        }
        List<Object> arr() {
            i++;
            List<Object> l = new ArrayList<>();
            ws();
            if (peek(']')) { i++; return l; }
            while (true) {
                ws();
                l.add(value());
                ws();
                if (peek(',')) { i++; continue; }
                if (peek(']')) { i++; return l; }
                throw err("expected ',' or ']'");
            }
        }
        String str() {
            i++;
            // Fast path: most strings (keys, kinds, names) contain no escape, so copy them in one operation.
            int start = i, n = s.length();
            while (i < n) {
                char c = s.charAt(i);
                if (c == '"') { String out = s.substring(start, i); i++; return out; }
                if (c == '\\') break;
                i++;
            }
            if (i >= n) throw err("unterminated string");
            StringBuilder b = new StringBuilder(Math.max(16, i - start + 16)).append(s, start, i);
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c == '\\') {
                    if (i >= s.length()) throw err("bad escape");
                    char e = s.charAt(i++);
                    switch (e) {
                        case 'n': b.append('\n'); break;
                        case 't': b.append('\t'); break;
                        case 'r': b.append('\r'); break;
                        case 'b': b.append('\b'); break;
                        case 'f': b.append('\f'); break;
                        case '/': case '\\': case '"': b.append(e); break;
                        case 'u':
                            if (i + 4 > s.length()) throw err("bad unicode escape");
                            try { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); }
                            catch (NumberFormatException ex) { throw err("bad unicode escape"); }
                            i += 4;
                            break;
                        default: throw err("bad escape '\\" + e + "'");
                    }
                } else b.append(c);
            }
        }
        Object num() {
            int st = i;
            if (peek('-')) i++;
            while (i < s.length() && (Character.isDigit(s.charAt(i)) || ".eE+-".indexOf(s.charAt(i)) >= 0)) i++;
            String t = s.substring(st, i);
            try {
                if (isAsciiInteger(t)) return Long.parseLong(t);
                return Double.parseDouble(t);
            } catch (NumberFormatException e) {
                throw err("invalid number '" + t + "'");
            }
        }
        /** Equivalent to {@code t.matches("-?\\d+")} without compiling a regular expression for every number. */
        private static boolean isAsciiInteger(String t) {
            int k = 0, n = t.length();
            if (k < n && t.charAt(k) == '-') k++;
            if (k == n) return false;
            for (; k < n; k++) { char c = t.charAt(k); if (c < '0' || c > '9') return false; }
            return true;
        }
    }

    public static String write(Object o, boolean pretty) {
        StringBuilder b = new StringBuilder();
        w(o, b, pretty, 0);
        return b.toString();
    }

    private static void nl(StringBuilder b, boolean pretty, int d) {
        if (!pretty) return;
        b.append('\n');
        for (int k = 0; k < d; k++) b.append("  ");
    }

    private static void w(Object o, StringBuilder b, boolean pretty, int d) {
        if (o == null) { b.append("null"); return; }
        if (o instanceof Map<?, ?> m) {
            if (m.isEmpty()) { b.append("{}"); return; }
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) b.append(',');
                first = false;
                nl(b, pretty, d + 1);
                q(String.valueOf(e.getKey()), b);
                b.append(pretty ? ": " : ":");
                w(e.getValue(), b, pretty, d + 1);
            }
            nl(b, pretty, d);
            b.append('}');
        } else if (o instanceof Collection<?> c) {
            if (c.isEmpty()) { b.append("[]"); return; }
            b.append('[');
            boolean first = true;
            for (Object x : c) {
                if (!first) b.append(',');
                first = false;
                nl(b, pretty, d + 1);
                w(x, b, pretty, d + 1);
            }
            nl(b, pretty, d);
            b.append(']');
        } else if (o instanceof Number || o instanceof Boolean) {
            b.append(o);
        } else if (o instanceof Enum<?> e) {
            q(e.name(), b);
        } else {
            q(o.toString(), b);
        }
    }

    private static void q(String s, StringBuilder b) {
        b.append('"');
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        b.append('"');
    }
}
