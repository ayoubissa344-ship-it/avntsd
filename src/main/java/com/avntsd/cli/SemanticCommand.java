package com.avntsd.cli;

import com.avntsd.analysis.LoopInvariantInference;
import com.avntsd.diag.Diagnostic;
import com.avntsd.engine.Engine;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.Ir;
import com.avntsd.ir.IrLoader;
import com.avntsd.json.Json;
import com.avntsd.semantic.SemanticCore;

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

/** Reports Clang-derived types, points-to sets, alias relations and memory operations. */
final class SemanticCommand implements Command {
    @Override public String name() { return "semantic"; }

    @Override
    public String help() {
        return """
                avntsd semantic <project|IR> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]
                Display Clang-derived types, points-to sets, alias relations, memory-operation counts,
                cyclic CFG blocks and known semantic limitations.
                """;
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out(), context.err());
    }


    private static int run(List<String> rest, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--format", "--output", "--clang", "--clang-arg", "--compile-commands"), Set.of());
        if (o.pos.size() != 1) throw new UsageException("semantic expects exactly one <project|IR file>");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("semantic --format must be text or json");
        Path project = Path.of(o.pos.getFirst());
        if (!Files.exists(project)) throw new UsageException("path does not exist: " + project);
        List<Path> irs = ProjectInputs.findAuthoredIr(project);
        List<Diagnostic> frontend = new ArrayList<>();
        if (irs.isEmpty() && Files.isDirectory(project)) {
            FrontendResult generated = FrontendRegistry.source().generate(new FrontendRequest(project, o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o)));
            frontend.addAll(generated.diagnostics()); irs = generated.irFiles();
        }
        if (irs.isEmpty()) {
            frontend.forEach(d -> err.println(d.format()));
            throw new UsageException("no usable C++ or IR functions found");
        }
        List<Map<String,Object>> modules = new ArrayList<>();
        StringBuilder textReport = new StringBuilder();
        textReport.append("avntSD semantic model  ").append(Engine.VERSION).append("\n");
        textReport.append("Target profile: ").append(SemanticCore.TARGET_PROFILE).append("\n");
        textReport.append("Heap domain: AbstractHeap-backed local objects, member paths, constant/wildcard array indices, path-local allocation instances, and lifetime checks; unsupported pointer escape and object effects remain inconclusive\n");
        for (Diagnostic diagnostic : frontend) textReport.append(diagnostic.format()).append('\n');
        for (Path ir : irs) {
            IrLoader.Result loaded = IrLoader.load(ir);
            for (Diagnostic diagnostic : loaded.diagnostics()) err.println(diagnostic.format());
            if (loaded.module() == null) return 3;
            Ir.Module module = loaded.module();
            Map<String,Object> moduleJson = new LinkedHashMap<>();
            moduleJson.put("module", module.name()); moduleJson.put("source", module.sourceFile());
            moduleJson.put("ir", ir.toString());
            List<Map<String,Object>> functions = new ArrayList<>();
            textReport.append("\nMODULE ").append(module.name()).append("  ").append(module.sourceFile()).append('\n');
            for (Ir.Function function : module.functions()) {
                SemanticCore.FunctionModel model = SemanticCore.analyze(function);
                Map<String,Object> fn = new LinkedHashMap<>();
                fn.put("name", function.name()); fn.put("parameters", function.params()); fn.put("entry", function.entry());
                fn.put("sourceLocation", Map.of("line", function.loc().line(), "column", function.loc().col()));
                fn.put("blocks", function.blocks().size()); fn.put("returnType", JsonViews.typeJson(model.returnType()));
                Map<String,Object> typeMap = new TreeMap<>(); model.types().forEach((name, type) -> typeMap.put(name, JsonViews.typeJson(type)));
                fn.put("types", typeMap);
                fn.put("pointsTo", model.pointsTo());
                fn.put("aliases", model.aliases().stream().map(alias -> Map.of("left", alias.left(), "right", alias.right(), "relation", alias.relation())).toList());
                fn.put("cyclicBlocks", model.cyclicBlocks());
                List<Map<String,Object>> invariantCandidates = LoopInvariantInference.infer(function).stream().map(candidate -> {
                    Map<String,Object> item = new LinkedHashMap<>();
                    item.put("headerBlock", candidate.headerBlock());
                    item.put("inductionVariable", candidate.inductionVariable());
                    item.put("initialization", candidate.initialization());
                    item.put("bound", candidate.bound());
                    item.put("candidate", candidate.invariant());
                    item.put("updateBlock", candidate.updateBlock());
                    item.put("assumptions", candidate.assumptions());
                    item.put("status", "CANDIDATE_NOT_PROVED");
                    item.put("rationale", candidate.rationale());
                    return item;
                }).toList();
                fn.put("loopInvariantCandidates", invariantCandidates);
                fn.put("memory", Map.ofEntries(Map.entry("addressOf", model.addressOperations()), Map.entry("pointerCopies", model.pointerCopies()),
                        Map.entry("loads", model.loads()), Map.entry("stores", model.stores()), Map.entry("objectAddresses", model.objectAddresses()),
                        Map.entry("memberPaths", model.memberPaths()), Map.entry("arrayPaths", model.arrayPaths()), Map.entry("allocations", model.allocations()),
                        Map.entry("deallocations", model.deallocations()), Map.entry("heapLoads", model.heapLoads()), Map.entry("heapStores", model.heapStores())));
                fn.put("limitations", model.limitations()); functions.add(fn);
                textReport.append("  FUNCTION ").append(function.name()).append("  blocks=").append(function.blocks().size()).append('\n');
                textReport.append("    RETURN TYPE: ").append(model.returnType().spelling()).append(" [").append(model.returnType().kind()).append("]\n");
                textReport.append("    TYPES\n");
                if (model.types().isEmpty()) textReport.append("      [no Clang type metadata; legacy IR defaults to unknown]\n");
                model.types().forEach((name, type) -> textReport.append("      ").append(name).append(" : ").append(type.spelling())
                        .append(" [").append(type.kind()).append(type.isInteger() ? ", "+type.bits()+"-bit, "+(type.signed()?"signed":"unsigned") : "").append("]\n"));
                textReport.append("    POINTS-TO\n");
                model.pointsTo().forEach((pointer, targets) -> textReport.append("      ").append(pointer).append(" -> ").append(targets).append('\n'));
                textReport.append("    ALIAS\n");
                for (SemanticCore.AliasFact alias : model.aliases()) textReport.append("      ").append(alias.left()).append(" / ").append(alias.right()).append(" : ").append(alias.relation()).append('\n');
                textReport.append("    CFG CYCLES ").append(model.cyclicBlocks()).append('\n');
                for (Map<String,Object> candidate : invariantCandidates)
                    textReport.append("    LOOP INVARIANT CANDIDATE [NOT PROVED]: ").append(candidate.get("candidate"))
                            .append("  header=").append(candidate.get("headerBlock")).append('\n');
                textReport.append("    MEMORY address=").append(model.addressOperations()).append(" object=").append(model.objectAddresses())
                        .append(" field=").append(model.memberPaths()).append(" index=").append(model.arrayPaths())
                        .append(" alloc=").append(model.allocations()).append(" free=").append(model.deallocations())
                        .append(" load=").append(model.loads()+model.heapLoads()).append(" store=").append(model.stores()+model.heapStores()).append('\n');
                for (String limitation : model.limitations()) textReport.append("    LIMITATION: ").append(limitation).append('\n');
            }
            moduleJson.put("functions", functions); modules.add(moduleJson);
        }
        String report;
        if (format.equals("json")) {
            Map<String,Object> root = new LinkedHashMap<>(); root.put("schema", "avntsd-semantic/3");
            root.put("tool", "avntSD"); root.put("version", Engine.VERSION); root.put("targetProfile", SemanticCore.TARGET_PROFILE);
            root.put("heapDomain", Map.ofEntries(
                    Map.entry("id", "avntsd-heap/1"),
                    Map.entry("locationModel", "object identity plus field/index path"),
                    Map.entry("selectors", List.of("field", "union-field", "constant-index", "wildcard-index")),
                    Map.entry("aliasSemantics", "MUST_ALIAS|NO_ALIAS|MAY_ALIAS"),
                    Map.entry("join", "finite-set union with top for missing or unknown facts"),
                    Map.entry("updates", Map.of("singletonTarget", "strong", "multipleTargets", "weak", "unknownTarget", "weak-global")),
                    Map.entry("widening", "finite-set cardinality threshold"),
                    Map.entry("sourceExtraction", "clang-local-object-member-array-trivial-allocation"),
                    Map.entry("fieldArrayAllocationExtraction", "integrated-partial"),
                    Map.entry("lifetimeTracking", "freed-alias-and-derived-subobject-checks"),
                    Map.entry("deallocationValidity", "known-dynamic-root-only; stack-subobject-summary-and-unknown-targets-inconclusive"),
                    Map.entry("arrayBounds", "constant-local-array-indices-checked; pointer-and-symbolic-indices-inconclusive"),
                    Map.entry("unionSemantics", "overlap-tracked; active-member-accesses-inconclusive"),
                    Map.entry("allocationIdentity", "path-local-instance-on-acyclic-exploration; summary-sites-remain-weak"),
                    Map.entry("loopInvariantInference", "monotone-unit-step-structural-candidates-only")));
            root.put("modules", modules); root.put("diagnostics", frontend.stream().map(Diagnostic::toMap).toList());
            report = Json.write(root, true) + "\n";
        } else report = textReport.toString();
        ReportWriter.write(report, o.flags.get("--output"), out, err);
        return 0;
    }
}
