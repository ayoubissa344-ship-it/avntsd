package com.avntsd.integration.analysis;

import com.avntsd.analysis.*;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.avntsd.lang.CppIntegerModel;

class AnalysisSemanticsTest {
    @Test void lp64UsualArithmeticConversionsAndOverflow() {
        var target = CppIntegerModel.lp64();
        var shortType = target.resolve("short int").orElseThrow();
        var promoted = target.add(shortType, shortType.max(), shortType, BigInteger.ONE);
        assertEquals("int", promoted.operationType().spelling());
        assertEquals(BigInteger.valueOf(32768), promoted.value());
        assertEquals(CppIntegerModel.Overflow.NONE, promoted.overflow());

        var signed = target.resolve("int").orElseThrow();
        var unsigned = target.resolve("unsigned int").orElseThrow();
        var mixed = target.add(signed, BigInteger.valueOf(-1), unsigned, BigInteger.ONE);
        assertEquals("unsigned int", mixed.operationType().spelling());
        assertEquals(BigInteger.ZERO, mixed.value());
        assertEquals(CppIntegerModel.Overflow.UNSIGNED_WRAP, mixed.overflow());

        var outOfRange = target.add(signed, BigInteger.ONE.shiftLeft(40), signed, BigInteger.ZERO);
        assertEquals(CppIntegerModel.Overflow.INVALID_OPERAND, outOfRange.overflow());
        assertTrue(CppIntegerModel.signedSubOverflow(signed, "a", "b").contains("distinct"));
        assertEquals("(bvult a b)", CppIntegerModel.unsignedSubUnderflow(unsigned, "a", "b"));
    }

    @Test void characterTypesUseTheirUnderlyingIntegerConversionRanks() {
        var target = CppIntegerModel.lp64();
        var char8 = target.resolve("char8_t").orElseThrow();
        var char16 = target.resolve("char16_t").orElseThrow();
        var char32 = target.resolve("char32_t").orElseThrow();
        var wchar = target.resolve("wchar_t").orElseThrow();
        assertEquals("int", target.promote(char8).spelling());
        assertEquals("int", target.promote(char16).spelling());
        assertEquals("unsigned int", target.promote(char32).spelling());
        assertEquals("int", target.promote(wchar).spelling());
    }

    @Test void unknownPointerReadIncludesKnownHeapValues() {
        var state = new PointsToAnalysis.State();
        state.addressOf("known", "stack:a");
        state.store("known", "observed-value");
        state.havocPointer("unknown");
        assertTrue(state.load("unknown").contains("observed-value"),
                "a may-alias read must include every reachable known heap value");
    }

    @Test void unknownExceptionTypeDoesNotBecomeAProvenEscape() {
        var hierarchy = new CxxControlEffects.Hierarchy(List.of(
                new CxxControlEffects.ClassInfo("Base", null, Map.of(), false, false)));
        var route = hierarchy.routeException("NotInModel", List.of(
                new CxxControlEffects.Handler("Base", "catch-base")), true);
        assertFalse(route.complete());
        assertTrue(route.escapes());
    }

    @Test void z3NativeLibraryBridgeCanCheckAnActualInductiveInvariant() throws Exception {
        Path backend = Path.of("bin/z3-native");
        Assumptions.assumeTrue(Files.isExecutable(backend), "native libz3 bridge is not executable");
        boolean available;
        try { available = new ProcessBuilder(backend.toString(), "-version").start().waitFor() == 0; }
        catch (Exception e) { available = false; }
        Assumptions.assumeTrue(available, "libz3 shared library is not available");

        java.util.function.Function<String, com.avntsd.expr.Expr> e = com.avntsd.expr.ExprParser::parse;
        var result = LoopInvariantVerifier.verify(e.apply("x == 0"), e.apply("x < 10"),
                e.apply("x >= 0 && x <= 10"), Map.of("x", e.apply("x + 1")),
                e.apply("x >= 10"), true, "./bin/z3-native", 5000);
        assertEquals(LoopInvariantVerifier.Verdict.PROVED, result.verdict());
        assertEquals(4, result.checks().size());
        assertEquals("SAT", result.checks().getFirst().solverStatus());
        assertTrue(result.checks().subList(1, result.checks().size()).stream().allMatch(c -> c.solverStatus().equals("UNSAT")));
        var vacuous = LoopInvariantVerifier.verify(e.apply("x < 0 && x > 0"), e.apply("x < 10"),
                e.apply("x >= 0"), Map.of("x", e.apply("x + 1")), e.apply("x >= 10"),
                true, "./bin/z3-native", 5000);
        assertEquals(LoopInvariantVerifier.Verdict.INCONCLUSIVE, vacuous.verdict());
        assertEquals(LoopInvariantVerifier.Phase.PRECONDITION_FEASIBILITY, vacuous.checks().getFirst().phase());
        assertEquals("UNSAT", vacuous.checks().getFirst().solverStatus());
    }
}
