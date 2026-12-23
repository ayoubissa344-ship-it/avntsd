package com.avntsd.cli;

import com.avntsd.analysis.DataFlow;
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
import java.util.TreeSet;

/** Reports reaching definitions, use-def links and constant propagation. */
final class DataflowCommand implements Command {
    @Override public String name() { return "dataflow"; }

    @Override
    public String help() {
        return "avntsd dataflow <project|IR> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]\nDisplay or serialize reaching definitions, use-def links and constant propagation.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out(), context.err());
    }


    private static int run(List<String> rest, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--clang", "--clang-arg", "--compile-commands", "--format", "--output"), Set.of());
        if (o.pos.size() != 1) throw new UsageException("dataflow expects exactly one <project|IR file>");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("dataflow --format must be text or json");
        Path project = Path.of(o.pos.get(0));
        if (!Files.exists(project)) throw new UsageException("project path does not exist: " + project);
        List<Path> irs = ProjectInputs.findAuthoredIr(project);
        List<Diagnostic> frontend = new ArrayList<>(), diagnostics = new ArrayList<>();
        if (irs.isEmpty() && Files.isDirectory(project)) {
            FrontendResult fr = FrontendRegistry.source().generate(new FrontendRequest(project, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o)));
            frontend.addAll(fr.diagnostics()); irs = fr.irFiles();
        }
        if (irs.isEmpty()) throw new UsageException("no usable IR/C++ functions found under " + project);
        List<Map<String,Object>> modules = new ArrayList<>();
        StringBuilder textReport = new StringBuilder();
        int count = 0; boolean bad = false;
        for (Diagnostic d : frontend) textReport.append(d.format()).append('\n');
        for (Path path : irs) {
            IrLoader.Result loaded = IrLoader.load(path);
            diagnostics.addAll(loaded.diagnostics());
            if (loaded.module() == null) { bad = true; continue; }
            Ir.Module module = loaded.module();
            Map<String,Object> moduleJson = new LinkedHashMap<>();
            moduleJson.put("module", module.name()); moduleJson.put("source", module.sourceFile());
            moduleJson.put("ir", path.toString()); moduleJson.put("irSha256", module.sha256());
            List<Map<String,Object>> functions = new ArrayList<>();
            textReport.append("MODULE ").append(module.name()).append("  ").append(path).append('\n');
            for (Ir.Function function : module.functions()) {
                DataFlow.Result result = DataFlow.analyze(function); count++;
                Map<String,Object> functionJson = new LinkedHashMap<>();
                functionJson.put("name", result.function()); functionJson.put("iterations", result.iterations());
                functionJson.put("converged", result.converged());
                functionJson.put("definitions", result.definitions().stream().map(d -> {
                    Map<String,Object> item = new LinkedHashMap<>(); item.put("id", d.id()); item.put("variable", d.variable());
                    item.put("expression", d.expression()); item.put("line", d.line()); item.put("parameter", d.parameter()); return item;
                }).toList());
                List<Map<String,Object>> blocks = new ArrayList<>();
                textReport.append("  FUNCTION ").append(result.function()).append("  iterations=").append(result.iterations()).append("  converged=").append(result.converged()).append('\n');
                textReport.append("    DEFINITIONS:\n");
                for (DataFlow.Definition d : result.definitions()) textReport.append("      ").append(d.id()).append("  ").append(d.variable()).append(" := ").append(d.expression()).append(" @L").append(d.line()).append('\n');
                for (var entry : result.blocks().entrySet()) {
                    DataFlow.Facts facts = entry.getValue();
                    Map<String,Object> block = new LinkedHashMap<>(); block.put("id", entry.getKey());
                    block.put("reachingIn", new TreeSet<>(facts.reachingIn())); block.put("reachingOut", new TreeSet<>(facts.reachingOut()));
                    block.put("constantsIn", facts.constantsIn()); block.put("constantsOut", facts.constantsOut());
                    Map<String,Object> useDef = new TreeMap<>(); facts.useDef().forEach((key, value) -> useDef.put(key, new TreeSet<>(value)));
                    block.put("useDef", useDef); blocks.add(block);
                    textReport.append("    BLOCK ").append(entry.getKey()).append('\n');
                    textReport.append("      RD IN  ").append(facts.reachingIn()).append('\n');
                    textReport.append("      RD OUT ").append(facts.reachingOut()).append('\n');
                    textReport.append("      CONST IN  ").append(facts.constantsIn()).append('\n');
                    textReport.append("      CONST OUT ").append(facts.constantsOut()).append('\n');
                    textReport.append("      USE-DEF ").append(facts.useDef()).append('\n');
                }
                functionJson.put("blocks", blocks); functions.add(functionJson);
            }
            moduleJson.put("functions", functions); modules.add(moduleJson);
        }
        String report;
        if (format.equals("json")) {
            Map<String,Object> root = new LinkedHashMap<>(); root.put("schema", "avntsd-dataflow/1");
            root.put("tool", "avntSD"); root.put("version", Engine.VERSION); root.put("modules", modules);
            root.put("frontendDiagnostics", frontend.stream().map(Diagnostic::toMap).toList());
            root.put("diagnostics", diagnostics.stream().map(Diagnostic::toMap).toList());
            report = Json.write(root, true) + "\n";
        } else report = textReport.toString();
        ReportWriter.write(report, o.flags.get("--output"), out, err);
        return bad ? 3 : 0;
    }
}
