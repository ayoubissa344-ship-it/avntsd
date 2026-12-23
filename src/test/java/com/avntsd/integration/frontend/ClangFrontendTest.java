package com.avntsd.integration.frontend;

import static org.junit.jupiter.api.Assertions.*;

import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.IrLoader;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import java.io.IOException;
import org.junit.jupiter.api.io.TempDir;

class ClangFrontendTest {
    @TempDir Path temp;

    @Test void lowersDirectCallInReturnPositionForSameModuleSummary() throws Exception {
        String clang = System.getenv().getOrDefault("CLANGXX", "clang++");
        Process probe;
        try { probe = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start(); }
        catch (IOException missing) { Assumptions.abort("Clang is not installed"); return; }
        Assumptions.assumeTrue(probe.waitFor() == 0, "Clang is not available");
        Path cpp = temp.resolve("interprocedural.cpp");
        Files.writeString(cpp, "int helper(int x) { return x - 1; }\nint target(int x) { return helper(x); }\n");
        FrontendResult result = FrontendRegistry.source().generate(new FrontendRequest(temp, clang, List.of(), null));
        assertFalse(result.hasErrors(), result.diagnostics().toString());
        IrLoader.Result loaded = IrLoader.load(result.irFiles().getFirst());
        assertNotNull(loaded.module(), loaded.diagnostics().toString());
        var target = loaded.module().functions().stream().filter(f -> f.name().equals("target")).findFirst().orElseThrow();
        assertTrue(target.blocks().values().stream().flatMap(b -> b.stmts().stream())
                .anyMatch(st -> st instanceof com.avntsd.ir.Ir.Call c && c.callee().equals("helper")));
        var summaries = com.avntsd.analysis.InterproceduralAnalysis.analyze(loaded.module()).summaries();
        assertTrue(summaries.get(loaded.module().functions().stream().filter(f -> f.name().equals("helper")).findFirst().orElseThrow().symbol()).complete());
        var targetFunction = loaded.module().functions().stream().filter(f -> f.name().equals("target")).findFirst().orElseThrow();
        assertTrue(summaries.get(targetFunction.symbol()).complete(), summaries.get(targetFunction.symbol()).reason());
    }

    @Test void lowersRealCppAstIntoSourceMappedControlFlowIr() throws Exception {
        String clang = System.getenv().getOrDefault("CLANGXX", "clang++");
        Process probe;
        try { probe = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start(); }
        catch (IOException missing) { Assumptions.abort("Clang is not installed"); return; }
        Assumptions.assumeTrue(probe.waitFor() == 0, "Clang is not available");
        Path cpp = temp.resolve("sample.cpp");
        Files.writeString(cpp, """
            int positive(int x) {
              int r = 0;
              if (x > 0) r = x; else r = 1;
              return r;
            }
            """);
        FrontendResult result = FrontendRegistry.source().generate(new FrontendRequest(temp, clang, List.of(), null));
        assertFalse(result.hasErrors(), result.diagnostics().toString());
        assertEquals(1, result.irFiles().size());
        IrLoader.Result loaded = IrLoader.load(result.irFiles().get(0));
        assertNotNull(loaded.module(), loaded.diagnostics().toString());
        var fn = loaded.module().functions().stream().filter(f -> f.name().equals("positive")).findFirst().orElseThrow();
        assertTrue(fn.blocks().size() >= 5);
        assertTrue(fn.blocks().values().stream().anyMatch(b -> b.term() instanceof com.avntsd.ir.Ir.Branch));
        assertTrue(fn.blocks().values().stream().anyMatch(b -> b.term() instanceof com.avntsd.ir.Ir.Return r && r.loc().line() == 4 && r.loc().col() > 0));
    }
    @Test void failsClosedForSourceExceptionsAndConcurrency() throws Exception {
        String clang = System.getenv().getOrDefault("CLANGXX", "clang++");
        Process probe;
        try { probe = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start(); }
        catch (IOException missing) { Assumptions.abort("Clang is not installed"); return; }
        Assumptions.assumeTrue(probe.waitFor() == 0, "Clang is not available");
        Path cpp = temp.resolve("unsupported-effects.cpp");
        Files.writeString(cpp, """
            namespace std {
                class thread {
                public:
                    void join();
                };
            }
            int exceptional(int x) { try { if (x) throw x; return 0; } catch (int) { return -1; } }
            int concurrent(std::thread& worker) { worker.join(); return 1; }
            int supported(int x) { return x + 1; }
            """);
        FrontendResult result = FrontendRegistry.source().generate(new FrontendRequest(temp, clang, List.of(), null));
        assertFalse(result.hasErrors(), result.diagnostics().toString());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.code().equals("C013")), result.diagnostics().toString());
        assertTrue(result.diagnostics().stream().anyMatch(d -> d.code().equals("C014")), result.diagnostics().toString());
        assertEquals(1, result.irFiles().size());
        IrLoader.Result loaded = IrLoader.load(result.irFiles().getFirst());
        assertNotNull(loaded.module(), loaded.diagnostics().toString());
        assertTrue(loaded.module().functions().stream().anyMatch(f -> f.name().equals("supported")));
        assertFalse(loaded.module().functions().stream().anyMatch(f -> f.name().equals("exceptional") || f.name().equals("concurrent")));
    }

}
