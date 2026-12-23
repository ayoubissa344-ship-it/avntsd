package com.avntsd.unit.frontend;

import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.IrLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class SourceFeatureGateSmoke {
    public static void main(String[] args) throws Exception {
        String clang = args.length == 0 ? "clang++" : args[0];
        Path temp = Files.createTempDirectory("avntsd-source-gate-");
        try {
            Path cpp = temp.resolve("gate.cpp");
            Files.writeString(cpp, """
                int join();
                int async(int);
                void longjmp(void*, int);
                int exceptional(int x) { try { if (x) throw x; return 0; } catch (int) { return -1; } }
                int concurrent() { join(); return 1; }
                int async_launch() { async(1); return 0; }
                int nonlocal_control(void* env) { longjmp(env, 1); return 0; }
                #include <atomic>
                std::atomic<int> cpp_shared{0};
                int cpp_atomic_read() { return cpp_shared.load(std::memory_order_relaxed); }
                int supported(int x) { return x + 1; }
                """);
            Path cSource = temp.resolve("atomic.c");
            Files.writeString(cSource, """
                #include <stdatomic.h>
                _Atomic int c_shared = 0;
                int c11_atomic_read(void) { return atomic_load_explicit(&c_shared, memory_order_relaxed); }
                int c11_atomic_update(void) { return atomic_fetch_add_explicit(&c_shared, 1, memory_order_acq_rel); }
                int compiler_atomic_read(int *p) { return __atomic_load_n(p, __ATOMIC_SEQ_CST); }
                int supported_c(int x) { return x + 2; }
                """);
            FrontendResult result = FrontendRegistry.source().generate(new FrontendRequest(temp, clang, List.of(), null));
            if (result.hasErrors()) throw new AssertionError(result.diagnostics().toString());
            boolean exception = result.diagnostics().stream().anyMatch(d -> d.code().equals("C013"));
            boolean concurrency = result.diagnostics().stream().anyMatch(d -> d.code().equals("C014"));
            boolean nonLocal = result.diagnostics().stream().anyMatch(d -> d.code().equals("C015"));
            if (!exception || !concurrency || !nonLocal) throw new AssertionError("source feature gate missed constructs: " + result.diagnostics());
            if (result.irFiles().size() != 2) throw new AssertionError("supported C/C++ function IR missing: " + result.irFiles());
            java.util.Set<String> names = new java.util.TreeSet<>();
            for (Path ir : result.irFiles()) {
                IrLoader.Result loaded = IrLoader.load(ir);
                if (loaded.module() == null) throw new AssertionError(loaded.diagnostics().toString());
                loaded.module().functions().forEach(f -> names.add(f.name()));
            }
            for (String required : List.of("supported", "supported_c"))
                if (!names.contains(required)) throw new AssertionError("supported function missing: " + required + " from " + names);
            for (String forbidden : List.of("exceptional", "concurrent", "async_launch", "nonlocal_control", "cpp_atomic_read", "c11_atomic_read", "c11_atomic_update", "compiler_atomic_read"))
                if (names.contains(forbidden)) throw new AssertionError("unsupported function leaked into IR: " + forbidden + " from " + names);
            List<String> atomicDiagnostics = result.diagnostics().stream().map(d -> d.message().toLowerCase(java.util.Locale.ROOT)).filter(m -> m.contains("atomic")).toList();
            if (atomicDiagnostics.size() < 3) throw new AssertionError("C11/compiler atomic operations were not all identified: " + result.diagnostics());
            System.out.println("SOURCE FEATURE GATE PASS: exceptions, C++ concurrency, C11 atomics, compiler atomic builtins and non-local control excluded; supported C/C++ functions retained");
        } finally {
            try (var paths = Files.walk(temp)) { for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
    }
}
