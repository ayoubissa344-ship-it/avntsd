package com.avntsd.expr;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Recursive-descent parser. Grammar (lowest to highest precedence):
 *   or   := and ('||' and)*          and  := eq ('&&' eq)*
 *   eq   := rel (('=='|'!=') rel)*   rel  := add (('<'|'<='|'>'|'>=') add)*
 *   add  := mul (('+'|'-') mul)*     mul  := un ('*' un)*
 *   un   := ('-'|'!') un | prim      prim := NUMBER | IDENT | '(' or ')'
 *   IDENT := [A-Za-z_][A-Za-z0-9_]* ('.' [A-Za-z_][A-Za-z0-9_]*)*
 */
public final class ExprParser {
    public static final class ExprException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        public final int col;
        public ExprException(String m, int col) { super(m + " (column " + col + ")"); this.col = col; }
    }

    private record Tok(String kind, String text, int col) {}

    private static final String[][] LEVELS = {{"||"}, {"&&"}, {"==", "!="}, {"<", "<=", ">", ">="}, {"+", "-"}, {"*"}};
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");

    private final String src;
    private final List<Tok> toks = new ArrayList<>();
    private int p = 0;

    private ExprParser(String src) { this.src = src; lex(); }

    public static Expr parse(String src) {
        ExprParser ep = new ExprParser(src);
        if (ep.toks.get(0).kind.equals("EOF")) throw new ExprException("empty expression", 1);
        Expr e = ep.level(0);
        Tok t = ep.toks.get(ep.p);
        if (!t.kind.equals("EOF")) throw new ExprException("unexpected token '" + t.text + "'", t.col);
        return e;
    }

    private void lex() {
        int i = 0;
        while (i < src.length()) {
            char c = src.charAt(i);
            if (Character.isWhitespace(c)) { i++; continue; }
            if (Character.isDigit(c)) {
                int st = i;
                while (i < src.length() && Character.isDigit(src.charAt(i))) i++;
                toks.add(new Tok("NUM", src.substring(st, i), st + 1));
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int st = i;
                while (i < src.length() && (Character.isLetterOrDigit(src.charAt(i)) || src.charAt(i) == '_' || src.charAt(i) == '.')) i++;
                String id = src.substring(st, i);
                if (!IDENT.matcher(id).matches()) throw new ExprException("malformed identifier '" + id + "'", st + 1);
                toks.add(new Tok("ID", id, st + 1));
                continue;
            }
            String two = i + 1 < src.length() ? src.substring(i, i + 2) : "";
            if (List.of("&&", "||", "==", "!=", "<=", ">=").contains(two)) {
                toks.add(new Tok("OP", two, i + 1));
                i += 2;
                continue;
            }
            if ("+-*<>!()".indexOf(c) >= 0) {
                toks.add(new Tok(c == '(' ? "LP" : c == ')' ? "RP" : "OP", String.valueOf(c), i + 1));
                i++;
                continue;
            }
            throw new ExprException("unexpected character '" + c + "'", i + 1);
        }
        toks.add(new Tok("EOF", "<end>", src.length() + 1));
    }

    private Expr level(int k) {
        if (k == LEVELS.length) return unary();
        Expr l = level(k + 1);
        while (true) {
            Tok t = toks.get(p);
            if (t.kind.equals("OP") && Arrays.asList(LEVELS[k]).contains(t.text)) {
                p++;
                Expr r = level(k + 1);
                l = new Expr.Bin(t.text, l, r);
            } else return l;
        }
    }

    private Expr unary() {
        Tok t = toks.get(p);
        if (t.kind.equals("OP") && (t.text.equals("-") || t.text.equals("!"))) {
            p++;
            Expr e = unary();
            if (t.text.equals("-") && e instanceof Expr.Num n) return new Expr.Num(-n.v());
            return new Expr.Un(t.text, e);
        }
        return primary();
    }

    private Expr primary() {
        Tok t = toks.get(p);
        if (t.kind.equals("ID") && t.text.equals("cast") && p + 1 < toks.size() && toks.get(p + 1).text.equals("<")) {
            p += 2;
            List<String> type = new ArrayList<>();
            while (p < toks.size() && !toks.get(p).text.equals(">") && !toks.get(p).kind.equals("EOF")) {
                type.add(toks.get(p++).text);
            }
            if (type.isEmpty() || p >= toks.size() || !toks.get(p).text.equals(">"))
                throw new ExprException("malformed cast target", t.col);
            p++;
            if (!toks.get(p).kind.equals("LP")) throw new ExprException("expected '(' after cast target", toks.get(p).col);
            p++;
            Expr value = level(0);
            Tok close = toks.get(p);
            if (!close.kind.equals("RP")) throw new ExprException("expected ')' after cast expression", close.col);
            p++;
            return new Expr.Cast(String.join(" ", type), value);
        }
        switch (t.kind) {
            case "NUM":
                p++;
                try { return new Expr.Num(Long.parseLong(t.text)); }
                catch (NumberFormatException e) { throw new ExprException("integer literal out of range '" + t.text + "'", t.col); }
            case "ID":
                p++;
                return new Expr.Var(t.text);
            case "LP": {
                p++;
                Expr e = level(0);
                Tok r = toks.get(p);
                if (!r.kind.equals("RP")) throw new ExprException("expected ')'", r.col);
                p++;
                return e;
            }
            default:
                throw new ExprException("unexpected token '" + t.text + "'", t.col);
        }
    }
}
