package com.avntsd.cli;

import com.avntsd.expr.Expr;
import com.avntsd.ir.Ir;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;

/** JSON projections of IR elements shared by the inspection commands. */
final class JsonViews {
    private JsonViews() {}


    static Map<String,Object> typeJson(Ir.ValueType type) {
        Map<String,Object> value = new LinkedHashMap<>();
        value.put("spelling", type.spelling());
        value.put("kind", type.kind().name().toLowerCase(Locale.ROOT));
        value.put("bits", type.bits());
        value.put("signed", type.signed());
        if (!type.pointeeType().isEmpty()) value.put("pointeeType", type.pointeeType());
        return value;
    }


    static Map<String,Object> statementJson(Ir.Stmt statement) {
        Map<String,Object> value = new LinkedHashMap<>();
        value.put("line", statement.loc().line()); value.put("column", statement.loc().col());
        if (statement instanceof Ir.Assign a) { value.put("kind", "assign"); value.put("target", a.var()); value.put("expression", Expr.show(a.expr())); }
        else if (statement instanceof Ir.Call c) { value.put("kind", "call"); value.put("target", c.var()); value.put("callee", c.callee()); value.put("arguments", c.args().stream().map(Expr::show).toList()); }
        else if (statement instanceof Ir.AddressOf a) { value.put("kind", "address_of"); value.put("pointer", a.pointer()); value.put("location", a.location()); }
        else if (statement instanceof Ir.PointerCopy p) { value.put("kind", "pointer_copy"); value.put("pointer", p.pointer()); value.put("source", p.source()); }
        else if (statement instanceof Ir.Load l) { value.put("kind", "load"); value.put("target", l.target()); value.put("pointer", l.pointer()); }
        else if (statement instanceof Ir.Store store) { value.put("kind", "store"); value.put("pointer", store.pointer()); value.put("expression", Expr.show(store.value())); }
        else if (statement instanceof Ir.Unsupported unsupported) { value.put("kind", "unsupported"); value.put("text", unsupported.text()); }
        return value;
    }


    static Map<String,Object> terminatorJson(Ir.Term term) {
        Map<String,Object> value = new LinkedHashMap<>();
        value.put("line", term.loc().line()); value.put("column", term.loc().col());
        if (term instanceof Ir.Goto go) { value.put("kind", "goto"); value.put("target", go.target()); }
        else if (term instanceof Ir.Branch branch) { value.put("kind", "branch"); value.put("condition", Expr.show(branch.cond())); value.put("then", branch.thenBlock()); value.put("else", branch.elseBlock()); }
        else if (term instanceof Ir.Return ret) { value.put("kind", "return"); value.put("expression", ret.value() == null ? null : Expr.show(ret.value())); }
        return value;
    }

    @SuppressWarnings("unchecked")
    static Map<String,Object> objectMap(Object value) {
        return (Map<String,Object>) value;
    }
}
