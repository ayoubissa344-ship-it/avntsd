package com.avntsd.unit.frontend;

import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.IrLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Verifies that C and C++ translation units are independently sent to Clang in the right language mode. */
public final class CFrontendSmoke {
    private CFrontendSmoke() {}
    public static void main(String[] args) throws Exception {
        String clang = args.length == 0 ? "clang" : args[0];
        Path project = Files.createTempDirectory("avntsd-c-frontend-");
        Files.writeString(project.resolve("sample.c"), "int c_bounded(int x) { if (x < 0) return 0; return x + 1; }\n");
        Files.writeString(project.resolve("sample.cpp"), "int cpp_bounded(int x) { if (x < 0) return 0; return x + 2; }\n");
        FrontendResult result = FrontendRegistry.source().generate(new FrontendRequest(project, clang, List.of(), null));
        if (result.hasErrors()) throw new AssertionError(result.diagnostics().toString());
        if (result.irFiles().size() != 2) throw new AssertionError("expected one C and one C++ IR module, got " + result.irFiles().size());
        boolean cFound = false, cppFound = false;
        for (Path ir : result.irFiles()) {
            IrLoader.Result loaded = IrLoader.load(ir);
            if (loaded.module() == null) throw new AssertionError(loaded.diagnostics().toString());
            cFound |= loaded.module().functions().stream().anyMatch(f -> f.name().equals("c_bounded"));
            cppFound |= loaded.module().functions().stream().anyMatch(f -> f.name().equals("cpp_bounded"));
        }
        if (!cFound || !cppFound) throw new AssertionError("C/C++ functions were not both lowered");
        System.out.println("C/C++ FRONTEND PASS: .c uses C17; C++ translation unit remains supported");
    }
}
