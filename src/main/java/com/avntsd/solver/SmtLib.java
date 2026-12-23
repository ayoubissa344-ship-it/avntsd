package com.avntsd.solver;

import com.avntsd.expr.Expr;
import java.util.Map;

/** SMT-LIB2 encoding for avntSD's integer/boolean expression AST. */
public final class SmtLib {
    private SmtLib() {}

    public static Expr substitute(Expr e, Map<String, Expr> env) {
        return switch (e) {
            case Expr.Num n -> n;
            case Expr.Cast c -> new Expr.Cast(c.targetType(), substitute(c.value(), env));
            case Expr.Var v -> env.getOrDefault(v.name(), v);
            case Expr.Un u -> new Expr.Un(u.op(), substitute(u.e(), env));
            case Expr.Bin b -> new Expr.Bin(b.op(), substitute(b.l(), env), substitute(b.r(), env));
        };
    }

    public static Expr asBoolean(Expr e) {
        if (e instanceof Expr.Un u && u.op().equals("!")) return e;
        if (e instanceof Expr.Bin b && switch (b.op()) {
            case "<", "<=", ">", ">=", "==", "!=", "&&", "||" -> true;
            default -> false;
        }) return e;
        return new Expr.Bin("!=", e, new Expr.Num(0));
    }

    public static String expression(Expr e) {
        return switch (e) {
            case Expr.Num n -> n.v() < 0 ? "(- " + java.math.BigInteger.valueOf(n.v()).negate() + ")" : Long.toString(n.v());
            case Expr.Cast c -> expression(c.value());
            case Expr.Var v -> symbol(v.name());
            case Expr.Un u -> u.op().equals("!") ? "(not " + expression(asBoolean(u.e())) + ")"
                    : "(- " + integerExpression(u.e()) + ")";
            case Expr.Bin b -> {
                String op = switch (b.op()) {
                    case "+" -> "+"; case "-" -> "-"; case "*" -> "*";
                    case "<" -> "<"; case "<=" -> "<="; case ">" -> ">"; case ">=" -> ">=";
                    case "==" -> "="; case "!=" -> "distinct"; case "&&" -> "and"; case "||" -> "or";
                    default -> throw new IllegalArgumentException("unsupported operator: " + b.op());
                };
                boolean logical = b.op().equals("&&") || b.op().equals("||");
                String left = logical ? expression(asBoolean(b.l())) : integerExpression(b.l());
                String right = logical ? expression(asBoolean(b.r())) : integerExpression(b.r());
                yield "(" + op + " " + left + " " + right + ")";
            }
        };
    }

    private static String integerExpression(Expr e) {
        return isBoolean(e) ? "(ite " + expression(e) + " 1 0)" : expression(e);
    }

    private static boolean isBoolean(Expr e) {
        if (e instanceof Expr.Cast c) return isBoolean(c.value());
        if (e instanceof Expr.Un u) return u.op().equals("!");
        if (e instanceof Expr.Bin b) return switch (b.op()) {
            case "<", "<=", ">", ">=", "==", "!=", "&&", "||" -> true;
            default -> false;
        };
        return false;
    }

    public static String symbol(String name) {
        // SMT quoted symbols allow every C/C++ identifier and avntSD-generated name without collisions.
        if (name == null || name.contains("|") || name.contains("\\"))
            throw new IllegalArgumentException("invalid symbolic identifier: " + name);
        return "|" + name + "|";
    }
}
