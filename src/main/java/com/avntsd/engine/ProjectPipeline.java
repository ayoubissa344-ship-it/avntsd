package com.avntsd.engine;

import com.avntsd.json.Json;
import com.avntsd.util.Hashing;
import com.avntsd.registry.ProjectCatalog;
import com.avntsd.ir.FrontendRegistry;
import com.avntsd.ir.FrontendRequest;
import com.avntsd.ir.FrontendResult;
import com.avntsd.ir.IrLoader;
import com.avntsd.analysis.CrossTuIdentity;
import com.avntsd.analysis.ProjectMemorySsa;
import com.avntsd.ir.Ir;
import com.avntsd.diag.Diagnostic;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Builds a manifest-driven, evidence-linked project plan and optionally executes the supported frontend/analyzer path. */
public final class ProjectPipeline {
    private ProjectPipeline() {}

    public static Map<String,Object> plan(Path repositoryRoot, Path projectRoot) throws IOException {
        Path repo = repositoryRoot.toRealPath();
        Path project = projectRoot.toRealPath();
        Map<String,Object> catalog = ProjectCatalog.load(repo);
        Map<String,Object> integrity = map(catalog.get("integrity"));
        if (!"VALID".equals(integrity.get("status")))
            throw new IOException("project catalog integrity is not VALID; refusing to schedule against an invalid registry");

        Map<String,Object> registry = readObject(repo.resolve("contracts/registry.json"));
        List<?> contracts = list(registry.get("contracts"));
        Map<String,Set<String>> graph = new TreeMap<>();
        Map<String,List<String>> moduleContracts = new TreeMap<>();
        for (Object raw : contracts) {
            Map<String,Object> c = map(raw);
            String owner = str(c.get("owner"));
            if (owner.isBlank()) continue;
            graph.computeIfAbsent(owner, k -> new TreeSet<>());
            moduleContracts.computeIfAbsent(owner, k -> new ArrayList<>()).add(str(c.get("id")));
            for (Object consumer : list(c.get("consumers"))) {
                String target = str(consumer);
                if (!target.isBlank() && !target.equals(owner)) {
                    graph.computeIfAbsent(target, k -> new TreeSet<>());
                    graph.get(owner).add(target);
                }
            }
        }
        List<String> order = topological(graph);
        List<Map<String,Object>> scheduled = new ArrayList<>();
        int sequence = 0;
        for (String module : order) {
            List<String> ids = moduleContracts.getOrDefault(module, List.of()).stream().sorted().toList();
            scheduled.add(obj("sequence", ++sequence, "component", module, "contracts", ids,
                "state", ids.isEmpty() ? "DECLARED_COMPONENT" : "CONTRACT_LINKED",
                "execution", "NOT_RUN", "reason", "Scheduler orders declared ownership/consumer relationships; analyzer execution remains delegated to existing commands."));
        }

        List<Map<String,Object>> files = new ArrayList<>();
        int sourceCount = 0, supportedC = 0, supportedCpp = 0, other = 0;
        try (Stream<Path> walk = Files.walk(project)) {
            for (Path p : walk.filter(Files::isRegularFile).sorted().toList()) {
                String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.endsWith(".c") || name.endsWith(".cc") || name.endsWith(".cpp") || name.endsWith(".cxx") || name.endsWith(".c++")) {
                    sourceCount++;
                    if (name.endsWith(".c")) supportedC++; else supportedCpp++;
                    files.add(obj("path", project.relativize(p).toString().replace('\\','/'), "kind", "translation-unit-candidate",
                        "sha256", sha256(p), "frontend", name.endsWith(".c") ? "C17" : "C++17", "analysis", "NOT_RUN"));
                } else if (name.endsWith(".avir.json")) {
                    other++;
                    files.add(obj("path", project.relativize(p).toString().replace('\\','/'), "kind", "authored-ir-module",
                        "sha256", sha256(p), "frontend", "AUTHORED_IR", "analysis", "NOT_RUN"));
                }
            }
        }
        Path db = project.resolve("compile_commands.json");
        boolean hasCompileDb = Files.isRegularFile(db);
        int compileDbEntries = -1;
        if (hasCompileDb) {
            Object parsed = Json.parse(Files.readString(db));
            if (!(parsed instanceof List<?> entries)) throw new IOException("compile_commands.json must contain a JSON array");
            compileDbEntries = entries.size();
        }

