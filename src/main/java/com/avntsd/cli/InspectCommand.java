package com.avntsd.cli;

import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Engine;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Prints or serializes normalized functions, typed operations, blocks and terminators. */
final class InspectCommand implements Command {
    @Override public String name() { return "inspect"; }

    @Override
    public String help() {
        return "avntsd inspect <project|IR> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]\nPrint or serialize normalized functions, typed operations, blocks, terminators and source locations.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out(), context.err());
    }


    private static int run(List<String> rest, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--clang", "--clang-arg", "--compile-commands", "--format", "--output"), Set.of());
        if (o.pos.size() != 1) throw new UsageException("inspect expects exactly one <project|IR file> path");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("inspect --format must be text or json");
        Path project = Path.of(o.pos.get(0));
        if (!Files.exists(project)) throw new UsageException("project path does not exist: " + project);
        List<Path> irs = ProjectInputs.findAuthoredIr(project);
        List<Diagnostic> frontend = new ArrayList<>(), diagnostics = new ArrayList<>();
        if (irs.isEmpty() && Files.isDirectory(project)) {
            FrontendResult fr = FrontendRegistry.source().generate(new FrontendRequest(project, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o)));
            frontend.addAll(fr.diagnostics()); irs = fr.irFiles();
        }
        if (irs.isEmpty()) {
            String report;
            if (format.equals("json")) {
                Map<String,Object> root = new LinkedHashMap<>();
                root.put("schema", "avntsd-ir-inspect/1"); root.put("tool", "avntSD"); root.put("version", Engine.VERSION);
                root.put("status", "NO_ANALYZABLE_IR"); root.put("modules", List.of());
                root.put("frontendDiagnostics", frontend.stream().map(Diagnostic::toMap).toList());
                root.put("diagnostics", frontend.stream().map(Diagnostic::toMap).toList());
                root.put("coverageStatus", "NO_ANALYZABLE_IR");
                report = Json.write(root, true) + "\n";
            } else {
                StringBuilder text = new StringBuilder("avntSD inspect: NO_ANALYZABLE_IR\n");
                for (Diagnostic diagnostic : frontend) text.append(diagnostic.format()).append('\n');
                report = text.toString();
            }
            ReportWriter.write(report, o.flags.get("--output"), out, err);
            return 3;
        }
        List<Map<String,Object>> modules = new ArrayList<>();
        List<Ir.Module> projectModules = new ArrayList<>();
        StringBuilder textReport = new StringBuilder(); boolean bad = false;
        for (Diagnostic d : frontend) textReport.append(d.format()).append('\n');
        for (Path path : irs) {
            IrLoader.Result loaded = IrLoader.load(path); diagnostics.addAll(loaded.diagnostics());
            if (loaded.module() == null) { bad = true; continue; }
            Ir.Module module = loaded.module();
            Map<String,Object> moduleJson = new LinkedHashMap<>();
            moduleJson.put("name", module.name()); moduleJson.put("source", module.sourceFile());
            moduleJson.put("ir", path.toString()); moduleJson.put("sha256", module.sha256());
            List<Map<String,Object>> functions = new ArrayList<>();
            textReport.append("module ").append(module.name()).append("  source: ").append(module.sourceFile())
                    .append("  ir: ").append(path).append("  sha256: ").append(module.sha256().substring(0, 12)).append('\n');
            for (Ir.Function function : module.functions()) {
                Map<String,Object> functionJson = new LinkedHashMap<>();
                functionJson.put("name", function.name()); functionJson.put("parameters", function.params());
                functionJson.put("entry", function.entry()); functionJson.put("sourceLocation", Map.of("line", function.loc().line(), "column", function.loc().col()));
                functionJson.put("returnType", JsonViews.typeJson(function.returnType()));
                Map<String,Object> types = new TreeMap<>(); function.variableTypes().forEach((name, type) -> types.put(name, JsonViews.typeJson(type)));
                functionJson.put("types", types); functionJson.put("blocks", function.blocks().values().stream().map(block -> {
                    Map<String,Object> blockJson = new LinkedHashMap<>(); blockJson.put("id", block.id());
                    blockJson.put("statements", block.stmts().stream().map(JsonViews::statementJson).toList());
                    blockJson.put("terminator", JsonViews.terminatorJson(block.term())); return blockJson;
                }).toList());
                functions.add(functionJson);
                textReport.append("  function ").append(function.name()).append("(").append(String.join(", ", function.params())).append(")  line ").append(function.loc().line())
                    .append("  blocks: ").append(function.blocks().size()).append("  entry: ").append(function.entry()).append('\n');
                for (Ir.Block block : function.blocks().values()) textReport.append("    ").append(block.id()).append(": ").append(block.stmts().size()).append(" stmt(s)  -> ").append(function.successors(block.id()))
                    .append(block.term() instanceof Ir.Return ? " [return]" : "").append("  @L").append(block.term().loc().line()).append('\n');
            }
            moduleJson.put("functions", functions); modules.add(moduleJson);
        }
        String report;
        if (format.equals("json")) {
            Map<String,Object> root = new LinkedHashMap<>(); root.put("schema", "avntsd-ir-inspect/1");
            root.put("tool", "avntSD"); root.put("version", Engine.VERSION); root.put("modules", modules);
            List<Diagnostic> allInspectDiagnostics = new ArrayList<>(frontend); allInspectDiagnostics.addAll(diagnostics);
            root.put("frontendDiagnostics", frontend.stream().map(Diagnostic::toMap).toList());
            root.put("diagnostics", allInspectDiagnostics.stream().map(Diagnostic::toMap).toList());
            root.put("coverageStatus", frontend.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR) ? "PARTIAL_WITH_ERRORS"
                    : frontend.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING) ? "PARTIAL_WITH_WARNINGS" : "ANALYZED");
            report = Json.write(root, true) + "\n";
        } else report = textReport.toString();
        ReportWriter.write(report, o.flags.get("--output"), out, err);
        boolean frontendErrors = frontend.stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR);
        return bad || frontendErrors ? 3 : 0;
    }
}
