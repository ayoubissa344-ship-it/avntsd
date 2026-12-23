package com.avntsd.ir;

import com.avntsd.diag.Diagnostic;
import com.avntsd.expr.Expr;
import com.avntsd.expr.ExprParser;
import com.avntsd.json.Json;
import com.avntsd.util.Hashing;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

/** Loads and validates the versioned JSON IR exchange format documented in docs/reference/IR_FORMAT.md. */
public final class IrLoader {
    private IrLoader() {}

    public record Result(Ir.Module module, List<Diagnostic> diagnostics) {
        public boolean hasErrors() { return diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR); }
    }

    private static final Pattern IDENT = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*");
    private static final Pattern FUNC = Pattern.compile("[A-Za-z_][A-Za-z0-9_:]*");

    public static Result load(Path file) {
        List<Diagnostic> d = new ArrayList<>();
        String f = file.toString();
        String text;
        try {
            text = Files.readString(file);
        } catch (IOException e) {
            d.add(Diagnostic.error("I001", "cannot read IR file: " + e.getMessage(), f, 0, 0));
            return new Result(null, d);
        }
        return parse(text, f, d);
    }

    public static Result parse(String text, String f, List<Diagnostic> d) {
        Object root;
        try {
            root = Json.parse(text);
        } catch (Json.JsonException e) {
            d.add(Diagnostic.error("I002", "malformed JSON: " + e.getMessage(), f, 0, 0));
            return new Result(null, d);
        }
        B b = new B(f, d);
        Map<String, Object> m = b.map(root, "IR root");
        if (m == null) return new Result(null, d);
        String name = b.str(m, "module", "module", true);
        String source = b.str(m, "source", "module", true);
        List<Object> funcs = b.list(m.get("functions"), "functions", true);
        List<Ir.Function> out = new ArrayList<>();
        Set<String> fnames = new HashSet<>();
        if (funcs != null) {
            for (int i = 0; i < funcs.size(); i++) {
                Ir.Function fn = function(b, funcs.get(i), "functions[" + i + "]");
                if (fn != null) {
                    if (!fnames.add(fn.symbol())) b.err("I007", "duplicate function symbol '" + fn.symbol() + "'");
                    out.add(fn);
                }
            }
        }
        boolean err = d.stream().anyMatch(x -> x.severity() == Diagnostic.Severity.ERROR);
        if (err || name == null || source == null) return new Result(null, d);
        Ir.BuildMetadata build = Ir.BuildMetadata.unknown();
        if (m.get("build") != null) {
            Map<String,Object> bm = b.map(m.get("build"), "build");
            if (bm != null) {
                String buildSchema = b.str(bm, "schema", "build", false);
                if (buildSchema != null && !buildSchema.isBlank() && !buildSchema.equals("avntsd-ir-build-metadata/1"))
                    b.err("I010", "unsupported build metadata schema '" + buildSchema + "'");
                build = new Ir.BuildMetadata(
                        b.str(bm, "language", "build", false),
                        b.str(bm, "standard", "build", false),
                        b.str(bm, "targetAbi", "build", false),
                        b.str(bm, "compileFingerprint", "build", false),
                        b.str(bm, "compiler", "build", false),
                        b.str(bm, "compilerVersion", "build", false),
                        b.str(bm, "sourceSha256", "build", false));
            }
        }
        if (d.stream().anyMatch(x -> x.severity() == Diagnostic.Severity.ERROR)) return new Result(null, d);
        return new Result(new Ir.Module(name, source, List.copyOf(out), f, Hashing.sha256(text), build), d);
    }

    private static Ir.Function function(B b, Object o, String where) {
        Map<String, Object> m = b.map(o, where);
        if (m == null) return null;
        String name = b.str(m, "name", where, true);
        if (name != null && !FUNC.matcher(name).matches()) { b.err("I005", where + ": invalid function name '" + name + "'"); name = null; }
        String w = where + (name == null ? "" : " ('" + name + "')");
        List<String> params = new ArrayList<>();
        Object po = m.get("params");
        if (po != null) {
            List<Object> pl = b.list(po, w + ".params", false);
            if (pl != null) for (Object p : pl) {
                if (p instanceof String s && IDENT.matcher(s).matches()) params.add(s);
                else b.err("I005", w + ": invalid parameter " + p);
            }
        }
        String entry = b.str(m, "entry", w, true);
        int line = b.line(m, w);
        List<Object> bl = b.list(m.get("blocks"), w + ".blocks", true);
        Map<String, Ir.Block> blocks = new LinkedHashMap<>();
        if (bl != null) for (int i = 0; i < bl.size(); i++) {
            Ir.Block blk = block(b, bl.get(i), w + ".blocks[" + i + "]");
            if (blk != null) {
                if (blocks.put(blk.id(), blk) != null) b.err("I007", w + ": duplicate block id '" + blk.id() + "'");
            }
        }
        if (name == null || entry == null) return null;
        if (!blocks.containsKey(entry)) b.err("I006", w + ": entry block '" + entry + "' does not exist");
        for (Ir.Block blk : blocks.values()) {
            List<String> targets = switch (blk.term()) {
                case Ir.Goto g -> List.of(g.target());
                case Ir.Branch br -> List.of(br.thenBlock(), br.elseBlock());
                case Ir.Return r -> List.<String>of();
            };
            for (String t : targets)
                if (!blocks.containsKey(t)) b.err("I006", w + " block '" + blk.id() + "': jump to undefined block '" + t + "'");
        }
        Map<String, Ir.ValueType> types = new TreeMap<>();
        Object to = m.get("types");
        if (to != null) {
            Map<String, Object> tm = b.map(to, w + ".types");
            if (tm != null) for (var e : tm.entrySet()) {
                if (!IDENT.matcher(e.getKey()).matches()) { b.err("I005", w + ": invalid typed variable name '" + e.getKey() + "'"); continue; }
                Map<String, Object> tv = b.map(e.getValue(), w + ".types." + e.getKey());
                if (tv == null) continue;
                String spelling = b.str(tv, "spelling", w + ".types." + e.getKey(), true);
                String kind = b.str(tv, "kind", w + ".types." + e.getKey(), true);
                int bits = b.intValue(tv, "bits", w + ".types." + e.getKey(), false, 0);
                boolean signed = b.bool(tv, "signed", w + ".types." + e.getKey(), false, false);
                String pointee = b.str(tv, "pointee", w + ".types." + e.getKey(), false);
                try {
                    Ir.TypeKind k = Ir.TypeKind.valueOf(kind.toUpperCase(Locale.ROOT));
                    types.put(e.getKey(), new Ir.ValueType(spelling, k, bits, signed, pointee));
                } catch (RuntimeException ex) { b.err("I009", w + ".types." + e.getKey() + ": invalid type metadata: " + ex.getMessage()); }
            }
        }
        Ir.ValueType returnType = Ir.ValueType.unknown("");
        if (m.get("returnType") != null) {
            Map<String, Object> rt = b.map(m.get("returnType"), w + ".returnType");
            if (rt != null) {
                String spelling = b.str(rt, "spelling", w + ".returnType", true);
                String kind = b.str(rt, "kind", w + ".returnType", true);
                int bits = b.intValue(rt, "bits", w + ".returnType", false, 0);
                boolean signed = b.bool(rt, "signed", w + ".returnType", false, false);
                String pointee = b.str(rt, "pointee", w + ".returnType", false);
                try { returnType = new Ir.ValueType(spelling, Ir.TypeKind.valueOf(kind.toUpperCase(Locale.ROOT)), bits, signed, pointee); }
                catch (RuntimeException ex) { b.err("I009", w + ": invalid return type metadata: " + ex.getMessage()); }
            }
        }
        String symbol = b.str(m, "symbol", w, false);
        String linkage = b.str(m, "linkage", w, false);
        return new Ir.Function(name, List.copyOf(params), entry, blocks, new Ir.Loc(line, b.col(m, w)), types, returnType,
                symbol == null || symbol.isBlank() ? name : symbol, linkage == null || linkage.isBlank() ? "unknown" : linkage);
    }

    private static Ir.Block block(B b, Object o, String where) {
        Map<String, Object> m = b.map(o, where);
        if (m == null) return null;
        String id = b.str(m, "id", where, true);
        String w = where + (id == null ? "" : " ('" + id + "')");
        List<Ir.Stmt> stmts = new ArrayList<>();
        List<Object> sl = m.get("stmts") == null ? List.of() : b.list(m.get("stmts"), w + ".stmts", false);
        if (sl != null) for (int i = 0; i < sl.size(); i++) {
            Ir.Stmt s = stmt(b, sl.get(i), w + ".stmts[" + i + "]");
            if (s != null) stmts.add(s);
        }
        Ir.Term t = term(b, m.get("term"), w + ".term");
        if (id == null || t == null) return null;
        return new Ir.Block(id, List.copyOf(stmts), t);
    }

    private static Ir.Stmt stmt(B b, Object o, String w) {
        Map<String, Object> m = b.map(o, w);
        if (m == null) return null;
        String op = b.str(m, "op", w, true);
        if (op == null) return null;
        Ir.Loc loc = new Ir.Loc(b.line(m, w), b.col(m, w));
        switch (op) {
            case "assign": {
                String v = b.str(m, "var", w, true);
                String es = b.str(m, "expr", w, true);
                if (v != null && !IDENT.matcher(v).matches()) { b.err("I005", w + ": invalid variable '" + v + "'"); return null; }
                Expr e = es == null ? null : b.expr(es, w);
                return (v == null || e == null) ? null : new Ir.Assign(v, e, loc);
            }
            case "call": {
                String callee = b.str(m, "callee", w, true);
                String v = b.str(m, "var", w, false);
                if (v != null && !IDENT.matcher(v).matches()) { b.err("I005", w + ": invalid variable '" + v + "'"); return null; }
                List<Expr> args = new ArrayList<>();
                if (m.get("args") != null) {
                    List<Object> al = b.list(m.get("args"), w + ".args", false);
                    if (al != null) for (Object a : al) {
                        Expr e = a instanceof String s ? b.expr(s, w) : null;
                        if (e == null && !(a instanceof String)) b.err("I003", w + ": call args must be expression strings");
                        if (e != null) args.add(e);
                    }
                }
                String calleeSymbol = b.str(m, "calleeSymbol", w, false);
                return callee == null ? null : new Ir.Call(v, callee, calleeSymbol == null ? "" : calleeSymbol, List.copyOf(args), loc);
            }
            case "address_of": {
                String pointer = b.str(m, "pointer", w, true), location = b.str(m, "location", w, true);
                if (pointer != null && !IDENT.matcher(pointer).matches()) b.err("I005", w + ": invalid pointer variable '" + pointer + "'");
                if (location != null && !IDENT.matcher(location).matches()) b.err("I005", w + ": invalid address target '" + location + "'");
                return pointer == null || location == null ? null : new Ir.AddressOf(pointer, location, loc);
            }
            case "pointer_copy": {
                String pointer = b.str(m, "pointer", w, true), source = b.str(m, "source", w, true);
                if (pointer != null && !IDENT.matcher(pointer).matches()) b.err("I005", w + ": invalid pointer variable '" + pointer + "'");
                if (source != null && !IDENT.matcher(source).matches()) b.err("I005", w + ": invalid source pointer '" + source + "'");
                return pointer == null || source == null ? null : new Ir.PointerCopy(pointer, source, loc);
            }
            case "load": {
                String target = b.str(m, "target", w, true), pointer = b.str(m, "pointer", w, true);
                if (target != null && !IDENT.matcher(target).matches()) b.err("I005", w + ": invalid load target '" + target + "'");
                if (pointer != null && !IDENT.matcher(pointer).matches()) b.err("I005", w + ": invalid pointer variable '" + pointer + "'");
                return target == null || pointer == null ? null : new Ir.Load(target, pointer, loc);
            }
            case "store": {
                String pointer = b.str(m, "pointer", w, true), es = b.str(m, "expr", w, true);
                Expr e = es == null ? null : b.expr(es, w);
                if (pointer != null && !IDENT.matcher(pointer).matches()) b.err("I005", w + ": invalid pointer variable '" + pointer + "'");
                return pointer == null || e == null ? null : new Ir.Store(pointer, e, loc);
            }
            case "heap_address": {
                String pointer=b.str(m,"pointer",w,true), object=b.str(m,"object",w,true);
                return pointer==null||object==null?null:new Ir.HeapAddress(pointer,object,loc);
            }
            case "heap_field": {
                String pointer=b.str(m,"pointer",w,true), source=b.str(m,"source",w,true), field=b.str(m,"field",w,true);
                boolean union=b.bool(m,"unionMember",w,false,false);
                return pointer==null||source==null||field==null?null:new Ir.HeapField(pointer,source,field,union,loc);
            }
            case "heap_index": {
                String pointer=b.str(m,"pointer",w,true), source=b.str(m,"source",w,true);
                Integer index=m.get("index") instanceof Number n?n.intValue():null;
                boolean boundsProven=b.bool(m,"boundsProven",w,false,false);
                return pointer==null||source==null?null:new Ir.HeapIndex(pointer,source,index,boundsProven,loc);
            }
            case "heap_load": {
                String target=b.str(m,"target",w,true), pointer=b.str(m,"pointer",w,true);
                return target==null||pointer==null?null:new Ir.HeapLoad(target,pointer,loc);
            }
            case "heap_store": {
                String pointer=b.str(m,"pointer",w,true), es=b.str(m,"expr",w,true); Expr e=es==null?null:b.expr(es,w);
                return pointer==null||e==null?null:new Ir.HeapStore(pointer,e,loc);
            }
            case "allocate": {
                String pointer=b.str(m,"pointer",w,true), site=b.str(m,"site",w,true);
                return pointer==null||site==null?null:new Ir.Allocate(pointer,site,loc);
            }
            case "deallocate": {
                String pointer=b.str(m,"pointer",w,true);
                return pointer==null?null:new Ir.Deallocate(pointer,loc);
            }
            case "unsupported": {
                String t = b.str(m, "text", w, true);
                return t == null ? null : new Ir.Unsupported(t, loc);
            }
            default:
                b.err("I008", w + ": unsupported statement op '" + op + "' (expected scalar, pointer, heap, allocation, or unsupported operation)");
                return null;
        }
    }

    private static Ir.Term term(B b, Object o, String w) {
        Map<String, Object> m = b.map(o, w);
        if (m == null) return null;
        String kind = b.str(m, "kind", w, true);
        if (kind == null) return null;
        Ir.Loc loc = new Ir.Loc(b.line(m, w), b.col(m, w));
        switch (kind) {
            case "goto": {
                String t = b.str(m, "target", w, true);
                return t == null ? null : new Ir.Goto(t, loc);
            }
            case "branch": {
                String c = b.str(m, "cond", w, true), th = b.str(m, "then", w, true), el = b.str(m, "else", w, true);
                Expr e = c == null ? null : b.expr(c, w);
                return (e == null || th == null || el == null) ? null : new Ir.Branch(e, th, el, loc);
            }
            case "return": {
                String es = b.str(m, "expr", w, false);
                Expr e = es == null ? null : b.expr(es, w);
                if (es != null && e == null) return null;
                return new Ir.Return(e, loc);
            }
            default:
                b.err("I008", w + ": unsupported terminator kind '" + kind + "' (expected goto, branch, return)");
                return null;
        }
    }

    private static final class B {
        final String file;
        final List<Diagnostic> d;
        B(String file, List<Diagnostic> d) { this.file = file; this.d = d; }
        void err(String code, String msg) { d.add(Diagnostic.error(code, msg, file, 0, 0)); }
        @SuppressWarnings("unchecked")
        Map<String, Object> map(Object o, String where) {
            if (o instanceof Map<?, ?> m) return (Map<String, Object>) m;
            err("I003", where + ": expected an object");
            return null;
        }
        @SuppressWarnings("unchecked")
        List<Object> list(Object o, String where, boolean required) {
            if (o instanceof List<?> l) return (List<Object>) l;
            if (o != null || required) err("I003", where + ": expected an array");
            return null;
        }
        String str(Map<String, Object> m, String k, String where, boolean req) {
            Object v = m.get(k);
            if (v == null) { if (req) err("I003", where + ": missing required field '" + k + "'"); return null; }
            if (v instanceof String s) return s;
            err("I003", where + ": field '" + k + "' must be a string");
            return null;
        }
        int line(Map<String, Object> m, String where) {
            Object v = m.get("line");
            if (v == null) return 0;
            if (v instanceof Long l && l >= 0 && l < Integer.MAX_VALUE) return l.intValue();
            err("I003", where + ": field 'line' must be a non-negative integer");
            return 0;
        }
        int intValue(Map<String, Object> m, String k, String where, boolean required, int fallback) {
            Object v = m.get(k);
            if (v == null) { if (required) err("I003", where + ": missing required field '" + k + "'"); return fallback; }
            if (v instanceof Number n && n.longValue() >= 0 && n.longValue() <= 256) return n.intValue();
            err("I003", where + ": field '" + k + "' must be an integer from 0 to 256"); return fallback;
        }
        boolean bool(Map<String, Object> m, String k, String where, boolean required, boolean fallback) {
            Object v = m.get(k);
            if (v == null) { if (required) err("I003", where + ": missing required field '" + k + "'"); return fallback; }
            if (v instanceof Boolean x) return x;
            err("I003", where + ": field '" + k + "' must be boolean"); return fallback;
        }
        int col(Map<String, Object> m, String where) {
            Object v = m.get("col");
            if (v == null) return 0;
            if (v instanceof Long l && l >= 0 && l < Integer.MAX_VALUE) return l.intValue();
            err("I003", where + ": field 'col' must be a non-negative integer");
            return 0;
        }
        Expr expr(String src, String where) {
            try {
                return ExprParser.parse(src);
            } catch (ExprParser.ExprException e) {
                err("I004", where + ": invalid expression '" + src + "': " + e.getMessage());
                return null;
            }
        }
    }
}
