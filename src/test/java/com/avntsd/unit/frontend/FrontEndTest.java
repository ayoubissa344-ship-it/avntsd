package com.avntsd.unit.frontend;

import static org.junit.jupiter.api.Assertions.*;

import com.avntsd.diag.Diagnostic;
import com.avntsd.expr.Expr;
import com.avntsd.expr.ExprParser;
import com.avntsd.json.Json;
import com.avntsd.rules.RuleParser;
import java.util.*;
import org.junit.jupiter.api.Test;

class FrontEndTest {
    @Test void jsonRoundTrip() {
        Object o = Json.parse("{\"a\":[1,2,{\"b\":null}],\"s\":\"x\\ny\",\"t\":true,\"n\":-5}");
        assertEquals(o, Json.parse(Json.write(o, true)));
        assertThrows(Json.JsonException.class, () -> Json.parse("{\"a\":"));
        assertThrows(Json.JsonException.class, () -> Json.parse("[1,]"));
    }

    @Test void exprPrecedenceAndFolding() {
        assertEquals("a + (b * 2)", Expr.show(ExprParser.parse("a + b * 2")));
        assertEquals("(a >= 0) && (b < -5)", Expr.show(ExprParser.parse("a >= 0 && b < -5")));
        assertEquals(new Expr.Num(-5), ExprParser.parse("-5"));
        assertEquals("node.cached == node.current", Expr.show(ExprParser.parse("node.cached == node.current")));
        assertThrows(ExprParser.ExprException.class, () -> ExprParser.parse("a +"));
        assertThrows(ExprParser.ExprException.class, () -> ExprParser.parse("a $ b"));
        assertThrows(ExprParser.ExprException.class, () -> ExprParser.parse(""));
        assertThrows(ExprParser.ExprException.class, () -> ExprParser.parse("(a"));
    }

    private static RuleParser.Result rules(String s) { return RuleParser.parse(s, "t.rule"); }
    private static boolean has(RuleParser.Result r, String code) {
        return r.diagnostics().stream().anyMatch(d -> d.code().equals(code));
    }

    @Test void validRule() {
        RuleParser.Result r = rules("RULE A\nFUNCTION: f\nAT: return\nWHEN: x >= 0\nREQUIRE: result > x\nVIOLATION: V\nEVIDENCE: path conflicting_values\n");
        assertFalse(r.hasErrors());
        assertEquals(1, r.rules().size());
        assertEquals("return", r.rules().get(0).at());
        assertTrue(r.rules().get(0).evidence().contains("source_location")); // always reported
    }

    @Test void invalidRulesProduceExplicitDiagnostics() {
        assertTrue(has(rules("RULE A\nFUNCTION: f\nVIOLATION: V\n"), "R003"));                       // missing REQUIRE
        assertTrue(has(rules("RULE A\nFUNCTION: f\nREQUIRE: x > 0\nVIOLATION: V\nBOGUS: 1\n"), "R002"));
        assertTrue(has(rules("RULE A\nFUNCTION: f\nREQUIRE: x + 1\nVIOLATION: V\n"), "R005"));       // int, not bool
        assertTrue(has(rules("RULE A\nFUNCTION: f\nREQUIRE: x && y\nVIOLATION: V\n"), "R005"));      // && on ints
        assertTrue(has(rules("RULE A\nFUNCTION: f\nREQUIRE: x >\nVIOLATION: V\n"), "R001"));         // syntax
        assertTrue(has(rules("RULE A\nFUNCTION: f\nREQUIRE: x > 0\nVIOLATION: V\nEVIDENCE: magic\n"), "R007"));
        assertTrue(has(rules("RULE A\nFUNCTION: f\nAT: exit\nREQUIRE: x > 0\nVIOLATION: V\n"), "R010"));
        assertTrue(has(rules("RULE A\nFUNCTION: f\nAT: entry\nREQUIRE: result > 0\nVIOLATION: V\n"), "R006"));
        assertTrue(has(rules("RULE A\nFUNCTION: f\nREQUIRE: x > 0\nVIOLATION: V\nRULE A\nFUNCTION: g\nREQUIRE: x > 0\nVIOLATION: V\n"), "R008"));
        assertTrue(has(rules("FUNCTION: f\n"), "R001"));                                              // no RULE header
        RuleParser.Result bad = rules("RULE A\nFUNCTION: f\nVIOLATION: V\n");
        assertTrue(bad.rules().isEmpty()); // an invalid rule is rejected, never half-accepted
        assertTrue(bad.diagnostics().stream().allMatch(d -> d.severity() == Diagnostic.Severity.ERROR));
    }

    @Test void syntaxErrorReportsLineAndColumn() {
        Diagnostic d = rules("RULE A\nFUNCTION: f\nREQUIRE: x > $\nVIOLATION: V\n").diagnostics().get(0);
        assertEquals(3, d.line());
        assertEquals(14, d.col());
    }
}
