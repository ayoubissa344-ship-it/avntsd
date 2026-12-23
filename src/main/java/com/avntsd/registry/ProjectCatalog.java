package com.avntsd.registry;

import com.avntsd.json.Json;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

/** Loads the repository's JSON registries into one validated, read-only product catalog. */
public final class ProjectCatalog {
    private static final String DIRECTORY_SCHEMA = "avntsd-directory-manifest/1";
    private static final Set<String> EXCLUDED = Set.of(".git", "build", "target", ".idea", ".vscode", ".avntsd", "node_modules");
    private ProjectCatalog() {}

    public static Path discoverRoot() {
        List<Path> starts = new ArrayList<>();
        starts.add(Path.of("").toAbsolutePath().normalize());
        try {
            Path code = Path.of(ProjectCatalog.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            starts.add(Files.isDirectory(code) ? code : code.getParent());
        } catch (Exception ignored) { }
        for (Path start : starts) {
            for (Path p = start; p != null; p = p.getParent()) {
                Path manifest = p.resolve("manifest.json");
                if (!Files.isRegularFile(manifest)) continue;
                try {
                    Map<String,Object> data = object(Json.parse(Files.readString(manifest)), "root manifest");
                    if (DIRECTORY_SCHEMA.equals(data.get("schema")) && objectOrEmpty(data.get("product")).get("name").equals("avntSD"))
                        return p.toRealPath();
                } catch (Exception ignored) { }
            }
        }
        return Path.of("").toAbsolutePath().normalize();
    }

    public static Map<String,Object> load(Path requestedRoot) throws IOException {
        Path root = requestedRoot.toAbsolutePath().normalize().toRealPath();
        if (!Files.isDirectory(root)) throw new IOException("catalog root is not a directory: " + root);
        List<String> errors = new ArrayList<>();
        Path rootManifestPath = root.resolve("manifest.json");
        if (!Files.isRegularFile(rootManifestPath)) throw new IOException("root manifest.json not found under " + root);
        Map<String,Object> rootManifest = readObject(rootManifestPath);
        if (!DIRECTORY_SCHEMA.equals(rootManifest.get("schema"))) throw new IOException("unsupported root manifest schema");

        List<Map<String,Object>> modules = new ArrayList<>();
        List<Map<String,Object>> contracts = new ArrayList<>();
        Map<String,String> ids = new TreeMap<>();
        Map<String,Map<String,Object>> contractDefinitions = new TreeMap<>();
        Map<String,Set<String>> contractConsumers = new TreeMap<>();
        String contractRegistryPath = string(rootManifest.get("contract_registry"));
        if (contractRegistryPath.isBlank() || !safeExisting(root, root, contractRegistryPath)) {
            errors.add("root manifest: contract_registry path is missing or escapes repository");
        } else {
            Map<String,Object> registry = readObject(root.resolve(contractRegistryPath));
            if (!"avntsd-contract-registry/1".equals(registry.get("schema"))) errors.add("contract registry: unsupported schema");
            for (Object raw : list(registry.get("contracts"))) {
                Map<String,Object> definition = object(raw, "contract registry entry");
                String contractId = string(definition.get("id"));
                if (contractId.isBlank()) { errors.add("contract registry: contract id is required"); continue; }
                if (contractDefinitions.putIfAbsent(contractId, definition) != null) errors.add("contract registry: duplicate contract id " + contractId);
            }
        }
        int fileCount = 0, directoryCount = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path dir : walk.filter(Files::isDirectory).sorted().toList()) {
                Path relative = root.relativize(dir);
                if (excluded(relative)) continue;
                Path manifestPath = dir.resolve("manifest.json");
                if (!Files.isRegularFile(manifestPath)) {
                    errors.add(rel(root, dir) + ": missing manifest.json");
                    continue;
                }
                Map<String,Object> domain = readObject(manifestPath);
                Map<String,Object> metadata;
                if (DIRECTORY_SCHEMA.equals(domain.get("schema"))) metadata = domain;
                else metadata = objectOrEmpty(domain.get("directory_manifest"));
                if (!DIRECTORY_SCHEMA.equals(metadata.get("schema"))) {
                    errors.add(rel(root, manifestPath) + ": no supported directory_manifest metadata");
                    continue;
                }
                String id = string(metadata.get("id"));
                String kind = string(metadata.get("kind"));
                String expectedDirectory = dir.equals(root) ? "." : rel(root, dir);
                if (id.isBlank() || kind.isBlank()) errors.add(rel(root, manifestPath) + ": id and kind are required");
                if (!expectedDirectory.equals(metadata.get("directory"))) errors.add(rel(root, manifestPath) + ": directory identity mismatch");
                if (!id.isBlank() && ids.putIfAbsent(id, rel(root, manifestPath)) != null)
                    errors.add(rel(root, manifestPath) + ": duplicate manifest id " + id);

                List<String> actualFiles = new ArrayList<>(), actualDirs = new ArrayList<>();
                try (Stream<Path> children = Files.list(dir)) {
                    for (Path child : children.toList()) {
                        String name = child.getFileName().toString();
                        if (child.equals(manifestPath) || name.equals(".DS_Store")) continue;
                        if (Files.isDirectory(child) && !EXCLUDED.contains(name)) actualDirs.add(name);
                        else if (Files.isRegularFile(child)) actualFiles.add(name);
                    }
                }
                Collections.sort(actualFiles); Collections.sort(actualDirs);
                Map<String,Object> inventory = objectOrEmpty(metadata.get("inventory"));
                List<String> declaredFiles = strings(inventory.get("files"));
                List<String> declaredDirs = strings(inventory.get("directories"));
                if (!actualFiles.equals(declaredFiles)) errors.add(rel(root, manifestPath) + ": file inventory mismatch");
                if (!actualDirs.equals(declaredDirs)) errors.add(rel(root, manifestPath) + ": directory inventory mismatch");
                fileCount += actualFiles.size(); directoryCount += actualDirs.size();

                for (String doc : strings(metadata.get("documentation"))) checkReference(root, root, doc, false, errors, rel(root, manifestPath));
                List<String> moduleContractIds = new ArrayList<>();
                for (Object rawContract : list(metadata.get("contracts"))) {
                    String contractId = rawContract instanceof String text ? text
                            : rawContract instanceof Map<?,?> ? string(object(rawContract, "contract").get("id")) : "";
                    if (contractId.isBlank()) { errors.add(rel(root, manifestPath) + ": malformed contract reference"); continue; }
                    moduleContractIds.add(contractId);
                    contractConsumers.computeIfAbsent(contractId, ignored -> new TreeSet<>()).add(id);
                }
                Map<String,Object> module = new LinkedHashMap<>();
                module.put("id", id); module.put("directory", expectedDirectory); module.put("kind", kind);
                module.put("ownership", metadata.getOrDefault("ownership", "unspecified"));
                module.put("files", actualFiles.size()); module.put("directories", actualDirs.size());
                module.put("contracts", moduleContractIds.size()); module.put("contractIds", moduleContractIds);
                modules.add(module);
            }
        }
        modules.sort(Comparator.comparing(m -> string(m.get("directory"))));
        for (Map.Entry<String,Set<String>> reference : contractConsumers.entrySet()) {
            Map<String,Object> definition = contractDefinitions.get(reference.getKey());
            if (definition == null) {
                errors.add("unregistered contract reference: " + reference.getKey());
                continue;
            }
            Map<String,Object> normalized = new LinkedHashMap<>(definition);
            normalized.put("consumers", reference.getValue().stream().sorted().toList());
            for (String field : List.of("owner", "validator", "test")) {
                Object value = definition.get(field);
                if (value instanceof String path && !path.isBlank())
                    checkReference(root, root, path, field.equals("owner"), errors, "contract " + reference.getKey());
            }
            for (String test : strings(definition.get("tests"))) checkReference(root, root, test, false, errors, "contract " + reference.getKey());
            for (String sourceManifest : strings(definition.get("source_manifests")))
                checkReference(root, root, sourceManifest.equals(".") ? "manifest.json" : sourceManifest + "/manifest.json", false, errors, "contract " + reference.getKey());
            boolean testLinked = definition.get("test") instanceof String || !strings(definition.get("tests")).isEmpty()
                    || definition.get("validator") instanceof String;
            if ("TEST_LINKED".equals(definition.get("status")) != testLinked)
                errors.add("contract " + reference.getKey() + ": status does not match declared test/validator links");
            contracts.add(normalized);
        }
        for (String definitionId : contractDefinitions.keySet())
            if (!contractConsumers.containsKey(definitionId)) errors.add("orphan contract definition: " + definitionId);
        contracts.sort(Comparator.comparing(c -> string(c.get("id"))));

