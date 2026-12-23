package com.avntsd.integration.engine;

import static org.junit.jupiter.api.Assertions.*;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.*;
import com.avntsd.engine.Finding.Status;
import com.avntsd.ir.Ir;
import com.avntsd.ir.IrLoader;
import com.avntsd.rules.Rule;
import com.avntsd.rules.RuleParser;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;

class EngineTest {
    static final Path IR = Path.of("examples/demo/demo.avir.json");
    static final Path RULES = Path.of("examples/demo/rules/demo.rule");

    static Map<String, Finding> demo() {
        Analyzer.Result r = Analyzer.analyze(List.of(IR), List.of(RULES), "test");
        assertFalse(r.hasErrors(), r.diagnostics().toString());
        Map<String, Finding> m = new LinkedHashMap<>();
        for (Finding f : r.findings()) m.put(f.ruleId(), f);
        return m;
    }

    @Test void demoProjectExpectedStatuses() {
        Map<String, Finding> m = demo();
        assertEquals(9, m.size());
        assertEquals(Status.VERIFIED, m.get("AbsNonNegative").status());                      // valid invariant
        assertEquals(Status.VIOLATION, m.get("BuggyAbsNonNegative").status());                // deliberately violated
        assertEquals(Status.VERIFIED, m.get("BranchyPositiveUnderPrecondition").status());    // branch-dependent: holds
        assertEquals(Status.VIOLATION, m.get("BranchyPositiveNoPrecondition").status());      // branch-dependent: fails
        assertEquals(Status.VIOLATION, m.get("NodeRepresentationConsistency").status());      // conflicting representation
        assertEquals(Status.VERIFIED, m.get("GradeInRange").status());                        // multiple paths
        assertEquals(Status.INCONCLUSIVE, m.get("SensorNonNegative").status());               // must be INCONCLUSIVE
        assertEquals(Status.POTENTIAL, m.get("SquareNonNegative").status());                  // interval imprecision
        assertEquals(Status.VERIFIED, m.get("CountUpNonNegative").status());                  // loop + widening
    }

    @Test void violationCarriesSourceLevelEvidence() {
        Finding f = demo().get("BuggyAbsNonNegative");
        assertEquals("src/demo.cpp", f.file());
        assertEquals(13, f.line());
        assertEquals("CONCRETE_WITNESS", f.confidence());
        assertTrue(f.snippet().contains("return r;"));
        assertEquals(List.of("b0@L12", "b2@L12", "b3@L13"), f.path());
        assertEquals("{x=-1}", f.conflictingValues().get("inputs").toString());
        assertEquals(64, f.reproducibility().get("irSha256").length());
        assertFalse(f.assumptions().isEmpty());
    }

    @Test void analysisIsDeterministic() {
        List<Map<String, Object>> a = demo().values().stream().map(Finding::toMap).toList();
        List<Map<String, Object>> b = demo().values().stream().map(Finding::toMap).toList();
        assertEquals(a, b);
    }

    private static Finding eval(String ir, String rule) {
        IrLoader.Result lr = IrLoader.parse(ir, "mem.avir.json", new ArrayList<>());
        assertFalse(lr.hasErrors(), lr.diagnostics().toString());
        RuleParser.Result rr = RuleParser.parse(rule, "mem.rule");
        assertFalse(rr.hasErrors(), rr.diagnostics().toString());
        Rule r = rr.rules().get(0);
        Ir.Function f = lr.module().functions().get(0);
        return Engine.evaluate(lr.module(), f, r, new Engine.Context("t", "mem", "0", "mem.rule", "0"));
    }

    static final String ID_IR = "{\"module\":\"m\",\"source\":\"m.cpp\",\"functions\":[{\"name\":\"id\",\"params\":[\"x\"],\"entry\":\"b0\",\"line\":1,"
        + "\"blocks\":[{\"id\":\"b0\",\"stmts\":[],\"term\":{\"kind\":\"return\",\"expr\":\"x\",\"line\":2}}]}]}";

    @Test void unknownIdentifierInRuleIsNotSilentlyIgnored() {
        Finding f = eval(ID_IR, "RULE R\nFUNCTION: id\nREQUIRE: result >= nosuchvar\nVIOLATION: V\n");
        assertEquals(Status.INCONCLUSIVE, f.status());
        assertTrue(f.message().contains("nosuchvar"));
    }

    @Test void unsatisfiableWhenIsInconclusiveNotVerified() {
        Finding f = eval(ID_IR, "RULE R\nFUNCTION: id\nWHEN: x > 5 && x < 3\nREQUIRE: result >= 0\nVIOLATION: V\n");
        assertEquals(Status.INCONCLUSIVE, f.status());
    }

    @Test void absenceOfViolationIsNotCorrectnessClaim() {
        // true-by-search-but-unprovable property must stay POTENTIAL, never VERIFIED
        String ir = "{\"module\":\"m\",\"source\":\"m.cpp\",\"functions\":[{\"name\":\"f\",\"params\":[\"x\"],\"entry\":\"b0\",\"line\":1,"
            + "\"blocks\":[{\"id\":\"b0\",\"stmts\":[{\"op\":\"assign\",\"var\":\"r\",\"expr\":\"x * x\",\"line\":2}],\"term\":{\"kind\":\"return\",\"expr\":\"r\",\"line\":3}}]}]}";
        assertEquals(Status.POTENTIAL, eval(ir, "RULE R\nFUNCTION: f\nREQUIRE: result != 7\nVIOLATION: V\n").status());
    }

    @Test void unsupportedStatementHavocsState() {
        String ir = "{\"module\":\"m\",\"source\":\"m.cpp\",\"functions\":[{\"name\":\"f\",\"params\":[],\"entry\":\"b0\",\"line\":1,"
            + "\"blocks\":[{\"id\":\"b0\",\"stmts\":[{\"op\":\"assign\",\"var\":\"r\",\"expr\":\"1\",\"line\":2},"
            + "{\"op\":\"unsupported\",\"text\":\"placement new\",\"line\":3}],\"term\":{\"kind\":\"return\",\"expr\":\"r\",\"line\":4}}]}]}";
        assertEquals(Status.INCONCLUSIVE, eval(ir, "RULE R\nFUNCTION: f\nREQUIRE: result == 1\nVIOLATION: V\n").status());
    }

    @Test void entryRuleChecksStateAtEntry() {
        assertEquals(Status.VIOLATION, eval(ID_IR, "RULE R\nFUNCTION: id\nAT: entry\nREQUIRE: x > 0\nVIOLATION: V\n").status());
        assertEquals(Status.VERIFIED, eval(ID_IR, "RULE R\nFUNCTION: id\nAT: entry\nWHEN: x > 0\nREQUIRE: x >= 1\nVIOLATION: V\n").status());
    }

    @Test void invalidIrIsRejectedWithDiagnostics() {
        List<Diagnostic> d = new ArrayList<>();
        IrLoader.Result r = IrLoader.parse("{\"module\":\"m\",\"source\":\"m.cpp\",\"functions\":[{\"name\":\"f\",\"params\":[],\"entry\":\"zz\",\"blocks\":["
            + "{\"id\":\"b0\",\"stmts\":[{\"op\":\"teleport\"}],\"term\":{\"kind\":\"goto\",\"target\":\"nowhere\"}}]}]}", "bad.json", d);
        assertTrue(r.hasErrors());
        assertNull(r.module());
        String all = d.toString();
        assertTrue(all.contains("I008"));
        assertTrue(all.contains("I006"));
        assertTrue(IrLoader.parse("{not json", "x", new ArrayList<>()).hasErrors());
    }
}
