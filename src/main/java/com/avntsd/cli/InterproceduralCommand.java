package com.avntsd.cli;

import com.avntsd.analysis.InterproceduralAnalysis;
import com.avntsd.analysis.InterproceduralMemoryEffects;
import com.avntsd.analysis.ProjectCallGraph;
import com.avntsd.analysis.ProjectFunctionIndex;
import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Engine;
import com.avntsd.expr.Expr;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.Ir;
import com.avntsd.ir.IrLoader;
import com.avntsd.json.Json;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Reports the call graph, recursive components and supported scalar summaries. */
final class InterproceduralCommand implements Command {
    @Override public String name() { return "interprocedural"; }

    @Override
    public String help() {
        return "avntsd interprocedural <project|IR> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]\nDisplay or serialize call graph, recursive components and supported scalar summaries.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out(), context.err());
    }


    private static int run(List<String> rest, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--clang", "--clang-arg", "--compile-commands", "--format", "--output"), Set.of());
        if (o.pos.size() != 1) throw new UsageException("interprocedural expects exactly one <project|module.avir.json>");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("interprocedural --format must be text or json");
        Path project = Path.of(o.pos.get(0));
        if (!Files.exists(project)) throw new UsageException("path does not exist: " + project);
        List<Path> irs = ProjectInputs.findAuthoredIr(project);
        List<Diagnostic> frontend = new ArrayList<>(), diagnostics = new ArrayList<>();
        if (irs.isEmpty() && Files.isDirectory(project)) {
            FrontendResult fr = FrontendRegistry.source().generate(new FrontendRequest(project, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o)));
            frontend.addAll(fr.diagnostics()); irs = fr.irFiles();
        }
        if (irs.isEmpty()) throw new UsageException("no usable IR/C++ functions found under " + project);
        List<Map<String,Object>> modules = new ArrayList<>();
        List<Ir.Module> projectModules = new ArrayList<>();
        StringBuilder textReport = new StringBuilder(); boolean bad = false;
        for (Diagnostic d : frontend) textReport.append(d.format()).append('\n');
        for (Path path : irs) {
            IrLoader.Result loaded = IrLoader.load(path); diagnostics.addAll(loaded.diagnostics());
            if (loaded.module() == null) { bad = true; continue; }
            Ir.Module module = loaded.module(); projectModules.add(module); InterproceduralAnalysis.Result result = InterproceduralAnalysis.analyze(module);
            InterproceduralMemoryEffects.Result memoryEffects = InterproceduralMemoryEffects.analyze(module);
            Map<String,Object> moduleJson = new LinkedHashMap<>(); moduleJson.put("name", module.name());
            moduleJson.put("source", module.sourceFile()); moduleJson.put("ir", path.toString()); moduleJson.put("irSha256", module.sha256());
            Map<String,Object> functions = new TreeMap<>();
            textReport.append("MODULE ").append(module.name()).append("  ").append(path).append('\n');
            for (Ir.Function functionRecord : module.functions().stream().sorted(Comparator.comparing(Ir.Function::symbol)).toList()) {
                String function = functionRecord.symbol();
                Set<String> calls = result.callGraph().edges().getOrDefault(function, Set.of());
                Set<String> unresolved = result.callGraph().unresolved().getOrDefault(function, Set.of());
                Set<String> ambiguous = result.callGraph().ambiguous().getOrDefault(function, Set.of());
                InterproceduralAnalysis.Summary summary = result.summaries().get(function);
                InterproceduralMemoryEffects.Summary memorySummary = memoryEffects.summaries().get(function);
                Map<String,Object> item = new LinkedHashMap<>(); item.put("name", functionRecord.name()); item.put("symbol", function);
                item.put("calls", new TreeSet<>(calls)); item.put("unresolved", new TreeSet<>(unresolved)); item.put("ambiguous", new TreeSet<>(ambiguous));
                Map<String,Object> summaryJson = new LinkedHashMap<>(); summaryJson.put("status", summary.complete() ? "AVAILABLE" : "INCONCLUSIVE");
                summaryJson.put("parameters", summary.parameters()); summaryJson.put("returnExpression", summary.complete() ? Expr.show(summary.returnExpression()) : null);
                summaryJson.put("reason", summary.reason()); item.put("summary", summaryJson);
                Map<String,Object> memoryJson = new LinkedHashMap<>();
                memoryJson.put("status", memorySummary.complete() ? "COMPLETE_MAY_EFFECTS" : "PARTIAL_MAY_EFFECTS");
                memoryJson.put("effects", memorySummary.effects().stream().map(InterproceduralMemoryEffects.Effect::display).toList());
                memoryJson.put("reason", memorySummary.reason()); item.put("memoryEffects", memoryJson);
                functions.put(function, item);
                textReport.append("  ").append(functionRecord.name()).append(" [").append(function).append("] moduleLocalCalls=").append(calls).append(" moduleLocalUnresolved=").append(unresolved).append(" moduleLocalAmbiguous=").append(ambiguous).append('\n');
                textReport.append("    SUMMARY ").append(summary.complete() ? "AVAILABLE return=" + Expr.show(summary.returnExpression()) : "INCONCLUSIVE reason=" + summary.reason()).append('\n');
                textReport.append("    MEMORY EFFECTS ").append(memorySummary.complete() ? "COMPLETE_MAY_EFFECTS " : "PARTIAL_MAY_EFFECTS ")
                        .append(memorySummary.effects().stream().map(InterproceduralMemoryEffects.Effect::display).toList())
                        .append(memorySummary.reason().isBlank() ? "" : " reason=" + memorySummary.reason()).append('\n');
            }
            List<List<String>> recursive = result.callGraph().recursiveComponents().stream().map(c -> new TreeSet<>(c).stream().toList()).toList();
            moduleJson.put("functions", functions); moduleJson.put("recursiveComponents", recursive); modules.add(moduleJson);
            for (List<String> component : recursive) textReport.append("  RECURSIVE SCC ").append(component).append('\n');
            long available = result.summaries().values().stream().filter(InterproceduralAnalysis.Summary::complete).count();
            textReport.append("  summaries=").append(available).append("/").append(result.summaries().size()).append('\n');
        }
        InterproceduralAnalysis.ProjectResult projectScalarSummaries = InterproceduralAnalysis.analyzeProject(projectModules);
        InterproceduralMemoryEffects.Result projectMemorySummaries = InterproceduralMemoryEffects.analyzeProject(projectModules);
        // Replace module-local summary rows with project-indexed summaries so a
        // uniquely resolved cross-TU callee can contribute without name guessing.
        for (Map<String,Object> moduleJson : modules) {
            String source = Objects.toString(moduleJson.get("source"), "");
            Object rawFunctions = moduleJson.get("functions");
            if (!(rawFunctions instanceof Map<?,?> rawMap)) continue;
            @SuppressWarnings("unchecked") Map<String,Object> functionRows = (Map<String,Object>) rawMap;
            for (Ir.Module module : projectModules) {
                if (!module.sourceFile().equals(source)) continue;
                for (Ir.Function function : module.functions()) {
                    String key = ProjectFunctionIndex.identity(module, function);
                    InterproceduralAnalysis.Summary scalar = projectScalarSummaries.summaries().get(key);
                    InterproceduralMemoryEffects.Summary memory = projectMemorySummaries.summaries().get(key);
                    Object rawRow = functionRows.get(function.symbol());
                    if (!(rawRow instanceof Map<?,?> rowRaw)) continue;
                    @SuppressWarnings("unchecked") Map<String,Object> row = (Map<String,Object>) rowRaw;
                    if (scalar != null) {
                        Map<String,Object> summaryJson = new LinkedHashMap<>();
                        summaryJson.put("status", scalar.complete() ? "AVAILABLE" : "INCONCLUSIVE");
                        summaryJson.put("scope", "PROJECT"); summaryJson.put("projectFunctionId", key);
                        summaryJson.put("symbol", scalar.symbol()); summaryJson.put("parameters", scalar.parameters());
                        summaryJson.put("returnExpression", scalar.complete() ? Expr.show(scalar.returnExpression()) : null);
                        summaryJson.put("reason", scalar.reason()); row.put("summary", summaryJson);
                    }
                    if (memory != null) {
                        Map<String,Object> memoryJson = new LinkedHashMap<>();
                        memoryJson.put("status", memory.complete() ? "COMPLETE_MAY_EFFECTS" : "PARTIAL_MAY_EFFECTS");
                        memoryJson.put("scope", "PROJECT"); memoryJson.put("projectFunctionId", key);
                        memoryJson.put("effects", memory.effects().stream().map(InterproceduralMemoryEffects.Effect::display).toList());
                        memoryJson.put("reason", memory.reason()); row.put("memoryEffects", memoryJson);
                    }
                }
            }
        }
        ProjectCallGraph.Result projectGraph = ProjectCallGraph.analyze(projectModules);
        // Make each per-function row expose project-resolved calls, while retaining
        // the module-only view explicitly for consumers comparing scope boundaries.
        for (Ir.Module module : projectModules) {
            Object rawModule = modules.stream().filter(m -> module.sourceFile().equals(m.get("source"))).findFirst().orElse(null);
            if (!(rawModule instanceof Map<?,?> moduleMap)) continue;
            Object rawFunctions = moduleMap.get("functions");
            if (!(rawFunctions instanceof Map<?,?> rawRows)) continue;
            @SuppressWarnings("unchecked") Map<String,Object> rows = (Map<String,Object>) rawRows;
            for (Ir.Function function : module.functions()) {
                String id = ProjectFunctionIndex.identity(module, function);
                Object rawRow = rows.get(function.symbol());
                if (!(rawRow instanceof Map<?,?> rowMap)) continue;
                @SuppressWarnings("unchecked") Map<String,Object> row = (Map<String,Object>) rowMap;
                row.put("moduleLocalCalls", row.get("calls"));
                row.put("moduleLocalUnresolved", row.get("unresolved"));
                row.put("moduleLocalAmbiguous", row.get("ambiguous"));
                row.put("calls", new TreeSet<>(projectGraph.edges().getOrDefault(id, Set.of())));
                row.put("unresolved", new TreeSet<>(projectGraph.unresolved().getOrDefault(id, Set.of())));
                row.put("ambiguous", new TreeSet<>(projectGraph.ambiguous().getOrDefault(id, Set.of())));
            }
        }
        Map<String,Object> projectGraphJson = new LinkedHashMap<>();
        Map<String,Object> projectEdges = new TreeMap<>(), projectUnresolved = new TreeMap<>(), projectAmbiguous = new TreeMap<>();
        projectGraph.edges().forEach((k,v) -> projectEdges.put(k, new TreeSet<>(v)));
        projectGraph.unresolved().forEach((k,v) -> projectUnresolved.put(k, new TreeSet<>(v)));
        projectGraph.ambiguous().forEach((k,v) -> projectAmbiguous.put(k, new TreeSet<>(v)));
        projectGraphJson.put("translationUnits", projectGraph.translationUnits());
        projectGraphJson.put("edges", projectEdges); projectGraphJson.put("unresolved", projectUnresolved);
        projectGraphJson.put("ambiguous", projectAmbiguous); projectGraphJson.put("definitions", projectGraph.definitions());
        projectGraphJson.put("recursiveComponents", projectGraph.recursiveComponents().stream().map(c -> new TreeSet<>(c)).toList());
        projectGraphJson.put("scalarSummaryCount", projectScalarSummaries.summaries().size());
        projectGraphJson.put("completeScalarSummaryCount", projectScalarSummaries.summaries().values().stream().filter(InterproceduralAnalysis.Summary::complete).count());
        projectGraphJson.put("memorySummaryCount", projectMemorySummaries.summaries().size());
        projectGraphJson.put("completeMemorySummaryCount", projectMemorySummaries.summaries().values().stream().filter(InterproceduralMemoryEffects.Summary::complete).count());
        textReport.append("\nPROJECT-WIDE CALL GRAPH AND SUMMARY ANALYSIS (direct canonical-symbol resolution; unique-name fallback only for legacy IR)\n");
        textReport.append("  scalarSummaries=").append(projectScalarSummaries.summaries().values().stream().filter(InterproceduralAnalysis.Summary::complete).count())
                .append("/").append(projectScalarSummaries.summaries().size()).append(" complete\n");
        textReport.append("  memorySummaries=").append(projectMemorySummaries.summaries().values().stream().filter(InterproceduralMemoryEffects.Summary::complete).count())
                .append("/").append(projectMemorySummaries.summaries().size()).append(" complete\n");
        textReport.append("  translationUnits=").append(projectGraph.translationUnits()).append(" functions=").append(projectGraph.edges().size()).append('\n');
        for (String caller : new TreeSet<>(projectGraph.edges().keySet())) {
            textReport.append("  ").append(caller).append(" calls=").append(projectGraph.edges().get(caller))
                    .append(" unresolved=").append(projectGraph.unresolved().get(caller))
                    .append(" ambiguous=").append(projectGraph.ambiguous().get(caller)).append('\n');
        }
        String report;
        if (format.equals("json")) {
            Map<String,Object> root = new LinkedHashMap<>(); root.put("schema", "avntsd-interprocedural/6");
            root.put("tool", "avntSD"); root.put("version", Engine.VERSION); root.put("modules", modules);
            root.put("projectCallGraph", projectGraphJson);
            root.put("frontendDiagnostics", frontend.stream().map(Diagnostic::toMap).toList());
            root.put("diagnostics", diagnostics.stream().map(Diagnostic::toMap).toList());
            report = Json.write(root, true) + "\n";
        } else report = textReport.toString();
        ReportWriter.write(report, o.flags.get("--output"), out, err);
        return bad ? 3 : 0;
    }
}