        Map<String,Object> product = objectOrEmpty(rootManifest.get("product"));
        Map<String,Object> architecture = objectOrEmpty(rootManifest.get("architecture"));
        Map<String,Object> corpus = corpusSummary(root, errors);
        Map<String,Object> benchmark = benchmarkSummary(root, errors);
        Map<String,Object> sbom = sbomSummary(root, errors);
        Map<String,Object> integrity = new LinkedHashMap<>();
        integrity.put("status", errors.isEmpty() ? "VALID" : "INVALID");
        integrity.put("manifestCount", modules.size()); integrity.put("uniqueManifestIds", ids.size());
        integrity.put("trackedFiles", fileCount); integrity.put("trackedDirectories", directoryCount);
        integrity.put("contractCount", contracts.size()); integrity.put("errors", errors);

        Map<String,Object> result = new LinkedHashMap<>();
        result.put("schema", "avntsd-project-catalog/1"); result.put("product", product);
        result.put("architecture", architecture); result.put("cliCommands", strings(rootManifest.get("cli_commands")));
        result.put("contractRegistry", contractRegistryPath);
        result.put("modules", modules); result.put("contracts", contracts);
        result.put("corpora", corpus); result.put("benchmark", benchmark); result.put("sbom", sbom);
        result.put("integrity", integrity);
        return result;
    }

    private static Map<String,Object> corpusSummary(Path root, List<String> errors) throws IOException {
        Map<String,Object> result = new LinkedHashMap<>();
        Path cvePath = root.resolve("tests/corpus/real-world-candidates/manifest.json");
        if (Files.isRegularFile(cvePath)) {
            Map<String,Object> cve = readObject(cvePath);
            List<Object> cases = list(cve.get("cases"));
            if (!"avntsd-real-world-candidate-corpus/3".equals(cve.get("schema"))) errors.add("CVE corpus: unsupported schema");
            Map<String,Integer> intake = counts(cases, "intake_status");
            Map<String,Integer> analysis = counts(cases, "analysis_status");
            Map<String,Integer> evidence = counts(cases, "evidence_level");
            int fixed = 0, vulnerable = 0, fixtures = 0, reviewed = 0, eligible = 0;
            Set<String> seen = new HashSet<>();
            for (Object raw : cases) {
                Map<String,Object> item = object(raw, "CVE case");
                String id = string(item.get("id"));
                if (!id.matches("CVE-[0-9]{4}-[0-9]{4,}")) errors.add("CVE corpus: invalid identifier " + id);
                if (!seen.add(id)) errors.add("CVE corpus: duplicate id " + id);
                List<String> sources = strings(item.get("authoritative_sources"));
                if (sources.isEmpty() || sources.stream().anyMatch(url -> !url.startsWith("https://"))) errors.add("CVE corpus: invalid provenance URLs for " + id);
                String intakeStatus = string(item.get("intake_status"));
                if (!Set.of("ADVISORY_INDEXED", "FIXED_COMMIT_PINNED").contains(intakeStatus)) errors.add("CVE corpus: invalid intake status for " + id);
                Map<String,Object> fix = objectOrEmpty(item.get("fixed_revision"));
                String fixCommit = string(fix.get("commit"));
                String fixUrl = string(fix.get("url"));
                boolean validFix = commit(fixCommit) && fixUrl.endsWith(fixCommit);
                if (validFix) fixed++;
                else if ("FIXED_COMMIT_PINNED".equals(intakeStatus)) errors.add("CVE corpus: fixing commit pin is incomplete for " + id);
                Map<String,Object> vulnerableRevision = objectOrEmpty(item.get("vulnerable_revision"));
                String vulnerableCommit = string(vulnerableRevision.get("commit"));
                if (commit(vulnerableCommit) && string(vulnerableRevision.get("url")).endsWith(vulnerableCommit)) vulnerable++;
                if ("ADVISORY_INDEXED".equals(intakeStatus) && (validFix || !vulnerableCommit.isBlank() || item.get("source_fixture") != null))
                    errors.add("CVE corpus: advisory-only record has advanced source artifacts for " + id);
                Object fixture = item.get("source_fixture");
                boolean fixturePresent = false;
                if (fixture instanceof String path && !path.isBlank()) {
                    if (safeExisting(root, root, path)) { fixtures++; fixturePresent = true; }
                    else errors.add("CVE corpus: invalid fixture path for " + id);
                }
                Map<String,Object> review = objectOrEmpty(item.get("independent_review"));
                boolean reviewedCase = "APPROVED".equals(review.get("status")) && !string(review.get("reviewer")).isBlank()
                        && !string(review.get("fixture_author")).isBlank()
                        && !string(review.get("reviewer")).equals(string(review.get("fixture_author")))
                        && review.get("reviewed_at") != null;
                if (reviewedCase) reviewed++;
                boolean ready = commit(vulnerableCommit) && fixturePresent && reviewedCase
                        && item.get("avntsd_expected") != null && !Set.of("", "NOT_EVALUATED").contains(string(item.get("avntsd_expected")))
                        && item.get("analysis_artifact") != null;
                if (Boolean.TRUE.equals(item.get("benchmark_eligible"))) {
                    if (!ready) errors.add("CVE corpus: benchmark eligibility gate not satisfied for " + id);
                    else eligible++;
                }
                if ("EVALUATED".equals(item.get("analysis_status")) && !(commit(vulnerableCommit) && fixturePresent && item.get("analysis_artifact") != null))
                    errors.add("CVE corpus: evaluated status lacks vulnerable pin, fixture, or artifact for " + id);
            }
            if (Boolean.TRUE.equals(cve.get("independent")) && reviewed != cases.size()) errors.add("CVE corpus: independence claimed before all cases are independently reviewed");
            if (Boolean.TRUE.equals(cve.get("benchmark_eligible")) && eligible != cases.size()) errors.add("CVE corpus: corpus benchmark eligibility claimed before all admission gates pass");
            if (Boolean.TRUE.equals(cve.get("source_code_copied"))) errors.add("CVE corpus: source_code_copied requires separate licensing review and is not permitted by this intake registry");
            Map<String,Object> summary = new LinkedHashMap<>();
            summary.put("schema", cve.get("schema")); summary.put("kind", cve.get("corpus_kind"));
            summary.put("records", cases.size()); summary.put("independent", Boolean.TRUE.equals(cve.get("independent")));
            summary.put("benchmarkEligible", Boolean.TRUE.equals(cve.get("benchmark_eligible")));
            summary.put("intakeStatus", intake); summary.put("analysisStatus", analysis); summary.put("evidenceLevels", evidence);
            summary.put("fixedRevisionPins", fixed); summary.put("vulnerableRevisionPins", vulnerable);
            summary.put("fixtures", fixtures); summary.put("independentReviews", reviewed); summary.put("eligibleCases", eligible);
            result.put("realWorldCandidates", summary);
        } else errors.add("CVE corpus manifest is missing");

        Path syntheticPath = root.resolve("tests/corpus/internal-synthetic/manifest.json");
        if (Files.isRegularFile(syntheticPath)) {
            Map<String,Object> synthetic = readObject(syntheticPath);
            List<Object> cases = list(synthetic.get("cases"));
            Map<String,Integer> expected = counts(cases, "expected");
            int validFixtures = 0;
            List<Map<String,Object>> entries = new ArrayList<>();
            for (Object raw : cases) {
                Map<String,Object> item = object(raw, "synthetic case");
                String fixture = string(item.get("fixture"));
                if (safeExisting(root, root, fixture)) validFixtures++;
                else errors.add("synthetic corpus: missing or unsafe fixture for " + string(item.get("id")));
                Map<String,Object> entry = new LinkedHashMap<>();
                for (String field : List.of("id", "function", "expected", "purpose", "fixture"))
                    if (item.containsKey(field)) entry.put(field, item.get(field));
                entries.add(entry);
            }
            Map<String,Object> summary = new LinkedHashMap<>();
            summary.put("schema", synthetic.get("schema")); summary.put("cases", cases.size());
            summary.put("independent", Boolean.TRUE.equals(synthetic.get("independent")));
            summary.put("realWorldVulnerabilityClaim", Boolean.TRUE.equals(synthetic.get("real_world_vulnerability_claim")));
            summary.put("expectedOutcomes", expected); summary.put("fixturesPresent", validFixtures);
            summary.put("entries", entries);
            result.put("internalSynthetic", summary);
        } else errors.add("internal synthetic corpus manifest is missing");
        return result;
    }

    private static Map<String,Object> benchmarkSummary(Path root, List<String> errors) throws IOException {
        Path path = root.resolve("benchmarks/baseline.json");
        if (!Files.isRegularFile(path)) { errors.add("benchmark baseline is missing"); return Map.of("available", false); }
        Map<String,Object> data = readObject(path);
        Map<String,Object> expected = objectOrEmpty(data.get("expected"));
        if (!"avntsd-benchmark/1".equals(data.get("schema"))) errors.add("benchmark baseline schema is unsupported");
        for (String field : List.of("project", "rules")) {
            String value = string(data.get(field));
            if (value.isBlank() || !safeExisting(root, root, value)) errors.add("benchmark baseline has missing or unsafe " + field + " path");
        }
        return Map.of("available", true, "schema", data.getOrDefault("schema", "unknown"),
                "name", data.getOrDefault("name", "unnamed"), "project", data.getOrDefault("project", ""),
                "rules", data.getOrDefault("rules", ""), "caseCount", expected.size(),
                "expectedOutcomes", countsValues(expected));
    }

    private static Map<String,Object> sbomSummary(Path root, List<String> errors) throws IOException {
        Path path = root.resolve("avntsd.cdx.json");
        if (!Files.isRegularFile(path)) { errors.add("CycloneDX SBOM is missing"); return Map.of("available", false); }
        Map<String,Object> data = readObject(path);
        List<Object> components = list(data.get("components"));
        Map<String,Integer> types = new TreeMap<>();
        for (Object raw : components) {
            Map<String,Object> item = object(raw, "SBOM component");
            String type = string(item.get("type")); types.merge(type.isBlank() ? "unspecified" : type, 1, Integer::sum);
        }
        return Map.of("available", true, "format", data.getOrDefault("bomFormat", "unknown"),
                "specVersion", data.getOrDefault("specVersion", "unknown"), "version", data.getOrDefault("version", 0),
                "components", components.size(), "componentTypes", types);
    }

    private static void checkReference(Path root, Path base, String value, boolean directory, List<String> errors, String source) {
        if (value.isBlank()) return;
        if (safeExisting(root, base, value)) {
            Path resolved = base.resolve(value).normalize();
            if (directory ? !Files.isDirectory(resolved) : !Files.isRegularFile(resolved))
                errors.add(source + ": reference has wrong filesystem type: " + value);
        } else errors.add(source + ": reference is missing or escapes root: " + value);
    }

    private static boolean safeExisting(Path root, Path base, String value) {
        try {
            Path p = base.resolve(value).normalize();
            if (!p.startsWith(root) || !Files.exists(p)) return false;
            return p.toRealPath().startsWith(root.toRealPath());
        } catch (Exception ignored) { return false; }
    }
    private static boolean excluded(Path relative) { for (Path part : relative) if (EXCLUDED.contains(part.toString())) return true; return false; }
    private static String rel(Path root, Path path) { return root.relativize(path).toString().replace(FileSystems.getDefault().getSeparator(), "/"); }
    private static boolean commit(Object value) { return value instanceof String s && s.matches("[0-9a-f]{40}"); }
    private static Map<String,Integer> counts(List<Object> items, String field) {
        Map<String,Integer> result = new TreeMap<>();
        for (Object raw : items) { String value = string(objectOrEmpty(raw).get(field)); result.merge(value.isBlank() ? "UNSPECIFIED" : value, 1, Integer::sum); }
        return result;
    }
    private static Map<String,Integer> countsValues(Map<String,Object> values) {
        Map<String,Integer> result = new TreeMap<>();
        for (Object raw : values.values()) { String value = string(raw); result.merge(value.isBlank() ? "UNSPECIFIED" : value, 1, Integer::sum); }
        return result;
    }
    private static Map<String,Object> readObject(Path path) throws IOException { return object(Json.parse(Files.readString(path)), path.toString()); }
    @SuppressWarnings("unchecked") private static Map<String,Object> object(Object value, String label) {
        if (!(value instanceof Map<?,?>)) throw new IllegalArgumentException(label + " must be a JSON object");
        return (Map<String,Object>) value;
    }
    @SuppressWarnings("unchecked") private static Map<String,Object> objectOrEmpty(Object value) {
        return value instanceof Map<?,?> ? (Map<String,Object>) value : new LinkedHashMap<>();
    }
    @SuppressWarnings("unchecked") private static List<Object> list(Object value) { return value instanceof List<?> ? (List<Object>) value : List.of(); }
    private static List<String> strings(Object value) { return list(value).stream().filter(String.class::isInstance).map(String.class::cast).toList(); }
    private static String string(Object value) { return value == null ? "" : String.valueOf(value); }
}
