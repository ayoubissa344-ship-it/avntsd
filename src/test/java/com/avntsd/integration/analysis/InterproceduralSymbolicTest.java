package com.avntsd.integration.analysis;

import com.avntsd.analysis.InterproceduralAnalysis;
import com.avntsd.expr.Expr;
import com.avntsd.expr.ExprParser;
import com.avntsd.ir.Ir;
import com.avntsd.rules.Rule;
import com.avntsd.symbolic.SymbolicVerifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InterproceduralSymbolicTest {
    private static Expr e(String x) { return ExprParser.parse(x); }

    @Test void completeDirectCallSummaryIsUsedBySymbolicVerification() throws Exception {
        Path backend = Path.of("bin/z3-native");
        Assumptions.assumeTrue(Files.isExecutable(backend), "native libz3 bridge is not executable");
        boolean available;
        try { available = new ProcessBuilder(backend.toString(), "-version").start().waitFor() == 0; }
        catch (Exception ex) { available = false; }
        Assumptions.assumeTrue(available, "libz3 shared library is not available");

        Ir.Loc loc = new Ir.Loc(1, 1);
        Ir.Function helper = new Ir.Function("decrement_once", List.of("value"), "h",
                Map.of("h", new Ir.Block("h", List.of(), new Ir.Return(e("value - 1"), loc))), loc);
        Ir.Function entry = new Ir.Function("public_entry", List.of("value"), "e",
                Map.of("e", new Ir.Block("e", List.of(
                        new Ir.Call("result_local", "decrement_once", List.of(e("value")), loc)),
                        new Ir.Return(e("result_local"), loc))), loc);
        Ir.Module module = new Ir.Module("test", "test.cpp", List.of(helper, entry), "module.avir.json", "hash");
        Map<String, InterproceduralAnalysis.Summary> summaries = InterproceduralAnalysis.analyze(module).summaries();
        assertTrue(summaries.get("decrement_once").complete());
        assertTrue(summaries.get("public_entry").complete());

        Rule guarded = new Rule("Guarded", "public_entry", "return", e("value >= 1"),
                e("result >= 0"), "negative", List.of(), "rules.rule", 1);
        var proved = SymbolicVerifier.verify(module, entry, guarded, "./bin/z3-native", 5000, summaries);
        assertEquals(SymbolicVerifier.Status.VERIFIED, proved.status(), proved.message());

        Rule unguarded = new Rule("Unguarded", "public_entry", "return", null,
                e("result >= 0"), "negative", List.of(), "rules.rule", 2);
        var counterexample = SymbolicVerifier.verify(module, entry, unguarded, "./bin/z3-native", 5000, summaries);
        assertEquals(SymbolicVerifier.Status.VIOLATION, counterexample.status(), counterexample.message());
        assertNotNull(counterexample.counterexampleModel());
    }
}
