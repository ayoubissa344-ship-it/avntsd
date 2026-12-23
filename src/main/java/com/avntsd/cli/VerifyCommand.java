package com.avntsd.cli;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Engine;
import com.avntsd.engine.Analyzer;
import com.avntsd.ir.Ir;
import com.avntsd.ir.IrLoader;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.json.Json;
import com.avntsd.report.SarifReport;
import com.avntsd.rules.Rule;
import com.avntsd.rules.RuleParser;
import com.avntsd.symbolic.SymbolicVerifier;
import com.avntsd.util.Hashing;
import com.avntsd.analysis.*;
import com.avntsd.expr.Expr;
import java.io.IOException;
import java.io.PrintStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Implements source/IR symbolic verification while preserving the public verify CLI contract. */
final class VerifyCommand implements Command {
    @Override public String name() { return "verify"; }

    @Override
    public String help() {
        return """
                avntsd verify <project|IR> [--rules <file|dir>] [--solver <path>] [--timeout-ms <n>]
                                [--format text|json|sarif] [--output <file>] [--strict]
                                [--compile-commands <file>] [--replay --unsafe-allow-native-execution]
                Verify return properties with path-sensitive Z3 queries. Clang-typed IR uses LP64 QF_BV
                for the supported integral subset. Legacy authored IR uses mathematical integers.
                Native replay executes code and is not a sandbox.
                """;
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.originalArguments(), context.out(), context.err());
    }

    private static int run(List<String> rest, String[] args, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--rules", "--clang", "--clang-arg", "--compile-commands", "--solver", "--timeout-ms", "--format", "--output"), Set.of("--strict", "--replay", "--unsafe-allow-native-execution"));
        if (o.pos.size() != 1) throw new UsageException("verify expects exactly one <project|IR file> path");
        if (o.flags.containsKey("--replay") && !o.flags.containsKey("--unsafe-allow-native-execution"))
            throw new UsageException("--replay executes compiled project code; add --unsafe-allow-native-execution only for trusted source in an isolated environment");
        String fmt = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json", "sarif").contains(fmt)) throw new UsageException("--format must be text, json, or sarif");
        long timeout;
        try { timeout = Long.parseLong(o.flags.getOrDefault("--timeout-ms", "5000")); }
        catch (NumberFormatException e) { throw new UsageException("--timeout-ms must be a positive integer"); }
        if (timeout < 1 || timeout > 600000) throw new UsageException("--timeout-ms must be between 1 and 600000");
        String solver = o.flags.getOrDefault("--solver", "z3");
        Path project = Path.of(o.pos.get(0));
        if (!Files.exists(project)) throw new UsageException("project path does not exist: " + project);

        List<Path> irs = ProjectInputs.findAuthoredIr(project);
        List<Diagnostic> frontend = new ArrayList<>();
        if (irs.isEmpty() && Files.isDirectory(project)) {
            FrontendResult fr = FrontendRegistry.source().generate(new FrontendRequest(project, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o)));
            frontend.addAll(fr.diagnostics()); irs = fr.irFiles();
        }
        if (irs.isEmpty()) throw new UsageException("no usable C++ functions or *.avir.json IR modules found under " + project);
        List<Path> ruleFiles;
        if (o.flags.containsKey("--rules")) {
            Path rp = Path.of(o.flags.get("--rules"));
            if (!Files.exists(rp)) throw new UsageException("rules path does not exist: " + rp);
            ruleFiles = Analyzer.find(rp, ".rule");
        } else ruleFiles = Analyzer.find(project, ".rule");
        if (ruleFiles.isEmpty()) throw new UsageException("no *.rule files found; pass --rules <file|dir>");

        List<Diagnostic> diagnostics = new ArrayList<>(frontend);
        record ParsedRules(Path path, String sha256, List<Rule> rules) {}
        List<ParsedRules> parsedFiles = new ArrayList<>();
        Map<String, String> ruleOrigins = new HashMap<>();
        for (Path rp : ruleFiles) {
            String raw = Files.readString(rp);
            RuleParser.Result parsed = RuleParser.parse(raw, rp.toString());
            diagnostics.addAll(parsed.diagnostics());
            if (!parsed.hasErrors()) {
                for (Rule rule : parsed.rules()) {
                    String previous = ruleOrigins.putIfAbsent(rule.id(), rp.toString());
                    if (previous != null)
                        diagnostics.add(Diagnostic.error("R015", "duplicate rule ID '" + rule.id() + "' across rule files; first declared in " + previous,
                                rp.toString(), rule.line(), 1));
                }
                parsedFiles.add(new ParsedRules(rp, Hashing.sha256(raw), parsed.rules()));
            }
        }
        List<Map<String, Object>> findings = new ArrayList<>();
        boolean matchedAny = false;
        for (Path ip : irs) {
            IrLoader.Result loaded = IrLoader.load(ip);
            diagnostics.addAll(loaded.diagnostics());
            if (loaded.module() == null) continue;
            Ir.Module module = loaded.module();
            InterproceduralAnalysis.Result interprocedural = InterproceduralAnalysis.analyze(module);
            for (ParsedRules parsedFile : parsedFiles) {
                for (Rule rule : parsedFile.rules()) {
                    boolean matched = false;
                    for (Ir.Function function : module.functions()) {
                        if (!rule.function().equals("*") && !rule.function().equals(function.name())) continue;
                        matched = true; matchedAny = true;
                        SymbolicVerifier.Result vr = SymbolicVerifier.verify(module, function, rule, solver, timeout, interprocedural.summaries());
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("ruleId", vr.ruleId()); item.put("function", vr.function());
                        item.put("status", vr.status().name()); item.put("solverStatus", vr.solverStatus());
                        item.put("classification", vr.classification()); item.put("message", vr.message());
                        item.put("ruleSeverity", rule.severity());
                        if (rule.cwe() != null) item.put("cwe", rule.cwe());
                        if (rule.description() != null) item.put("description", rule.description());
                        if (rule.recommendation() != null) item.put("recommendation", rule.recommendation());
                        item.put("file", module.sourceFile()); item.put("line", vr.line());
                        item.put("irPath", module.irPath()); item.put("irSha256", module.sha256());
                        item.put("ruleFile", parsedFile.path().toString()); item.put("ruleSha256", parsedFile.sha256());
                        item.put("ruleLine", rule.line());
                        try {
                            Path sourcePath = Path.of(module.sourceFile());
                            if (!sourcePath.isAbsolute()) sourcePath = ip.toAbsolutePath().getParent().resolve(sourcePath).normalize();
                            if (Files.isRegularFile(sourcePath)) {
                                item.put("sourceSha256", Hashing.sha256File(sourcePath));
                                if (vr.line() > 0) {
                                    List<String> sourceLines = Files.readAllLines(sourcePath);
                                    if (vr.line() <= sourceLines.size()) item.put("sourceLine", sourceLines.get(vr.line() - 1));
                                }
                            }
                        } catch (Exception ignored) { /* source snapshots may not be present for imported IR */ }
                        item.put("path", vr.path());
                        if (vr.counterexampleModel() != null) item.put("counterexampleModel", vr.counterexampleModel());
                        if (vr.smtQuery() != null) item.put("smtQuery", vr.smtQuery());
                        item.put("pathsChecked", vr.pathsChecked()); item.put("explorationComplete", vr.explorationComplete());
                        item.put("solverTimeMs", vr.solverTimeMs()); item.put("solverVersion", vr.solverVersion());
                        item.put("assumptions", vr.assumptions());
                        InterproceduralAnalysis.Summary ownSummary = interprocedural.summaries().get(function.symbol());
                        item.put("interproceduralSummary", ownSummary == null ? "UNAVAILABLE" :
                                (ownSummary.complete() ? "AVAILABLE" : "INCONCLUSIVE: " + ownSummary.reason()));
                        if (o.flags.containsKey("--replay") && vr.status() == SymbolicVerifier.Status.VIOLATION &&
                                vr.counterexampleModel() != null && Files.isRegularFile(resolveSourcePath(module, ip)) &&
                                replayableRule(rule, function)) {
                            Expr replayProperty = rule.require();
                            if (rule.when() != null)
                                replayProperty = new Expr.Bin("||", new Expr.Un("!", rule.when()), replayProperty);
                            CounterexampleReplay.Result replayResult = CounterexampleReplay.replayProperty(
                                    resolveSourcePath(module, ip), function.name(), function.params(), function.variableTypes(),
                                    vr.counterexampleModel(), replayProperty,
                                    o.flags.getOrDefault("--clang", "clang++"), timeout);
                            Map<String, Object> replayEvidence = new LinkedHashMap<>();
                            replayEvidence.put("status", replayResult.status().name());
                            replayEvidence.put("message", replayResult.output());
                            replayEvidence.put("elapsedMs", replayResult.elapsedMs());
                            replayEvidence.put("executionMode", "NATIVE_UNSANDBOXED");
                            replayEvidence.put("compiler", o.flags.getOrDefault("--clang", "clang++"));
                            replayEvidence.put("parameterTypes", function.params().stream().collect(
                                    java.util.stream.Collectors.toMap(name -> name,
                                            name -> typeJson(function.variableTypes().getOrDefault(name, Ir.ValueType.unknown(""))),
                                            (a, b) -> a, TreeMap::new)));
                            if (replayResult.harness() != null) replayEvidence.put("harness", replayResult.harness());
                            item.put("nativeReplay", replayEvidence);
                        } else if (o.flags.containsKey("--replay") && vr.status() == SymbolicVerifier.Status.VIOLATION) {
                            item.put("nativeReplay", Map.of("status", "NOT_ATTEMPTED",
                                    "message", "Replay requires a source file and a rule expressible using parameters and result only."));
                        }
                        item.put("solverQueries", vr.solverQueries().stream().map(q -> Map.of(
                            "phase", q.phase(), "path", q.path(), "status", q.status(), "smt", q.smt())).toList());
                        findings.add(item);
                    }
                    if (!matched) diagnostics.add(Diagnostic.warning("R030", "rule '" + rule.id() + "' matches no function in module " + module.name(), parsedFile.path().toString(), rule.line(), 1));
                }
            }
        }
        if (diagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR)) {
            if (fmt.equals("sarif")) ReportWriter.write(SarifReport.fromSymbolicFindings(List.of(), diagnostics,
                    "avntsd " + String.join(" ", args)) + "\n", o.flags.get("--output"), out, err);
            else if (fmt.equals("json")) {
                Map<String, Object> invalid = new LinkedHashMap<>();
                invalid.put("schema", "avntsd-symbolic-report/1");
                invalid.put("version", Engine.VERSION);
                invalid.put("status", "invalid_input");
                invalid.put("diagnostics", diagnostics.stream().map(Diagnostic::toMap).toList());
                ReportWriter.write(Json.write(invalid, true) + "\n", o.flags.get("--output"), out, err);
            } else for (Diagnostic d : diagnostics) err.println(d.format());
            return 3;
        }
        if (!matchedAny) throw new UsageException("no rules matched any analyzed function");
        long violations = findings.stream().filter(x -> "VIOLATION".equals(x.get("status"))).count();
        long potentials = findings.stream().filter(x -> "POTENTIAL".equals(x.get("status"))).count();
        long inconclusive = findings.stream().filter(x -> "INCONCLUSIVE".equals(x.get("status"))).count();
        if (fmt.equals("sarif")) {
            ReportWriter.write(SarifReport.fromSymbolicFindings(findings, diagnostics, "avntsd " + String.join(" ", args)) + "\n",
                    o.flags.get("--output"), out, err);
        } else if (fmt.equals("json")) {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", "avntsd-symbolic-report/1"); report.put("version", Engine.VERSION);
            report.put("solver", solver); report.put("timeoutMs", timeout);
            report.put("command", "avntsd " + String.join(" ", args)); report.put("findings", findings);
            long verified = findings.stream().filter(x -> "VERIFIED".equals(x.get("status"))).count();
            report.put("summary", Map.of("total", findings.size(), "violations", violations, "potential", potentials,
                    "verified", verified, "inconclusive", inconclusive));
            report.put("diagnostics", diagnostics.stream().map(Diagnostic::toMap).toList());
            ReportWriter.write(Json.write(report, true) + "\n", o.flags.get("--output"), out, err);
        } else {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            PrintStream textOut = new PrintStream(buffer, true, StandardCharsets.UTF_8);
            for (Diagnostic d : diagnostics) if (d.severity() != Diagnostic.Severity.ERROR) textOut.println(d.format());
            textOut.println("avntSD symbolic verification " + Engine.VERSION);
            for (Map<String, Object> f : findings) {
                textOut.println("\n" + f.get("status") + "  " + f.get("ruleId") + "  " + f.get("function")
                        + "  [" + f.get("ruleSeverity") + "]" + (f.get("cwe") == null ? "" : " " + f.get("cwe")));
                textOut.println("  location=" + f.get("file") + ":" + f.get("line") + " rule=" + f.get("ruleFile") + ":" + f.get("ruleLine"));
                textOut.println("  " + f.get("message"));
                textOut.println("  solver=" + f.get("solverStatus") + " version=" + f.get("solverVersion") + " timeMs=" + f.get("solverTimeMs"));
                if (f.containsKey("counterexampleModel")) textOut.println("  MODEL: " + f.get("counterexampleModel"));
                if (f.containsKey("path") && !((List<?>) f.get("path")).isEmpty()) textOut.println("  PATH: " + f.get("path"));
                Object queryData = f.get("solverQueries");
                if (queryData instanceof List<?> queries) for (Object q : queries) if (q instanceof Map<?, ?> qm) {
                    textOut.println("  QUERY " + qm.get("phase") + " [" + qm.get("status") + "] path=" + qm.get("path"));
                    textOut.println("    SMT: " + qm.get("smt"));
                }
            }
            textOut.println("\nSUMMARY: " + findings.size() + " finding(s), " + violations + " violation(s), "
                    + potentials + " potential, " + inconclusive + " inconclusive");
            textOut.flush();
            ReportWriter.write(buffer.toString(StandardCharsets.UTF_8), o.flags.get("--output"), out, err);
        }
        if (violations > 0) return 1;
        if (o.flags.containsKey("--strict") && (potentials > 0 || inconclusive > 0)) return 1;
        return 0;
    }

    private static Path resolveSourcePath(Ir.Module module, Path irPath) {
        Path sourcePath = Path.of(module.sourceFile());
        if (!sourcePath.isAbsolute()) sourcePath = irPath.toAbsolutePath().getParent().resolve(sourcePath).normalize();
        return sourcePath;
    }

    private static boolean replayableRule(Rule rule, Ir.Function function) {
        Set<String> allowed = new HashSet<>(function.params());
        allowed.add("result");
        Set<String> vars = new HashSet<>(Expr.vars(rule.require()));
        if (rule.when() != null) vars.addAll(Expr.vars(rule.when()));
        return allowed.containsAll(vars);
    }


    private static Map<String,Object> typeJson(Ir.ValueType type) {
        Map<String,Object> value = new LinkedHashMap<>();
        value.put("spelling", type.spelling());
        value.put("kind", type.kind().name().toLowerCase(Locale.ROOT));
        value.put("bits", type.bits());
        value.put("signed", type.signed());
        if (!type.pointeeType().isEmpty()) value.put("pointeeType", type.pointeeType());
        return value;
    }
}
