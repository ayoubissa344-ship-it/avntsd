package com.avntsd.cli;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Analyzer;
import com.avntsd.engine.Engine;
import com.avntsd.engine.Finding;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.json.Json;
import com.avntsd.report.Report;
import com.avntsd.report.ReportFormat;
import com.avntsd.report.ReportFormats;
import com.avntsd.report.SarifReport;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Implements the public scan/analyze command while preserving its CLI contract. */
final class ScanCommand implements Command {
    @Override public String name() { return "scan"; }
    @Override public List<String> aliases() { return List.of("analyze"); }

    @Override
    public String help() {
        return """
                avntsd scan <project|IR> [--rules <file|dir>] [--format text|json|sarif]
                              [--output <file>] [--strict] [--clang <path>] [--clang-arg <arg>] [--compile-commands <file>]
                Analyze supported C++/IR with rule-driven concrete and abstract analyses.
                Exit 1 means a violation, or uncertainty when --strict is selected.
                """;
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.originalArguments(), context.out(), context.err());
    }

    private static int run(List<String> rest, String[] args, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--rules", "--format", "--clang", "--clang-arg", "--compile-commands", "--output"), Set.of("--strict"));
        if (o.pos.size() != 1) throw new UsageException("scan expects exactly one <project> path");
        String fmt = o.flags.getOrDefault("--format", "text");
        if (ReportFormats.find(fmt) == null) throw new UsageException("--format must be " + ReportFormats.describe());
        Path project = Path.of(o.pos.get(0));
        if (!Files.exists(project)) throw new UsageException("project path does not exist: " + project);
        List<Path> irs = ProjectInputs.findAuthoredIr(project);
        List<Diagnostic> frontendDiagnostics = new ArrayList<>();
        if (irs.isEmpty() && Files.isDirectory(project)) {
            FrontendResult fr = FrontendRegistry.source().generate(new FrontendRequest(project, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o)));
            frontendDiagnostics.addAll(fr.diagnostics()); irs = fr.irFiles();
        }
        String command = "avntsd " + String.join(" ", args);
        if (irs.isEmpty()) {
            String report;
            if (fmt.equals("json")) {
                Map<String,Object> m = new LinkedHashMap<>();
                m.put("schema", "avntsd-report/1"); m.put("status", "NO_ANALYZABLE_IR");
                m.put("tool", Map.of("name", "avntSD", "version", Engine.VERSION));
                m.put("command", command); m.put("findings", List.of());
                m.put("summary", Map.of("total", 0));
                m.put("frontendDiagnostics", frontendDiagnostics.stream().map(Diagnostic::toMap).toList());
                m.put("diagnostics", frontendDiagnostics.stream().map(Diagnostic::toMap).toList());
                m.put("coverageStatus", "NO_ANALYZABLE_IR");
                report = Json.write(m, true) + "\n";
            } else if (fmt.equals("sarif")) {
                report = SarifReport.fromFindings(List.of(), frontendDiagnostics, command) + "\n";
            } else {
                StringBuilder textReport = new StringBuilder("avntSD scan: NO_ANALYZABLE_IR\n");
                for (Diagnostic d : frontendDiagnostics) textReport.append(d.format()).append('\n');
                report = textReport.toString();
            }
            ReportWriter.write(report, o.flags.get("--output"), out, err);
            return frontendDiagnostics.stream().anyMatch(d -> d.code().equals("C001")) ? 2 : 3;
        }
        List<Path> rules;
        if (o.flags.containsKey("--rules")) {
            Path rp = Path.of(o.flags.get("--rules"));
            if (!Files.exists(rp)) throw new UsageException("rules path does not exist: " + rp);
            rules = Analyzer.find(rp, ".rule");
        } else rules = Analyzer.find(project, ".rule");
        if (rules.isEmpty()) throw new UsageException("no *.rule files found; pass --rules <file|dir>");

        Analyzer.Result r = Analyzer.analyze(irs, rules, command);
        List<Diagnostic> allDiagnostics = new ArrayList<>(frontendDiagnostics);
        allDiagnostics.addAll(r.diagnostics());
        if (r.hasErrors()) {
            if (fmt.equals("json")) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("schema", "avntsd-report/1"); m.put("status", "invalid_input");
                m.put("frontendDiagnostics", frontendDiagnostics.stream().map(Diagnostic::toMap).toList());
                m.put("diagnostics", allDiagnostics.stream().map(Diagnostic::toMap).toList());
                ReportWriter.write(Json.write(m, true), o.flags.get("--output"), out, err);
            } else if (fmt.equals("sarif")) {
                ReportWriter.write(SarifReport.fromFindings(List.of(), allDiagnostics, command), o.flags.get("--output"), out, err);
            } else {
                for (Diagnostic d : allDiagnostics) err.println(d.format());
                err.println("analysis not run: fix the errors above");
            }
            return 3;
        }
        String report = ReportFormats.find(fmt).render(new ReportFormat.Input(r, command, frontendDiagnostics));
        ReportWriter.write(report, o.flags.get("--output"), out, err);
        Map<Finding.Status, Integer> s = Report.summary(r.findings());
        boolean strict = o.flags.containsKey("--strict");
        boolean frontendErrors = frontendDiagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
        boolean frontendWarnings = frontendDiagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING);
        if (frontendErrors) return 3;
        if (s.get(Finding.Status.VIOLATION) > 0) return 1;
        if (strict && (frontendWarnings || s.get(Finding.Status.POTENTIAL) > 0 || s.get(Finding.Status.INCONCLUSIVE) > 0)) return 1;
        return 0;
    }
}