        List<Map<String,Object>> evidenceNodes = new ArrayList<>();
        List<Map<String,Object>> evidenceEdges = new ArrayList<>();
        for (Map<String,Object> task : scheduled) {
            String id = "component:" + task.get("component");
            evidenceNodes.add(obj("id", id, "type", "component", "status", task.get("state")));
            for (String contract : castStrings(task.get("contracts"))) {
                String cid = "contract:" + contract;
                evidenceNodes.add(obj("id", cid, "type", "contract", "status", "DECLARED"));
                evidenceEdges.add(obj("from", id, "to", cid, "relation", "OWNS_OR_DECLARES"));
            }
        }
        for (Map<String,Object> f : files) {
            String id = "file:" + f.get("path");
            evidenceNodes.add(obj("id", id, "type", f.get("kind"), "sha256", f.get("sha256"), "status", "DISCOVERED_NOT_ANALYZED"));
        }

        Map<String,Object> coverage = obj("sourceFilesDiscovered", sourceCount, "c17Candidates", supportedC,
            "cpp17Candidates", supportedCpp, "authoredIrModules", other,
            "compileCommandsPresent", hasCompileDb, "compileCommandsEntries", compileDbEntries,
            "filesHashed", files.size(), "filesAnalyzed", 0, "findingsProduced", 0,
            "coverageStatus", "DISCOVERY_ONLY", "limitations", List.of(
                "Discovery and hashing do not constitute semantic analysis.",
                "Compile database entries are counted but command normalization and TU-to-file matching remain in the existing frontend.",
                "Unsupported extensions and generated sources are not counted as analyzed."));
        Map<String,Object> cve = map(map(catalog.get("corpora")).get("realWorldCandidates"));
        Map<String,Object> cvePipeline = obj("state", "INTAKE_ONLY", "candidateRecords", cve.get("records"),
            "vulnerableRevisionPins", cve.get("vulnerableRevisionPins"), "fixtures", cve.get("fixtures"),
            "independentReviews", cve.get("independentReviews"), "benchmarkEligible", cve.get("eligibleCases"),
            "admissionPolicy", "No CVE case is promoted without a vulnerable revision pin, licensed/reviewed fixture, reproducible analyzer artifact, and independent review.");
        return obj("schema", "avntsd-project-pipeline/1", "tool", "avntSD", "version", Engine.VERSION,
            "mode", "PLAN_ONLY", "repositoryRoot", repo.toString(), "projectRoot", project.toString(),
            "catalogIntegrity", integrity.get("status"), "scheduler", obj("algorithm", "DETERMINISTIC_TOPOLOGICAL_ORDER",
                "componentCount", scheduled.size(), "contractCount", contracts.size(), "tasks", scheduled),
            "projectModel", obj("schema", "avntsd-unified-project-model/1", "translationUnits", files,
                "compileDatabase", obj("present", hasCompileDb, "entries", compileDbEntries)),
            "evidenceGraph", obj("schema", "avntsd-evidence-graph/1", "nodes", evidenceNodes, "edges", evidenceEdges),
            "crossTuMemorySsa", obj("state", "NOT_RUN_PLAN_ONLY", "scope", "restricted cross-TU pointer-parameter memory SSA",
                "availableFoundation", List.of("project-wide call graph", "canonical symbol summaries", "build-compatibility identity", "pointer-parameter memory-effect summaries"),
                "blockers", List.of("global-memory SSA", "arbitrary pointer alias sets", "source-derived C++ ABI, ODR, virtual dispatch and external interposition semantics"),
                "translationUnits", 0, "eligibleTranslationUnits", 0, "blockedTranslationUnits", 0,
                "compatibleBuildGroups", 0, "buildGroups", List.of(), "summariesComputed", 0, "summaries", List.of(),
                "crossTuResolvedCalls", 0, "crossTuEffectsPropagated", 0, "incompleteSummaries", 0,
                "memoryDefs", 0, "memoryUses", 0, "memoryPhis", 0,
                "scanStateApplied", false, "memorySsaIntegrated", false,
                "memorySsaModel", "NOT_RUN_PLAN_ONLY", "cfgJoinModel", "NOT_RUN_PLAN_ONLY",
                "limitations", List.of("Plan mode does not load IR modules or execute project summaries.")),
            "crossTuMemorySummaries", obj("state", "NOT_RUN_PLAN_ONLY", "scope", "project-wide pointer-parameter may-effect summaries",
                "translationUnits", 0, "eligibleTranslationUnits", 0, "blockedTranslationUnits", 0,
                "compatibleBuildGroups", 0, "buildGroups", List.of(), "summariesComputed", 0, "summaries", List.of(),
                "crossTuResolvedCalls", 0, "crossTuEffectsPropagated", 0, "incompleteSummaries", 0,
                "scanStateApplied", false, "memorySsaIntegrated", false,
                "limitations", List.of("Plan mode does not load IR modules or execute project summaries.")),
            "engineExecution", obj("state", "NOT_INTEGRATED", "existingCommandsRemainAuthoritative", true,
                "note", "The scheduler currently plans component order; it does not yet invoke analyzer transfer functions or merge their findings."),
            "coverage", coverage, "cveEvaluation", cvePipeline);
    }

    /** Executes the shared analyzer and applies bounded, build-compatible cross-TU pointer effects to abstract-heap transfer. */
    public static Map<String,Object> execute(Path repositoryRoot, Path projectRoot, Path rulesRoot,
                                             String clang, List<String> clangArgs, Path compileCommands) throws IOException {
        Map<String,Object> report = new LinkedHashMap<>(plan(repositoryRoot, projectRoot));
        Path project = projectRoot.toRealPath();
        List<Diagnostic> frontendDiagnostics = new ArrayList<>();
        Path generatedIrRoot = project.resolve(".avntsd/ir").toAbsolutePath().normalize();
        List<Path> authoredIrFiles = new ArrayList<>();
        Set<Path> authoredSourcePaths = new HashSet<>();
        for (Path candidate : Analyzer.find(project, ".avir.json")) {
            Path normalized = candidate.toAbsolutePath().normalize();
            if (normalized.startsWith(generatedIrRoot)) continue;
            authoredIrFiles.add(candidate);
            IrLoader.Result authored = IrLoader.load(candidate);
            if (authored.module() != null && !authored.module().sourceFile().isBlank())
                authoredSourcePaths.add(resolveSourcePath(project, authored.module().sourceFile()));
        }
        List<Path> irFiles = new ArrayList<>(authoredIrFiles);
        Path effectiveCompileCommands = compileCommands;
        if (effectiveCompileCommands == null && Files.isRegularFile(project.resolve("compile_commands.json")))
            effectiveCompileCommands = project.resolve("compile_commands.json");
        if (effectiveCompileCommands != null || hasSourceTranslationUnits(project)) {
            FrontendResult frontend = FrontendRegistry.source().generate(new FrontendRequest(project, clang, clangArgs, effectiveCompileCommands));
            frontendDiagnostics.addAll(frontend.diagnostics());
            for (Path generated : frontend.irFiles()) {
                IrLoader.Result generatedModule = IrLoader.load(generated);
                if (generatedModule.module() == null || generatedModule.module().sourceFile().isBlank()
                        || !authoredSourcePaths.contains(resolveSourcePath(project, generatedModule.module().sourceFile())))
                    irFiles.add(generated);
            }
        }
        irFiles = irFiles.stream().map(p -> p.toAbsolutePath().normalize()).distinct().sorted().toList();
        List<Path> ruleFiles = Analyzer.find(rulesRoot, ".rule");
        if (ruleFiles.isEmpty()) throw new IOException("execution requires at least one .rule file; provide --rules <file-or-directory>");
        if (irFiles.isEmpty()) {
            long diagnosticErrors = frontendDiagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).count();
            long diagnosticWarnings = frontendDiagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.WARNING).count();
            List<Map<String,Object>> frontendDiagnosticMaps = frontendDiagnostics.stream().map(Diagnostic::toMap).toList();
            Map<String,Object> execution = obj("state", "NO_ANALYZABLE_IR", "frontendDiagnostics", frontendDiagnosticMaps,
                "diagnosticErrors", diagnosticErrors, "diagnosticWarnings", diagnosticWarnings,
                "analyzedIrModules", 0, "findingsProduced", 0, "crossTuTransfer", "NOT_INTEGRATED");
            report.put("mode", "EXECUTE"); report.put("engineExecution", execution);
            report.put("diagnostics", frontendDiagnosticMaps);
            report.put("crossTuMemorySummaries", obj("state", "NOT_RUN_NO_ANALYZABLE_IR",
                "scope", "project-wide pointer-parameter may-effect summaries", "translationUnits", 0,
                "eligibleTranslationUnits", 0, "blockedTranslationUnits", 0, "compatibleBuildGroups", 0,
                "buildGroups", List.of(), "summariesComputed", 0, "summaries", List.of(),
                "crossTuResolvedCalls", 0, "crossTuEffectsPropagated", 0, "incompleteSummaries", 0,
                "scanStateApplied", false, "memorySsaIntegrated", false,
                "limitations", List.of("No usable authored IR or Clang-generated IR was available.")));
            report.put("crossTuMemorySsa", report.get("crossTuMemorySummaries"));
            report.put("coverage", obj("coverageStatus", "NO_ANALYZABLE_IR", "sourceFilesDiscovered", map(report.get("coverage")).getOrDefault("sourceFilesDiscovered", 0),
                "irModulesDiscovered", 0, "filesAnalyzed", 0, "findingsProduced", 0,
                "frontendDiagnostics", frontendDiagnostics.size(), "analyzerDiagnostics", 0,
                "diagnosticErrors", diagnosticErrors, "diagnosticWarnings", diagnosticWarnings,
                "limitations", List.of("No usable authored IR or Clang-generated IR was available.",
                    "Frontend diagnostics are preserved even when no translation unit can be lowered.")));
            return report;
        }
        List<Map<String,Object>> tuIdentityRecords = new ArrayList<>();
        List<CrossTuIdentity.TranslationUnit> translationUnits = new ArrayList<>();
        List<Ir.Module> projectModules = new ArrayList<>();
        List<Map<String,Object>> symbolIdentityRecords = new ArrayList<>();
        for (Path irPath : irFiles) {
            IrLoader.Result loaded = IrLoader.load(irPath);
            if (loaded.module() == null || loaded.hasErrors()) continue;
            Ir.Module module = loaded.module();
            projectModules.add(module);
            CrossTuIdentity.TranslationUnit tu = CrossTuIdentity.fromModule(module);
            translationUnits.add(tu);
            boolean buildIdentityKnown = tu.hasCompatibleBuildMetadata() && module.buildMetadata().hasCompatibleBuildIdentity();
            tuIdentityRecords.add(obj("id", tu.id(), "sourcePath", tu.sourcePath(),
                "sourceSha256", tu.sourceSha256().isBlank() ? "UNKNOWN" : tu.sourceSha256(),
                "irSha256", tu.irSha256(),
                "compileFingerprint", tu.compileFingerprint().isBlank() ? "UNKNOWN" : tu.compileFingerprint(),
                "language", module.buildMetadata().language().isBlank() ? "UNKNOWN" : module.buildMetadata().language(),
                "languageStandard", tu.languageStandard().isBlank() ? "UNKNOWN" : tu.languageStandard(),
                "targetAbi", tu.targetAbi().isBlank() ? "UNKNOWN" : tu.targetAbi(),
                "compiler", module.buildMetadata().compiler().isBlank() ? "UNKNOWN" : module.buildMetadata().compiler(),
                "compilerVersion", module.buildMetadata().compilerVersion().isBlank() ? "UNKNOWN" : module.buildMetadata().compilerVersion(),
                "crossTuMergeEligible", buildIdentityKnown,
                "reason", buildIdentityKnown ? "source content hash and complete compiler/build identity are present"
                    : "source hash, compiler identity, compile fingerprint, language standard or target ABI is missing; merge denied"));
            for (var function : module.functions()) {
                CrossTuIdentity.SymbolIdentity symbol = new CrossTuIdentity.SymbolIdentity(function.symbol(), function.linkage(), tu.targetAbi(), tu.id());
                boolean symbolEligible = buildIdentityKnown && symbol.mergeableAcrossTranslationUnits();
                symbolIdentityRecords.add(obj("key", symbol.key(), "symbol", function.symbol(), "linkage", function.linkage(),
                    "translationUnit", tu.id(), "crossTuMergeEligible", symbolEligible,
                    "reason", symbolEligible ? "external canonical symbol with verified target ABI and build identity"
                        : "symbol linkage or translation-unit build identity is insufficient"));
            }
        }
        List<Map<String,Object>> tuCompatibility = new ArrayList<>();
        for (int i = 0; i < translationUnits.size(); i++) for (int j = i + 1; j < translationUnits.size(); j++) {
            CrossTuIdentity.CompatibilityResult compatibility = CrossTuIdentity.compare(translationUnits.get(i), translationUnits.get(j));
            tuCompatibility.add(obj("left", translationUnits.get(i).id(), "right", translationUnits.get(j).id(),
                "status", compatibility.status().name(), "reason", compatibility.reason()));
        }
        report.put("crossTuIdentity", obj("state", translationUnits.stream().anyMatch(CrossTuIdentity.TranslationUnit::hasCompatibleBuildMetadata)
                ? "BUILD_METADATA_INTEGRATED" : "IDENTITY_FOUNDATION_INTEGRATED",
            "translationUnits", tuIdentityRecords, "symbolIdentities", symbolIdentityRecords, "compatibility", tuCompatibility,
            "memoryLocationIdentity", "IDENTITY_PRIMITIVES_ONLY_NOT_SOURCE_DERIVED",
            "mergePolicy", "Only externally linked canonical symbols with a source hash, matching target ABI, language standard and exact compile fingerprint may be merged; unknown metadata blocks merging."));
        ProjectMemorySsa.Result projectMemory = ProjectMemorySsa.analyze(projectModules);
        report.put("crossTuMemorySummaries", projectMemory.report());
        report.put("crossTuMemorySsa", projectMemory.report());
        Analyzer.Result result = Analyzer.analyze(irFiles, ruleFiles, "avntsd pipeline --execute", projectMemory);
        List<Map<String,Object>> findings = result.findings().stream().map(Finding::toMap).toList();
        List<Map<String,Object>> diagnostics = new ArrayList<>();
        frontendDiagnostics.forEach(d -> diagnostics.add(d.toMap()));
        result.diagnostics().forEach(d -> diagnostics.add(d.toMap()));
        Map<String,Object> graph = map(report.get("evidenceGraph"));
        List<Map<String,Object>> nodes = new ArrayList<>();
        for (Object n : list(graph.get("nodes"))) nodes.add(new LinkedHashMap<>(map(n)));
        List<Map<String,Object>> edges = new ArrayList<>();
        for (Object e : list(graph.get("edges"))) edges.add(new LinkedHashMap<>(map(e)));
        nodes.addAll(projectMemory.evidenceNodes());
        edges.addAll(projectMemory.evidenceEdges());
        Map<String,String> irNodeByModule = new HashMap<>();
        for (Path ir : irFiles) {
            try {
                String text = Files.readString(ir);
                String sha = com.avntsd.util.Hashing.sha256(text);
                String nodeId = "ir:" + sha;
                Object parsed = Json.parse(text);
                String moduleName = parsed instanceof Map<?,?> m && m.get("module") != null ? m.get("module").toString() : ir.getFileName().toString();
                String sourceName = parsed instanceof Map<?,?> m && m.get("source") != null ? m.get("source").toString().replace('\\','/') : "";
                irNodeByModule.put(moduleName, nodeId);
                nodes.add(obj("id", nodeId, "type", "analyzed-ir-module", "sha256", sha, "status", "ANALYZED", "module", moduleName, "source", sourceName));
                if (!sourceName.isBlank()) {
                    for (Map<String,Object> fileNode : nodes) {
                        if (fileNode.get("id") != null && ("file:" + sourceName).equals(fileNode.get("id"))) {
                            fileNode.put("status", "FRONTEND_INPUT_REFERENCED_BY_ANALYZED_IR");
                            edges.add(obj("from", nodeId, "to", "file:" + sourceName, "relation", "REFERENCES_SOURCE_INPUT"));
                        }
                    }
                }
            } catch (IOException ignored) { }
        }
        int findingIndex = 0;
        for (Finding finding : result.findings()) {
            String id = "finding:" + (++findingIndex) + ":" + finding.ruleId() + ":" + finding.function();
            nodes.add(obj("id", id, "type", "finding", "status", finding.status().name(),
                "ruleId", finding.ruleId(), "function", finding.function(), "file", finding.file(), "line", finding.line()));
            String irNode = irNodeByModule.getOrDefault(finding.module(), "");
            if (!irNode.isBlank()) edges.add(obj("from", id, "to", irNode, "relation", "DERIVED_FROM"));
            if (finding.file() != null && !finding.file().isBlank()) {
                String sourceNode = "file:" + finding.file().replace('\\','/');
                if (nodes.stream().anyMatch(n -> sourceNode.equals(n.get("id"))))
                    edges.add(obj("from", id, "to", sourceNode, "relation", "LOCATED_IN_SOURCE"));
            }
        }
        report.put("evidenceGraph", obj("schema", "avntsd-evidence-graph/1", "nodes", nodes, "edges", edges));
        Map<String,Object> priorCoverage = map(report.get("coverage"));
        long analyzed = result.irInputs().size();
        long discovered = ((Number) priorCoverage.getOrDefault("sourceFilesDiscovered", 0)).longValue();
        List<Diagnostic> allDiagnostics = new ArrayList<>(frontendDiagnostics);
        allDiagnostics.addAll(result.diagnostics());
        long diagnosticErrors = allDiagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).count();
        long diagnosticWarnings = allDiagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.WARNING).count();
        String state = diagnosticErrors > 0 ? "PARTIAL_WITH_ERRORS"
                : diagnosticWarnings > 0 ? "PARTIAL_WITH_WARNINGS"
                : (analyzed > 0 ? "ANALYZED" : "NO_ANALYSIS");
        report.put("mode", "EXECUTE");
        Map<String,Object> scheduler = new LinkedHashMap<>(map(report.get("scheduler")));
        scheduler.put("dispatchState", "PARTIAL_INTEGRATION");
        scheduler.put("dispatchNote", "The unified project engine invokes the shared analyzer and applies compatible cross-TU pointer-parameter memory summaries to abstract-heap transfer; unsupported language and memory constructs remain fail-closed.");
        report.put("scheduler", scheduler);
        report.put("engineExecution", obj("state", state, "frontend", "CLANG_OR_AUTHORED_IR", "analyzedIrModules", analyzed,
            "ruleFiles", result.ruleInputs().size(), "findingsProduced", findings.size(),
            "crossTuTransfer", "CROSS_TU_MEMORY_EFFECTS_INTEGRATED_WITH_FAIL_CLOSED_GATES",
            "memorySsa", projectMemory.report().get("state"),
            "note", "Canonical external-call pointer effects are transferred into the caller abstract heap only within exact build-compatible groups; globals, CFG MemoryPhi nodes, and arbitrary aliases remain outside this increment."));
        report.put("findings", findings);
        report.put("diagnostics", diagnostics);
        report.put("coverage", obj("sourceFilesDiscovered", discovered, "irModulesDiscovered", irFiles.size(),
            "irModulesAnalyzed", analyzed, "filesAnalyzed", analyzed, "findingsProduced", findings.size(),
            "frontendDiagnostics", frontendDiagnostics.size(), "analyzerDiagnostics", result.diagnostics().size(),
            "diagnosticErrors", diagnosticErrors, "diagnosticWarnings", diagnosticWarnings,
            "coverageStatus", state, "crossTuMemorySsa", projectMemory.report().get("state"),
            "limitations", List.of("IR-module analysis does not imply complete source coverage.",
                "Cross-TU memory effects cover canonical external pointer-parameter calls, not complete C/C++ global-memory or arbitrary alias semantics.",
                "Findings are limited to supplied rules and the documented frontend subset.")));
        return report;
    }



    private static Path resolveSourcePath(Path project, String source) {
        Path path = Path.of(source);
        return (path.isAbsolute() ? path : project.resolve(path)).toAbsolutePath().normalize();
    }

    private static boolean hasSourceTranslationUnits(Path project) throws IOException {
        try (Stream<Path> paths = Files.walk(project)) {
            return paths.filter(Files::isRegularFile).map(p -> p.getFileName().toString().toLowerCase(Locale.ROOT))
                .anyMatch(name -> name.endsWith(".c") || name.endsWith(".cc") || name.endsWith(".cpp")
                    || name.endsWith(".cxx") || name.endsWith(".c++"));
        }
    }

    private static List<String> topological(Map<String,Set<String>> graph) throws IOException {
        Map<String,Integer> indegree = new TreeMap<>();
        graph.keySet().forEach(k -> indegree.put(k, 0));
        graph.forEach((from, tos) -> tos.forEach(to -> indegree.put(to, indegree.getOrDefault(to, 0) + 1)));
        PriorityQueue<String> ready = new PriorityQueue<>();
        indegree.forEach((k,v) -> { if (v == 0) ready.add(k); });
        List<String> result = new ArrayList<>();
        while (!ready.isEmpty()) {
            String n = ready.remove(); result.add(n);
            for (String to : graph.getOrDefault(n, Set.of())) {
                int next = indegree.compute(to, (k,v) -> v - 1);
                if (next == 0) ready.add(to);
            }
        }
        if (result.size() != graph.size()) throw new IOException("contract ownership/consumer graph contains a cycle; refusing nondeterministic schedule");
        return result;
    }
    private static String sha256(Path p) throws IOException {
        return Hashing.sha256File(p);
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> readObject(Path p) throws IOException { Object o=Json.parse(Files.readString(p)); if (!(o instanceof Map<?,?>)) throw new IOException("expected JSON object: "+p); return (Map<String,Object>)o; }
    @SuppressWarnings("unchecked") private static Map<String,Object> map(Object o) { return o instanceof Map<?,?> ? (Map<String,Object>)o : Map.of(); }
    private static List<?> list(Object o) { return o instanceof List<?> l ? l : List.of(); }
    private static String str(Object o) { return o == null ? "" : o.toString(); }
    private static List<String> castStrings(Object o) { return list(o).stream().map(ProjectPipeline::str).toList(); }
    private static Map<String,Object> obj(Object... kv) { Map<String,Object> m=new LinkedHashMap<>(); for(int i=0;i<kv.length;i+=2)m.put(kv[i].toString(),kv[i+1]); return m; }
}
