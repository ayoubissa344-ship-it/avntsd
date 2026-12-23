package com.avntsd.cli;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Analyzer;
import com.avntsd.engine.Finding;
import com.avntsd.engine.GitRepositoryScanner;
import com.avntsd.json.Json;
import com.avntsd.report.Report;
import com.avntsd.report.SarifReport;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Implements repository intake and analysis for the public scan-git command. */
final class ScanGitCommand implements Command {
    @Override public String name() { return "scan-git"; }

    @Override
    public String help() {
        return """
                avntsd scan-git <git-url> --rules <file|dir> [--ref <branch|tag|commit>] [--include <glob>]
                                  [--header-include <glob>] [--max-files <n>] [--keep-worktree]
                                  [--clang <path>] [--clang-arg <arg>] [--format text|json|sarif]
                Uses a Git partial clone with blob:none, selects C/C++ translation units from the tree,
                fetches only selected source blobs and reachable in-repository headers, then runs the same
                project analysis engine as scan. Unselected files are not analyzed.
                """;
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.originalArguments(), context.out(), context.err());
    }

    private static int run(List<String> rest, String[] args, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--rules", "--ref", "--include", "--header-include", "--max-files", "--clang", "--clang-arg", "--format", "--output"), Set.of("--keep-worktree", "--strict"));
        if (o.pos.size() != 1) throw new UsageException("scan-git expects exactly one Git remote URL");
        if (!o.flags.containsKey("--rules")) throw new UsageException("scan-git requires --rules <file|directory>");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json", "sarif").contains(format)) throw new UsageException("scan-git --format must be text, json, or sarif");
        Path rulesPath = Path.of(o.flags.get("--rules"));
        if (!Files.exists(rulesPath)) throw new UsageException("rules path does not exist: " + rulesPath);
        List<Path> rules = Analyzer.find(rulesPath, ".rule");
        if (rules.isEmpty()) throw new UsageException("scan-git found no .rule files under " + rulesPath);
        int maxFiles;
        try { maxFiles = Integer.parseInt(o.flags.getOrDefault("--max-files", "250")); }
        catch (NumberFormatException e) { throw new UsageException("--max-files must be an integer from 1 to 5000"); }
        List<String> sourcePatterns = splitRepeated(o.flags.get("--include"));
        List<String> headerPatterns = splitRepeated(o.flags.get("--header-include"));
        GitRepositoryScanner.Result git = GitRepositoryScanner.scan(o.pos.getFirst(), o.flags.getOrDefault("--ref", ""),
                sourcePatterns, headerPatterns, maxFiles, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o),
                o.flags.containsKey("--keep-worktree"));
        try {
            String command = "avntsd " + String.join(" ", args);
            Analyzer.Result analysis = Analyzer.analyze(git.irFiles(), rules, command);
            List<Diagnostic> allDiagnostics = new ArrayList<>(git.diagnostics());
            allDiagnostics.addAll(analysis.diagnostics());
            boolean diagnosticErrors = allDiagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
            boolean diagnosticWarnings = allDiagnostics.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING);
            String rendered;
            if (format.equals("sarif")) {
                rendered = SarifReport.fromFindings(analysis.findings(), allDiagnostics, command) + "\n";
            } else if (format.equals("json")) {
                @SuppressWarnings("unchecked") Map<String,Object> report = (Map<String,Object>) Json.parse(Report.json(analysis, command, git.diagnostics()));
                report.put("gitScan", git.report());
                rendered = Json.write(report, true) + "\n";
            } else {
                StringBuilder text = new StringBuilder();
                text.append("Git intake: ").append(git.report().get("cloneMode")).append("; revision=").append(git.report().get("revision")).append('\n');
                text.append("Sources: ").append(git.report().get("sourceFilesSelected")).append('/').append(git.report().get("sourceCandidates"))
                        .append(" selected; headers materialized=").append(git.report().get("headersMaterialized")).append('\n');
                text.append("IR modules: ").append(git.irFiles().size()).append("; analysis state=").append(git.report().get("analysisState"))
                        .append("; worktree retained=").append(git.retained()).append('\n');
                if (git.retained()) text.append("Worktree: ").append(git.worktree()).append('\n');
                for (Diagnostic d : git.diagnostics()) text.append(d.format()).append('\n');
                text.append(Report.text(analysis, command));
                rendered = text.toString();
            }
            ReportWriter.write(rendered, o.flags.get("--output"), out, err);
            Map<Finding.Status,Integer> counts = Report.summary(analysis.findings());
            if (diagnosticErrors) return 3;
            if (counts.get(Finding.Status.VIOLATION) > 0) return 1;
            boolean incompleteIntake = !"ANALYZED".equals(git.report().get("analysisState"));
            if (o.flags.containsKey("--strict") && (diagnosticWarnings || incompleteIntake
                    || counts.get(Finding.Status.POTENTIAL) > 0 || counts.get(Finding.Status.INCONCLUSIVE) > 0)) return 1;
            return 0;
        } finally { git.cleanup(); }
    }

    private static List<String> splitRepeated(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.asList(raw.split(String.valueOf((char)31), -1));
    }
}
