package com.avntsd.cli;

import com.avntsd.expr.Expr;
import com.avntsd.expr.ExprParser;

import java.util.Arrays;
import java.util.List;

/** Parsing of option values shared by several commands. */
final class OptionValues {
    private OptionValues() {}


    static List<String> splitMulti(String value) {
        if (value == null || value.isEmpty()) return List.of();
        return Arrays.asList(value.split(String.valueOf((char)31), -1));
    }


    static Expr parseExprOption(ArgumentParser.Parsed o,String key,boolean required) {
        String v=o.flags.get(key); if(v==null) { if(required) throw new UsageException("missing " + key); return null; }
        return parseExpr(v);

    }
    static Expr parseExpr(String s) {
        try { return ExprParser.parse(s); } catch(RuntimeException e) { throw new UsageException("invalid expression '"+s+"': "+e.getMessage()); }

    }
    static long parseTimeout(String s) {
        try { long n=Long.parseLong(s); if(n<1 || n>600000) throw new NumberFormatException(); return n; }
        catch(NumberFormatException e) { throw new UsageException("--timeout-ms must be between 1 and 600000"); }
    }
}
