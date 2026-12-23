package com.avntsd.engine;

import com.avntsd.diag.Diagnostic;
import com.avntsd.analysis.Absint;
import com.avntsd.analysis.ProjectMemorySsa;
import com.avntsd.ir.Ir;
import com.avntsd.ir.IrLoader;
import com.avntsd.rules.Rule;
import com.avntsd.rules.RuleParser;
import com.avntsd.util.Hashing;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Orchestrates loading, validation and evaluation. Invalid input stops analysis (no partial, misleading results). */
public final class Analyzer {
    private Analyzer() {}

    public record Result(List<Finding> findings, List<Diagnostic> diagnostics,
                         List<Map<String, String>> irInputs, List<Map<String, String>> ruleInputs,
                         ProjectMemorySsa.Result projectMemorySsa) {
        public boolean hasErrors() { return diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR); }
    }

    public static List<Path> find(Path root, String suffix) throws IOException {
        if (Files.isRegularFile(root)) return root.toString().endsWith(suffix) ? List.of(root) : List.of();
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).filter(p -> p.toString().endsWith(suffix)).sorted().toList();
        }
    }

    public static Result analyze(List<Path> irFiles, List<Path> ruleFiles, String command) {
        return analyze(irFiles, ruleFiles, command, null);
    }

    /** Analyze with a project memory model already constructed by the unified project engine. */
    public static Result analyze(List<Path> irFiles, List<Path> ruleFiles, String command,
                                 ProjectMemorySsa.Result suppliedProjectMemory) {
        List<Diagnostic> diags = new ArrayList<>();
        List<Ir.Module> mods = new ArrayList<>();
        List<Map<String, String>> irIn = new ArrayList<>(), ruleIn = new ArrayList<>();
        for (Path p : irFiles) {
            IrLoader.Result lr = IrLoader.load(p);
            diags.addAll(lr.diagnostics());
            if (lr.module() != null) {
                mods.add(lr.module());
                irIn.add(Map.of("path", p.toString(), "sha256", lr.module().sha256()));
            }
        }
        record RF(Path path, String sha, List<Rule> rules) {}
        List<RF> rfs = new ArrayList<>();
        for (Path p : ruleFiles) {
            String text;
            try { text = Files.readString(p); }
            catch (IOException e) { diags.add(Diagnostic.error("R000", "cannot read rule file: " + e.getMessage(), p.toString(), 0, 0)); continue; }
            RuleParser.Result rr = RuleParser.parse(text, p.toString());
            diags.addAll(rr.diagnostics());
            String sha = Hashing.sha256(text);
            rfs.add(new RF(p, sha, rr.rules()));
            ruleIn.add(Map.of("path", p.toString(), "sha256", sha));
        }
        Map<String, String> ruleOrigins = new HashMap<>();
        for (RF rf : rfs) for (Rule rule : rf.rules()) {
            String previous = ruleOrigins.putIfAbsent(rule.id(), rf.path().toString());
            if (previous != null)
                diags.add(Diagnostic.error("R015", "duplicate rule ID '" + rule.id() + "' across rule files; first declared in " + previous,
                        rf.path().toString(), rule.line(), 1));
        }
        boolean err = diags.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
        if (err) return new Result(List.of(), diags, irIn, ruleIn, null);

        List<Finding> out = new ArrayList<>();
        ProjectMemorySsa.Result projectMemory = suppliedProjectMemory == null
                ? ProjectMemorySsa.analyze(mods) : suppliedProjectMemory;
        Map<Ir.Module, Absint.ModuleContext> analysisContexts = new IdentityHashMap<>();
        for (Ir.Module module : mods) analysisContexts.put(module, projectMemory.contextFor(module));
        for (RF rf : rfs) {
            for (Rule r : rf.rules()) {
                boolean matched = false;
                for (Ir.Module m : mods) {
                    for (Ir.Function f : m.functions()) {
                        if (!r.function().equals("*") && !r.function().equals(f.name())) continue;
                        matched = true;
                        Engine.Context ctx = new Engine.Context(command, m.irPath(), m.sha256(), rf.path().toString(), rf.sha());
                        out.add(attachSnippet(Engine.evaluate(m, f, r, ctx, analysisContexts.get(m)), m));
                    }
                }
                if (!matched)
                    diags.add(Diagnostic.warning("R030", "rule '" + r.id() + "' matches no function in the analyzed modules", rf.path().toString(), r.line(), 1));
            }
        }
        return new Result(out, diags, irIn, ruleIn, projectMemory);
    }

    private static Finding attachSnippet(Finding f, Ir.Module m) {
        if (f.line() <= 0) return f;
        try {
            Path ir = Path.of(m.irPath()).toAbsolutePath();
            Path src = ir.getParent().resolve(m.sourceFile());
            if (!Files.isRegularFile(src)) return f;
            List<String> lines = Files.readAllLines(src);
            if (f.line() > lines.size()) return f;
            return f.withSnippet(lines.get(f.line() - 1));
        } catch (Exception e) {
            return f;
        }
    }
}
