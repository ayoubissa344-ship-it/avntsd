package com.avntsd.contracts.analysis;

import com.avntsd.analysis.InterproceduralMemoryEffects;
import com.avntsd.expr.Expr;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.Ir;
import com.avntsd.ir.IrLoader;
import com.avntsd.semantic.TypedSmtLib;
import java.nio.file.*;
import java.util.*;

/** End-to-end Clang AST conversion preservation and pointer-argument effect propagation. */
public final class ClangTypedConversionContract {
    private static int checks;
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        String clang = System.getenv().getOrDefault("CLANGXX", "clang++");
        Path source = Path.of(args.length == 0 ? "src/test/resources/cpp/conversions/conversions-and-effects.cpp" : args[0]);
        Path temp = Files.createTempDirectory("avntsd-cpp-conversion-");
        try {
            Path copy = temp.resolve(source.getFileName());
            Files.copy(source, copy);
            FrontendResult frontend = FrontendRegistry.source().generate(new FrontendRequest(temp, clang, List.of(), null));
            check(!frontend.hasErrors(), "Clang frontend must preserve the supported typed conversion/call fixture: " + frontend.diagnostics());
            check(frontend.irFiles().size() == 1, "one translation unit must produce one IR module");
            IrLoader.Result loaded = IrLoader.load(frontend.irFiles().getFirst());
            check(loaded.module() != null, "generated IR must reload: " + loaded.diagnostics());
            Ir.Module module = loaded.module();
            Ir.Function cast = module.functions().stream().filter(f -> f.name().equals("cast_roundtrip")).findFirst().orElseThrow();
            Ir.Return returned = cast.blocks().values().stream().map(Ir.Block::term).filter(Ir.Return.class::isInstance)
                    .map(Ir.Return.class::cast).filter(r -> r.value() != null).findFirst().orElseThrow();
            check(returned.value() instanceof Expr.Cast, "return expression must retain explicit/implicit integral casts");
            TypedSmtLib.Encoded encoded = new TypedSmtLib.Context(cast.variableTypes(), cast.returnType()).encode(returned.value());
            check(encoded.type() != null && encoded.type().spelling().equals("int"),
                    "typed SMT encoding must resolve the final return conversion to int");
            for (String functionName : List.of("c_style_roundtrip", "functional_roundtrip", "bool_roundtrip")) {
                Ir.Function function = module.functions().stream().filter(f -> f.name().equals(functionName)).findFirst().orElseThrow();
                Ir.Return term = function.blocks().values().stream().map(Ir.Block::term).filter(Ir.Return.class::isInstance)
                        .map(Ir.Return.class::cast).filter(r -> r.value() != null).findFirst().orElseThrow();
                TypedSmtLib.Encoded conversion = new TypedSmtLib.Context(function.variableTypes(), function.returnType()).encode(term.value());
                check(conversion.type() != null && conversion.type().spelling().equals("int"),
                        functionName + " must retain its source cast and final return type in typed SMT");
            }

            InterproceduralMemoryEffects.Result effects = InterproceduralMemoryEffects.analyze(module);
            var root = effects.summaries().get(module.functions().stream().filter(f -> f.name().equals("root")).findFirst().orElseThrow().symbol());
            check(root != null && root.complete(), "acyclic source-derived nested pointer calls should have a complete may-effect summary: " + root.reason());
            check(root.effects().stream().anyMatch(e -> e.parameter().equals("argument")
                            && e.path().equals(".field(length)") && e.kind() == InterproceduralMemoryEffects.Kind.WRITE),
                    "source-derived nested member write must propagate to root pointer parameter");
            System.out.println("CLANG TYPED CONVERSION CONTRACT PASS: " + checks + " assertions");
        } finally {
            try (var paths = Files.walk(temp)) {
                paths.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
            }
        }
    }
}
