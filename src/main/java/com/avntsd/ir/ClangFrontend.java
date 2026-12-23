package com.avntsd.ir;

import com.avntsd.diag.Diagnostic;
import com.avntsd.expr.Expr;
import com.avntsd.json.Json;
import com.avntsd.util.ProductInfo;
import com.avntsd.util.Hashing;
import com.avntsd.util.TextFiles;
import com.avntsd.lang.CppIntegerModel;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import java.util.concurrent.TimeUnit;

/**
 * Clang JSON-AST frontend. Deliberately lowers only the documented source-language subset.
 * Callers outside this package use it through {@link ClangSourceFrontend} and {@link FrontendRegistry}.
 */
final class ClangFrontend {
    private ClangFrontend() {}
    private static final Set<String> C_EXT = Set.of(".c");
    private static final Set<String> CPP_EXT = Set.of(".cpp", ".cc", ".cxx", ".c++");
    private static final long CLANG_TIMEOUT_MS = 30_000;
    private static final long MAX_SOURCE_BYTES = 32L * 1024 * 1024;
    private static final long MAX_AST_BYTES = 64L * 1024 * 1024;
    private static final long MAX_STDERR_BYTES = 4L * 1024 * 1024;

    static FrontendResult generate(Path project, String clang, List<String> extraArgs) throws IOException {
        return generate(project, clang, extraArgs, null);
    }

    static FrontendResult generate(Path project, String clang, List<String> extraArgs, Path compileCommands) throws IOException {
        Map<Path, CompileCommandDatabase.Entry> databaseEntries = new HashMap<>();
        List<Path> sources;
        if (compileCommands != null) {
            Path dbPath = compileCommands.isAbsolute() ? compileCommands : project.toAbsolutePath().normalize().resolve(compileCommands);
            for (CompileCommandDatabase.Entry entry : CompileCommandDatabase.read(dbPath)) {
                if (isTranslationUnit(entry.source())) databaseEntries.put(entry.source(), entry);
            }
            sources = databaseEntries.keySet().stream().sorted().toList();
        } else {
            try (Stream<Path> s = Files.walk(project)) {
                sources = s.filter(Files::isRegularFile).filter(ClangFrontend::isTranslationUnit).sorted().toList();
            }
        }
        List<Path> generated = new ArrayList<>();
        List<Diagnostic> diagnostics = new ArrayList<>();
        String compilerVersion = probeCompilerVersion(clang);
        if (sources.isEmpty()) {
            diagnostics.add(Diagnostic.error("C001", "no supported C or C++ translation units found", project.toString(), 0, 0));
            return new FrontendResult(generated, diagnostics);
        }
        Path out = project.resolve(".avntsd/ir");
        Files.createDirectories(out);
        try (Stream<Path> stale = Files.list(out)) { for (Path p : stale.filter(x -> x.toString().endsWith(".avir.json")).toList()) Files.deleteIfExists(p); }
        for (Path source : sources) {
            long sourceBytes;
            try { sourceBytes = Files.size(source); }
            catch (IOException e) {
                diagnostics.add(Diagnostic.error("C002", "cannot inspect source translation unit: " + e.getMessage(), source.toString(), 0, 0));
                continue;
            }
            if (sourceBytes > MAX_SOURCE_BYTES) {
                diagnostics.add(Diagnostic.error("C007", "source translation unit exceeds the " + MAX_SOURCE_BYTES + " byte safety limit", source.toString(), 0, 0));
                continue;
            }
            boolean cSource = isCSource(source);
            String language = cSource ? "c" : "c++";
            String standard = cSource ? "c17" : "c++17";
            CompileCommandDatabase.Entry dbEntry = databaseEntries.get(source.toAbsolutePath().normalize());
            if (dbEntry != null) {
                String configuredStandard = CompileCommandDatabase.explicitStandard(dbEntry);
                if (configuredStandard != null && !configuredStandard.equals(standard)) {
                    diagnostics.add(Diagnostic.error("C009", "compile database requests -std=" + configuredStandard
                            + " but this avntSD frontend profile supports only -std=" + standard
                            + "; refusing to silently reparse the translation unit under a different language standard",
                            source.toString(), 0, 0));
                    continue;
                }
            }
            List<String> sourceArgs = dbEntry == null ? extraArgs : CompileCommandDatabase.clangFlags(dbEntry);
            Path workingDirectory = dbEntry == null ? project : dbEntry.directory();
            String abiProblem = validateLp64Target(clang, sourceArgs, language, workingDirectory);
            if (abiProblem != null && !hasExplicitSignedness(sourceArgs)) {
                // Targets such as aarch64 Linux and Android default to unsigned char and wchar_t. When only the
                // signedness differs, parse under the model's signed-char profile and say so in a diagnostic.
                // Clang versions differ in the wchar flags they accept, so the first combination that satisfies the
                // gate wins; if none does, the reason of the last attempt is appended to the original problem.
                String lastFailure = null;
                for (List<String> candidate : SIGNEDNESS_CANDIDATES) {
                    List<String> normalized = new ArrayList<>(sourceArgs);
                    normalized.addAll(candidate);
                    String attempt = validateLp64Target(clang, normalized, language, workingDirectory);
                    if (attempt == null) {
                        sourceArgs = List.copyOf(normalized);
                        abiProblem = null;
                        diagnostics.add(Diagnostic.warning("C016", "the compiler target defaults to unsigned char or wchar_t; the translation unit is parsed with "
                                + String.join(" ", candidate) + " to match the signed-char LP64 model, so results do not describe builds that use unsigned plain char",
                                source.toString(), 0, 0));
                        break;
                    }
                    lastFailure = attempt;
                }
                if (abiProblem != null && lastFailure != null)
                    abiProblem = abiProblem + "; normalization with signed-char flags also failed: " + lastFailure;
            }
            if (abiProblem != null) {
                diagnostics.add(Diagnostic.error("C008", abiProblem, source.toString(), 0, 0));
                continue;
            }
            List<String> cmd = new ArrayList<>(List.of(clang, "-std=" + standard, "-fsyntax-only", "-Xclang", "-ast-dump=json"));
            cmd.addAll(sourceArgs);
            cmd.add("-x"); cmd.add(language);
            cmd.add(source.toAbsolutePath().toString());
            byte[] stdout; String stderr = "";
            Path cacheDirectory = project.resolve(".avntsd/cache/clang-ast");
            String dependencyKey = dependencyCacheKey(clang, language, standard, source, sourceArgs, workingDirectory, compilerVersion);
            Path cachedAst = dependencyKey == null ? null : cacheDirectory.resolve(dependencyKey + ".ast.json");
            AstCacheIntegrity integrity = cachedAst == null ? null : AstCacheIntegrity.open();
            if (integrity == null) cachedAst = null; // no per-user secret: never trust or write cache entries
            byte[] verifiedCache = cachedAst == null ? null : readVerifiedCache(cachedAst, dependencyKey, integrity);
            if (verifiedCache != null) {
                stdout = verifiedCache;
            } else {
                Path stderrFile = Files.createTempFile(out, "clang-", ".stderr");
                Path stdoutFile = Files.createTempFile(out, "clang-", ".ast");
                Process p;
                try { p = new ProcessBuilder(cmd).directory(workingDirectory.toFile()).redirectError(stderrFile.toFile()).redirectOutput(stdoutFile.toFile()).start(); }
                catch (IOException e) { Files.deleteIfExists(stderrFile); Files.deleteIfExists(stdoutFile); diagnostics.add(Diagnostic.error("C002", "cannot start Clang executable '" + clang + "': " + e.getMessage(), source.toString(), 0, 0)); continue; }
                try {
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CLANG_TIMEOUT_MS);
                    boolean completed = false, outputLimitExceeded = false;
                    while (!completed) {
                        long remaining = deadline - System.nanoTime();
                        if (remaining <= 0) break;
                        long waitMs = Math.max(1, Math.min(100, TimeUnit.NANOSECONDS.toMillis(remaining)));
                        completed = p.waitFor(waitMs, TimeUnit.MILLISECONDS);
                        long astSize = Files.size(stdoutFile), stderrSize = Files.size(stderrFile);
                        if (stderrSize > MAX_STDERR_BYTES) {
                            terminateProcessTree(p);
                            diagnostics.add(Diagnostic.error("C007", "Clang diagnostic output exceeded the " + MAX_STDERR_BYTES + " byte safety limit", source.toString(), 0, 0));
                            outputLimitExceeded = true; break;
                        }
                        if (astSize > MAX_AST_BYTES) {
                            terminateProcessTree(p);
                            diagnostics.add(Diagnostic.error("C007", "Clang AST output exceeded the " + MAX_AST_BYTES + " byte safety limit", source.toString(), 0, 0));
                            outputLimitExceeded = true; break;
                        }
                    }
                    if (outputLimitExceeded) { p.waitFor(1, TimeUnit.SECONDS); continue; }
                    if (!completed) {
                        terminateProcessTree(p); p.waitFor(1, TimeUnit.SECONDS);
                        diagnostics.add(Diagnostic.error("C006", "Clang exceeded the " + CLANG_TIMEOUT_MS + " ms translation-unit timeout", source.toString(), 0, 0));
                        continue;
                    }
                    long astSize = Files.size(stdoutFile), stderrSize = Files.size(stderrFile);
                    if (stderrSize > MAX_STDERR_BYTES || astSize > MAX_AST_BYTES) {
                        String exceeded = stderrSize > MAX_STDERR_BYTES ? "diagnostic output" : "AST output";
                        long limit = stderrSize > MAX_STDERR_BYTES ? MAX_STDERR_BYTES : MAX_AST_BYTES;
                        diagnostics.add(Diagnostic.error("C007", "Clang " + exceeded + " exceeded the " + limit + " byte safety limit", source.toString(), 0, 0));
                        continue;
                    }
                    stderr = TextFiles.readLenient(stderrFile); stdout = Files.readAllBytes(stdoutFile);
                    if (p.exitValue() != 0) { diagnostics.add(Diagnostic.error("C003", "Clang rejected translation unit (exit " + p.exitValue() + "): " + stderr.strip(), source.toString(), 0, 0)); continue; }
                    if (cachedAst != null) writeAtomically(cachedAst, stdout, integrity.mac(dependencyKey, stdout));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); terminateProcessTree(p);
                    diagnostics.add(Diagnostic.error("C004", "Clang invocation interrupted", source.toString(), 0, 0)); continue;
                } finally { Files.deleteIfExists(stderrFile); Files.deleteIfExists(stdoutFile); }
            }
            try {
                byte[] sourceFileBytes = Files.readAllBytes(source);
                String sourceText = TextFiles.decodeLenient(sourceFileBytes);
                String sourceDigest = Hashing.sha256(sourceFileBytes);
                Object parsed = Json.parse(new String(stdout, StandardCharsets.UTF_8));
                Map<String,Object> root = map(parsed);
                List<Object> functions = new ArrayList<>();
                collectFunctions(root, functions);
                Set<String> unionTypes = new HashSet<>();
                Set<String> nonTrivialLifetimeTypes = new HashSet<>();
                Set<String> trivialLifetimeTypes = new HashSet<>();
                Set<String> finalTypes = new HashSet<>();
                collectRecordSemantics(root, unionTypes, nonTrivialLifetimeTypes, trivialLifetimeTypes, finalTypes);
                Map<String, String> symbolsByDeclId = new HashMap<>();
                Map<String, String> linkagesByDeclId = new HashMap<>();
                for (Object rawFunction : functions) {
                    Map<String,Object> declaration = map(rawFunction);
                    String declarationId = str(declaration.get("id"));
                    if (declarationId.isBlank()) continue;
                    String mangled = str(declaration.get("mangledName"));
                    String display = str(declaration.get("name"));
                    String linkage = "static".equals(str(declaration.get("storageClass"))) ? "internal" : "external";
                    String symbol = mangled.isBlank() ? display : mangled;
                    if (!symbol.isBlank()) symbolsByDeclId.put(declarationId, symbol);
                    linkagesByDeclId.put(declarationId, linkage);
                }
                List<Object> irFunctions = new ArrayList<>();
                for (Object fn : functions) {
                    Map<String,Object> f = map(fn);
                    if (!belongsToSource(f, source) || !hasBody(f)) continue;
                    SourceFeatureGate gate = inspectSourceFeatures(f);
                    if (gate.exceptional()) {
                        diagnostics.add(Diagnostic.warning("C013", "function '" + str(f.get("name")) + "' excluded: source-derived exception CFG is not yet supported (" + gate.exceptionReason() + ")", source.toString(), gate.line(), gate.col()));
                        continue;
                    }
                    if (gate.concurrent()) {
                        diagnostics.add(Diagnostic.warning("C014", "function '" + str(f.get("name")) + "' excluded: source-derived concurrency semantics are not yet supported (" + gate.concurrentReason() + ")", source.toString(), gate.line(), gate.col()));
                        continue;
                    }
                    if (gate.nonLocalControl()) {
                        diagnostics.add(Diagnostic.warning("C015", "function '" + str(f.get("name")) + "' excluded: non-local control transfer or coroutine semantics are not represented in AVIR (" + gate.controlReason() + ")", source.toString(), gate.line(), gate.col()));
                        continue;
                    }
                    try { Map<String,Object> lowered = new Lower(sourceText, source, unionTypes, nonTrivialLifetimeTypes, trivialLifetimeTypes, finalTypes, symbolsByDeclId, linkagesByDeclId).lower(f); if (lowered != null) irFunctions.add(lowered); }
                    catch (Unsupported e) { diagnostics.add(Diagnostic.warning("C010", "function '" + str(f.get("name")) + "' not lowered: " + e.getMessage(), source.toString(), e.line, e.col)); }
                }
                Map<String,Long> symbolCounts = new HashMap<>();
                for (Object rawFunction : irFunctions) symbolCounts.merge(str(map(rawFunction).get("symbol")), 1L, Long::sum);
                Set<String> duplicateSymbols = new HashSet<>();
                symbolCounts.forEach((symbol, count) -> { if (count > 1) duplicateSymbols.add(symbol); });
                if (!duplicateSymbols.isEmpty()) {
                    irFunctions.removeIf(rawFunction -> duplicateSymbols.contains(str(map(rawFunction).get("symbol"))));
                    diagnostics.add(Diagnostic.warning("C012", "function definitions with duplicate canonical symbols were excluded from AVIR lowering: " + new TreeSet<>(duplicateSymbols), source.toString(), 0, 0));
                }
                if (irFunctions.isEmpty()) { diagnostics.add(Diagnostic.warning("C011", "no functions in the supported C++ subset were lowered", source.toString(), 0, 0)); continue; }
                Map<String,Object> module = new LinkedHashMap<>();
                module.put("module", source.getFileName().toString()); module.put("source", source.toAbsolutePath().toString()); module.put("functions", irFunctions);
                String targetTriple = probeTargetTriple(clang, sourceArgs, workingDirectory);
                String targetAbi = targetTriple.isBlank() ? "" : targetTriple + ";data-model=LP64;char=signed;wchar=int32-signed";
                String normalizedWorkingDirectory = workingDirectory.toAbsolutePath().normalize().toString().replace('\\', '/');
                List<String> fingerprintInputs = new ArrayList<>();
                fingerprintInputs.add("compiler=" + clang);
                fingerprintInputs.add("compilerVersion=" + compilerVersion);
                fingerprintInputs.add("language=" + language);
                fingerprintInputs.add("standard=" + standard);
                fingerprintInputs.add("targetAbi=" + targetAbi);
                fingerprintInputs.add("workingDirectory=" + normalizedWorkingDirectory);
                for (String flag : sourceArgs) fingerprintInputs.add("arg=" + flag);
                String compileFingerprint = Hashing.sha256(Json.write(fingerprintInputs, false));
                Map<String,Object> build = new LinkedHashMap<>();
                build.put("schema", "avntsd-ir-build-metadata/1");
                build.put("language", language);
                build.put("standard", standard);
                build.put("targetAbi", targetAbi);
                build.put("compileFingerprint", compileFingerprint);
                build.put("compiler", clang);
                build.put("compilerVersion", compilerVersion);
                build.put("sourceSha256", sourceDigest);
                module.put("build", build);
                Path target = out.resolve(safe(source.getFileName().toString()) + "-" + sourceDigest.substring(0,12) + ".avir.json");
                Files.writeString(target, Json.write(module, true) + "\n"); generated.add(target);
            } catch (RuntimeException e) { diagnostics.add(Diagnostic.error("C005", "cannot parse Clang AST JSON: " + e.getMessage(), source.toString(), 0, 0)); }
        }
        return new FrontendResult(List.copyOf(generated), List.copyOf(diagnostics));
    }

    /** Computes a conservative cache key from Clang's dependency graph and all parse-affecting inputs.
     * Returns null on any uncertainty, which deliberately disables caching for that translation unit.
     */
    private static String dependencyCacheKey(String clang, String language, String standard, Path source,
                                             List<String> flags, Path workingDirectory, String compilerVersion) {
        try {
            List<String> command = new ArrayList<>(List.of(clang, "-M", "-MT", "avntsd-cache-target", "-std=" + standard));
            command.addAll(flags); command.add("-x"); command.add(language); command.add(source.toAbsolutePath().toString());
            Path dependencyOutput = Files.createTempFile("avntsd-deps-", ".d");
            byte[] output;
            try {
                Process process = new ProcessBuilder(command).directory(workingDirectory.toFile())
                        .redirectErrorStream(true).redirectOutput(dependencyOutput.toFile()).start();
                if (!process.waitFor(15, TimeUnit.SECONDS)) { terminateProcessTree(process); return null; }
                if (process.exitValue() != 0 || Files.size(dependencyOutput) > 8 * 1024 * 1024) return null;
                output = Files.readAllBytes(dependencyOutput);
            } finally { Files.deleteIfExists(dependencyOutput); }
            String make = new String(output, StandardCharsets.UTF_8).replace("\\\n", " ").replace("\\\r\n", " ");
            int colon = make.indexOf(':');
            if (colon < 0) return null;
            String body = make.substring(colon + 1);
            List<String> tokens = new ArrayList<>(); StringBuilder token = new StringBuilder(); boolean escaped = false;
            for (int i = 0; i < body.length(); i++) {
                char c = body.charAt(i);
                if (escaped) { token.append(c); escaped = false; }
                else if (c == '\\') escaped = true;
                else if (Character.isWhitespace(c)) { if (!token.isEmpty()) { tokens.add(token.toString()); token.setLength(0); } }
                else token.append(c);
            }
            if (escaped) token.append('\\');
            if (!token.isEmpty()) tokens.add(token.toString());
            Set<Path> dependencies = new TreeSet<>(Comparator.comparing(Path::toString));
            for (String item : tokens) {
                Path dependency = Path.of(item);
                if (!dependency.isAbsolute()) dependency = workingDirectory.resolve(dependency);
                dependency = dependency.toAbsolutePath().normalize();
                if (!Files.isRegularFile(dependency)) return null;
                dependencies.add(dependency);
            }
            Path normalizedSource = source.toAbsolutePath().normalize();
            if (!dependencies.contains(normalizedSource)) dependencies.add(normalizedSource);
            List<String> material = new ArrayList<>();
            material.add("cache-schema=avntsd-clang-ast-cache/1");
            material.add("frontend=" + ProductInfo.VERSION); material.add("compiler=" + clang);
            material.add("compilerVersion=" + compilerVersion); material.add("language=" + language);
            material.add("standard=" + standard); material.add("workingDirectory=" + workingDirectory.toAbsolutePath().normalize());
            for (String flag : flags) material.add("flag=" + flag);
            List<Path> orderedDependencies = new ArrayList<>(dependencies);
            List<String> dependencyDigests = DependencyDigests.of(orderedDependencies);
            for (int i = 0; i < orderedDependencies.size(); i++) material.add("dep=" + orderedDependencies.get(i) + ":" + dependencyDigests.get(i));
            return Hashing.sha256(Json.write(material, false));
        } catch (Exception e) { return null; }
    }

    /** Returns the cached AST only when it is a plain file whose HMAC matches; anything else is a miss. */
    private static byte[] readVerifiedCache(Path entry, String key, AstCacheIntegrity integrity) {
        try {
            Path mac = entry.resolveSibling(entry.getFileName() + ".mac");
            if (!Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(mac, LinkOption.NOFOLLOW_LINKS)) return null;
            if (Files.size(entry) > MAX_AST_BYTES || Files.size(mac) > 256) return null;
            byte[] ast = Files.readAllBytes(entry);
            return integrity.verify(key, ast, Files.readString(mac, StandardCharsets.US_ASCII)) ? ast : null;
        } catch (IOException | RuntimeException e) { return null; }
    }

    private static void writeAtomically(Path target, byte[] bytes, String macHex) {
        writeFileAtomically(target.resolveSibling(target.getFileName() + ".mac"), macHex.getBytes(StandardCharsets.US_ASCII));
        writeFileAtomically(target, bytes);
    }

    private static void writeFileAtomically(Path target, byte[] bytes) {
        try {
            Files.createDirectories(target.getParent());
            Path temporary = Files.createTempFile(target.getParent(), "avntsd-cache-", ".tmp");
            try {
                Files.write(temporary, bytes);
                try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
                catch (AtomicMoveNotSupportedException e) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
            } finally { Files.deleteIfExists(temporary); }
        } catch (IOException ignored) { /* Cache failures must never change analysis correctness. */ }
    }

    /** Flags that align the signedness of plain char and wchar_t with the signed-char LP64 model. */
    private static final List<List<String>> SIGNEDNESS_CANDIDATES = List.of(
            List.of("-fsigned-char", "-Xclang", "-fwchar-type=int", "-Xclang", "-fsigned-wchar"),
            List.of("-fsigned-char", "-Xclang", "-fwchar-type=int"),
            List.of("-fsigned-char", "-Xclang", "-fsigned-wchar"),
            List.of("-fsigned-char"));

    /** {@code true} when the build explicitly chose a signedness, which must never be overridden silently. */
    private static boolean hasExplicitSignedness(List<String> flags) {
        return flags.stream().anyMatch(f -> f.equals("-funsigned-char") || f.equals("-fsigned-char")
                || f.startsWith("-fwchar-type=") || f.equals("-fshort-wchar") || f.equals("-fsigned-wchar") || f.equals("-fno-signed-wchar"));
    }

    /** The current typed solver profile is LP64. Reject mismatched compiler ABIs rather than invent widths. */
    private static boolean isCSource(Path p) { return C_EXT.stream().anyMatch(e -> p.getFileName().toString().endsWith(e)); }
    private static boolean isTranslationUnit(Path p) { String n=p.getFileName().toString(); return isCSource(p) || CPP_EXT.stream().anyMatch(n::endsWith); }

    private static void terminateProcessTree(Process process) {
        process.descendants().forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) {} });
        process.destroyForcibly();
    }

    private static String probeCompilerVersion(String clang) {
        try {
            Process process = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start();
            if (!process.waitFor(8, TimeUnit.SECONDS)) { terminateProcessTree(process); return ""; }
            if (process.exitValue() != 0) return "";
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String first = reader.readLine();
                return first == null ? "" : first.trim();
            }
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    private static String probeTargetTriple(String clang, List<String> flags, Path workingDirectory) {
        List<String> command = new ArrayList<>();
        command.add(clang); command.addAll(flags); command.add("-dumpmachine");
        try {
            Process process = new ProcessBuilder(command).directory(workingDirectory.toFile()).redirectErrorStream(true).start();
            if (!process.waitFor(10, TimeUnit.SECONDS)) { terminateProcessTree(process); return ""; }
            if (process.exitValue() != 0) return "";
            String triple = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
            return triple.lines().findFirst().orElse("").trim().toLowerCase(Locale.ROOT);
        } catch (IOException e) {
            return "";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
    }

    private static String validateLp64Target(String clang, List<String> extraArgs, String language, Path workingDirectory) {
        List<String> command = new ArrayList<>(List.of(clang, "-dM", "-E", "-x", language));
        command.addAll(extraArgs);
        command.add("-");
        try {
            Process process = new ProcessBuilder(command).directory(workingDirectory.toFile()).redirectErrorStream(true).start();
            try (OutputStream stdin = process.getOutputStream()) { stdin.write(new byte[0]); }
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                terminateProcessTree(process);
                return "cannot establish compiler ABI for " + language + ": Clang target probe exceeded 10 seconds";
            }
            String macros = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (process.exitValue() != 0) return "cannot establish compiler ABI for " + language + " from Clang: " + macros.strip();
            Map<String, String> values = new HashMap<>();
            for (String line : macros.split("\\R")) {
                if (!line.startsWith("#define ")) continue;
                String[] parts = line.substring(8).split("\\s+", 2);
                values.put(parts[0], parts.length == 2 ? parts[1].trim() : "1");
            }
            Map<String, String> expected = Map.of(
                    "__SIZEOF_POINTER__", "8", "__SIZEOF_LONG__", "8", "__SIZEOF_INT__", "4",
                    "__SIZEOF_SHORT__", "2", "__SIZEOF_LONG_LONG__", "8", "__SIZEOF_WCHAR_T__", "4");
            List<String> mismatches = new ArrayList<>();
            expected.forEach((key, value) -> { if (!value.equals(values.get(key))) mismatches.add(key + "=" + values.getOrDefault(key, "missing") + " (expected " + value + ")"); });
            if (values.containsKey("__CHAR_UNSIGNED__")) mismatches.add("plain char is unsigned (the current model assumes signed char)");
            if (values.containsKey("__WCHAR_UNSIGNED__")) mismatches.add("wchar_t is unsigned (the current model assumes signed wchar_t)");
            if (!"int".equals(values.get("__WCHAR_TYPE__"))) mismatches.add("__WCHAR_TYPE__=" + values.getOrDefault("__WCHAR_TYPE__", "missing") + " (expected int for the current LP64 rank model)");
            if (!mismatches.isEmpty()) return "the typed semantic core currently requires the LP64 ABI; " + language + " compiler target does not match: " + String.join(", ", mismatches);
            return null;
        } catch (IOException e) {
            return "cannot run Clang ABI probe for '" + clang + "': " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "Clang ABI probe was interrupted";
        }
    }


    private record SourceFeatureGate(boolean exceptional, boolean concurrent, boolean nonLocalControl,
                                     String exceptionReason, String concurrentReason, String controlReason,
                                     int line, int col) {}

    /**
     * Fail-closed source audit for constructs whose semantics are not yet represented in AVIR.
     * This is intentionally a coverage gate, not an exception or concurrency analyzer.
     */
    private static SourceFeatureGate inspectSourceFeatures(Map<String,Object> function) {
        List<Map<String,Object>> nodes = new ArrayList<>(); collectAstNodes(function, nodes);
        String exception = null, concurrency = null, control = null;
        int foundLine = astLine(function), foundCol = astCol(function);
        Set<String> exceptionKinds = Set.of("CXXTryStmt", "CXXCatchStmt", "CXXThrowExpr", "ObjCAtTryStmt", "ObjCAtCatchStmt", "ObjCAtThrowStmt");
        Set<String> nonLocalKinds = Set.of("CoroutineBodyStmt", "CoawaitExpr", "CoyieldExpr", "CoreturnStmt");
        Set<String> syncTypes = Set.of("thread", "jthread", "mutex", "recursive_mutex", "timed_mutex", "recursive_timed_mutex", "shared_mutex", "shared_timed_mutex", "atomic<", "atomic_ref<", "_Atomic", "atomic_flag", "future<", "shared_future<", "promise<", "packaged_task<", "pthread_mutex_t", "pthread_rwlock_t", "pthread_cond_t", "condition_variable", "condition_variable_any", "latch", "barrier", "counting_semaphore", "stop_token", "stop_source");
        Set<String> syncCalls = Set.of("async", "launch", "lock", "unlock", "try_lock", "lock_shared", "unlock_shared", "join", "detach", "wait", "wait_for", "wait_until", "notify_one", "notify_all", "notify_all_at_thread_exit", "call_once", "atomic_wait", "atomic_notify_one", "atomic_notify_all", "atomic_thread_fence", "atomic_signal_fence", "load", "store", "exchange", "fetch_add", "fetch_sub", "fetch_and", "fetch_or", "fetch_xor", "compare_exchange_weak", "compare_exchange_strong");
        Set<String> nonLocalCalls = Set.of("setjmp", "_setjmp", "sigsetjmp", "longjmp", "_longjmp", "siglongjmp");
        for (Map<String,Object> node : nodes) {
            String kind = str(node.get("kind"));
            if (exception == null && exceptionKinds.contains(kind)) exception = kind;
            if (control == null && nonLocalKinds.contains(kind)) control = kind;
            if (control == null) {
                Map<String,Object> referenced = map(node.get("referencedDecl"));
                String referencedName = str(referenced.get("name"));
                String nodeName = str(node.get("name"));
                if (nonLocalCalls.contains(referencedName) || nonLocalCalls.contains(nodeName))
                    control = "non-local control operation " + (!referencedName.isBlank() ? referencedName : nodeName);
            }
            if (concurrency == null) {
                String type = str(map(node.get("type")).get("qualType"));
                String desugared = str(map(node.get("type")).get("desugaredQualType"));
                String name = str(node.get("name"));
                Map<String,Object> ref = map(node.get("referencedDecl"));
                String refName = str(ref.get("name"));
                String all = type + " " + desugared + " " + name + " " + refName;
                if (syncTypes.stream().anyMatch(all::contains)) concurrency = "synchronization type " + firstMatch(all, syncTypes);
                else if (syncCalls.contains(refName) || syncCalls.contains(name)) concurrency = "synchronization operation " + (!refName.isBlank() ? refName : name);
                else if (isAtomicOperation(refName) || isAtomicOperation(name))
                    concurrency = "atomic operation " + (!refName.isBlank() ? refName : name);
                else if (refName.startsWith("pthread_") || name.startsWith("pthread_")) concurrency = "POSIX thread operation " + (!refName.isBlank() ? refName : name);
            }
            if ((exception != null || concurrency != null || control != null) && foundLine == astLine(function)) {
                foundLine = astLine(node); foundCol = astCol(node);
            }
        }
        return new SourceFeatureGate(exception != null, concurrency != null, control != null,
                exception == null ? "" : exception, concurrency == null ? "" : concurrency,
                control == null ? "" : control, foundLine, foundCol);
    }
    private static boolean isAtomicOperation(String identifier) {
        return identifier.startsWith("atomic_") || identifier.startsWith("__atomic_")
                || identifier.startsWith("__sync_") || identifier.startsWith("__c11_atomic_");
    }
    private static int astLine(Map<String,Object> node) {
        Map<String,Object> loc = map(node.get("loc"));
        if (loc.get("line") instanceof Number n) return n.intValue();
        Map<String,Object> begin = map(map(node.get("range")).get("begin"));
        return begin.get("line") instanceof Number n ? n.intValue() : 0;
    }
    private static int astCol(Map<String,Object> node) {
        Map<String,Object> loc = map(node.get("loc"));
        if (loc.get("col") instanceof Number n) return n.intValue();
        Map<String,Object> begin = map(map(node.get("range")).get("begin"));
        return begin.get("col") instanceof Number n ? n.intValue() : 0;
    }
    private static String firstMatch(String text, Set<String> candidates) {
        return candidates.stream().filter(text::contains).sorted().findFirst().orElse("unknown");
    }
    private static void collectAstNodes(Map<String,Object> node, List<Map<String,Object>> out) {
        out.add(node);
        for (Object child : children(node)) collectAstNodes(map(child), out);
    }

    private static String safe(String s) { return s.replaceAll("[^A-Za-z0-9_.-]", "_"); }
    @SuppressWarnings("unchecked") private static Map<String,Object> map(Object o) { return o instanceof Map<?,?> m ? (Map<String,Object>)m : Map.of(); }
    private static String str(Object o) { return o instanceof String s ? s : ""; }
    private static boolean hasBody(Map<String,Object> f) { return children(f).stream().anyMatch(x -> "CompoundStmt".equals(map(x).get("kind"))); }
    private static boolean belongsToSource(Map<String,Object> f, Path source) {
        Map<String,Object> loc=map(f.get("loc")); Object file=loc.get("file");
        if (file instanceof String s) {
            try { if (!Path.of(s).toAbsolutePath().normalize().equals(source.toAbsolutePath().normalize())) return false; }
            catch (RuntimeException e) { return false; }
        }
        Map<String,Object> begin=map(map(f.get("range")).get("begin"));
        Object offset=begin.get("offset");
        try { return !(offset instanceof Number n) || n.longValue() < Files.size(source); }
        catch (IOException e) { return false; }
    }
    @SuppressWarnings("unchecked")
    private static List<Object> children(Map<String,Object> n) { Object x=n.get("inner"); return x instanceof List<?> l ? (List<Object>)l : List.of(); }
    private static void collectFunctions(Map<String,Object> n,List<Object> out) { if ("FunctionDecl".equals(n.get("kind"))) out.add(n); for(Object c:children(n)) collectFunctions(map(c),out); }
    private static void collectRecordSemantics(Map<String,Object> n, Set<String> unions, Set<String> nonTrivialLifetime, Set<String> trivialLifetime, Set<String> finalTypes) {
        String kind=str(n.get("kind"));
        if ((kind.equals("CXXRecordDecl") || kind.equals("RecordDecl")) && !str(n.get("name")).isBlank() && n.get("definitionData") instanceof Map<?,?>) {
            String name=str(n.get("name"));
            if ("union".equals(n.get("tagUsed"))) unions.add(name);
            if (Boolean.TRUE.equals(n.get("isFinal")) || children(n).stream().anyMatch(child -> "FinalAttr".equals(map(child).get("kind")))) finalTypes.add(name);
            Map<String,Object> data=map(n.get("definitionData"));
            boolean trivial=true;
            for(String operation:List.of("defaultCtor","dtor","copyCtor","moveCtor","copyAssign","moveAssign")) {
                Object raw=data.get(operation);
                if(raw instanceof Map<?,?> && !map(raw).isEmpty()) {
                    Map<String,Object> semantics=map(raw);
                    boolean isTrivial=Boolean.TRUE.equals(semantics.get("trivial"))
                            || Boolean.TRUE.equals(semantics.get("irrelevant"))
                            || Boolean.FALSE.equals(semantics.get("exists"));
                    if(!isTrivial)trivial=false;
                }
            }
            if (!trivial) nonTrivialLifetime.add(name);
            else trivialLifetime.add(name);
        }
        for(Object child:children(n)) collectRecordSemantics(map(child),unions,nonTrivialLifetime,trivialLifetime,finalTypes);
    }

    private static final class Unsupported extends RuntimeException { private static final long serialVersionUID = 1L; final int line,col; Unsupported(String m,int l,int c){super(m);line=l;col=c;} }
    private static final class Lower {
        final String src; final Path path; final LinkedHashMap<String,Map<String,Object>> blocks=new LinkedHashMap<>();
        final Map<String, Map<String,Object>> variableTypes = new TreeMap<>();
        final Set<String> unionTypes, nonTrivialLifetimeTypes, trivialLifetimeTypes, finalTypes;
        final Map<String,String> symbolsByDeclId, linkagesByDeclId;
        int next=0;
        Lower(String s,Path p,Set<String> unions,Set<String> nonTrivial,Set<String> trivial,Set<String> finals,
              Map<String,String> symbols, Map<String,String> linkages){src=s;path=p;unionTypes=Set.copyOf(unions);nonTrivialLifetimeTypes=Set.copyOf(nonTrivial);trivialLifetimeTypes=Set.copyOf(trivial);finalTypes=Set.copyOf(finals);symbolsByDeclId=Map.copyOf(symbols);linkagesByDeclId=Map.copyOf(linkages);}
        Map<String,Object> lower(Map<String,Object> fn) {
            String functionType=str(map(fn.get("type")).get("qualType"));
            String returnType=functionType.contains(" (")?functionType.substring(0,functionType.indexOf(" (")).trim():functionType;
            if(!integralType(returnType) && !returnType.equals("void")) throw unsupported("non-integral return type '"+returnType+"' is outside the integer analysis model",fn);
            List<Object> kids=children(fn); Object body=null; List<String> params=new ArrayList<>();
            for(Object k:kids){Map<String,Object> n=map(k); if("ParmVarDecl".equals(n.get("kind"))) { String pt=str(map(n.get("type")).get("qualType")); if(!integralType(pt) && !pointerType(pt)) throw unsupported("parameter '"+str(n.get("name"))+"' has unsupported type '"+pt+"'",n); String pn=str(n.get("name")); params.add(pn); variableTypes.put(pn, typeJson(pt)); } if("CompoundStmt".equals(n.get("kind"))) body=k;}
            if(body==null)return null;
            String exit=newBlock(List.of(),Map.of("kind","return","line",line(fn),"col",col(fn)));
            String entry=compileSeq(children(map(body)),exit);
            Map<String,Object> f=new LinkedHashMap<>();
            String mangled = str(fn.get("mangledName"));
            String symbol = mangled.isBlank() ? str(fn.get("name")) : mangled;
            String linkage = "static".equals(str(fn.get("storageClass"))) ? "internal" : "external";
            if ("internal".equals(linkage)) symbol = "internal:" + path.toAbsolutePath().normalize() + "::" + symbol;
            f.put("name",str(fn.get("name"))); f.put("symbol",symbol); f.put("linkage",linkage); f.put("params",params); f.put("entry",entry); f.put("line",line(fn)); f.put("col",col(fn)); f.put("blocks",new ArrayList<>(blocks.values())); f.put("types",new TreeMap<>(variableTypes)); f.put("returnType", typeJson(returnType)); return f;
        }
        String compileSeq(List<Object> seq,String continuation){String nextBlock=continuation; for(int i=seq.size()-1;i>=0;i--) nextBlock=compileStmt(map(seq.get(i)),nextBlock); return nextBlock;}
        String compileStmt(Map<String,Object> n,String nextBlock){String k=str(n.get("kind"));
            if(k.equals("ReturnStmt")){
                List<Object> c=children(n);
                Map<String,Object> t=new LinkedHashMap<>(); t.put("kind","return"); t.put("line",line(n)); t.put("col",col(n));
                if (c.isEmpty()) return newBlock(List.of(), t);
                Map<String,Object> value = unwrapStructural(map(c.get(0)));
                Map<String,Object> memoryValue = unwrapTransparent(value);
                if ("CallExpr".equals(memoryValue.get("kind"))) {
                    String temporary = "avntsd_return_" + next;
                    String ret = newBlock(List.of(), Map.of("kind","return","expr",temporary,"line",line(n),"col",col(n)));
                    return newBlock(List.of(callStmt(temporary,memoryValue,line(n),col(n))),
                            Map.of("kind","goto","target",ret,"line",line(n),"col",col(n)));
                }
                if (isMemoryAccess(memoryValue)) {
                    MemoryRef ref=memoryRef(memoryValue); String temporary="avntsd_return_"+next;
                    String ret=newBlock(List.of(),Map.of("kind","return","expr",temporary,"line",line(n),"col",col(n)));
                    List<Object> ops=new ArrayList<>(ref.operations()); ops.add(Map.of("op","heap_load","target",temporary,"pointer",ref.pointer(),"line",line(n),"col",col(n)));
                    return newBlock(ops,Map.of("kind","goto","target",ret,"line",line(n),"col",col(n)));
                }
                if ("UnaryOperator".equals(memoryValue.get("kind")) && "*".equals(memoryValue.get("opcode"))) {
                    String pointer = declName(children(memoryValue).isEmpty() ? Map.of() : map(children(memoryValue).getFirst()));
                    if (pointer.isBlank()) throw unsupported("return dereference requires a simple local pointer", memoryValue);
                    String temporary = "avntsd_return_" + next;
                    String ret = newBlock(List.of(), Map.of("kind","return","expr",temporary,"line",line(n),"col",col(n)));
                    return newBlock(List.of(Map.of("op","load","target",temporary,"pointer",pointer,"line",line(n),"col",col(n))),
                            Map.of("kind","goto","target",ret,"line",line(n),"col",col(n)));
                }
                ExprText e=expr(value); t.put("expr",e.text); return newBlock(List.of(),t);
            }
            if(k.equals("IfStmt")){if(Boolean.TRUE.equals(n.get("hasInit"))||Boolean.TRUE.equals(n.get("hasVar")))throw unsupported("if-init and condition-variable forms are not supported",n);List<Object> c=children(n);if(c.size()<2)throw unsupported("malformed if statement",n);String cond=expr(map(c.get(0))).text;String thenB=compileBody(c.get(1),nextBlock);String elseB=c.size()>2?compileBody(c.get(2),nextBlock):nextBlock;return newBlock(List.of(),Map.of("kind","branch","cond",cond,"then",thenB,"else",elseB,"line",line(n),"col",col(n)));}
            if(k.equals("WhileStmt")){List<Object> c=children(n);if(c.size()<2)throw unsupported("malformed while statement",n);String cond=expr(map(c.get(0))).text;String header=newBlock(List.of(),Map.of("kind","pending"));String body=compileBody(c.get(1),header);blocks.get(header).put("term",Map.of("kind","branch","cond",cond,"then",body,"else",nextBlock,"line",line(n),"col",col(n)));return header;}
            if(k.equals("ForStmt")) return compileFor(n,nextBlock);
            if(k.equals("CompoundStmt")) return compileSeq(children(n),nextBlock);
            if(k.equals("DeclStmt")){
                List<Object> ss=new ArrayList<>();
                for(Object x:children(n)){
                    Map<String,Object>d=map(x); if(!"VarDecl".equals(d.get("kind")))continue;
                    String name=str(d.get("name")); String vt=str(map(d.get("type")).get("qualType"));
                    if(!integralType(vt) && !pointerType(vt) && !aggregateOrArrayType(vt))throw unsupported("local '"+name+"' has unsupported type '"+vt+"'",d);
                    if (integralType(vt) || pointerType(vt)) variableTypes.put(name,typeJson(vt));
                    List<Object> init=children(d);
                    if (aggregateOrArrayType(vt)) {
                        String elementType=vt.replaceAll("(?:\\[\\d+\\])+$", "").trim();
                        if (!integralType(elementType) && !trivialLifetimeTypes.contains(elementType))
                            throw unsupported("local object type '"+elementType+"' lacks a proven trivial construction/destruction profile",d);
                        continue;
                    }
                    if(!init.isEmpty()){
                        Map<String,Object> value=unwrapStructural(map(init.get(init.size()-1)));
                        Map<String,Object> semanticValue=unwrapTransparent(value);
                        if(pointerType(vt)) {
                            if ("CXXNewExpr".equals(semanticValue.get("kind"))) {
                                value=semanticValue;
                                if (Boolean.TRUE.equals(value.get("isArray")) || Boolean.TRUE.equals(value.get("isPlacement"))) throw unsupported("array-new and placement-new are outside the current allocation profile",value);
                                String allocatedType=str(map(value.get("type")).get("qualType")).replaceAll("\\*+$", "").trim();
                                if (nonTrivialLifetimeTypes.contains(allocatedType) || (!integralType(allocatedType) && !trivialLifetimeTypes.contains(allocatedType))) throw unsupported("allocation of type '"+allocatedType+"' lacks a proven trivial constructor/destructor profile",value);
                                ss.add(Map.of("op","allocate","pointer",name,"site",path.getFileName()+":"+line(d)+":"+col(d),"line",line(d),"col",col(d)));
                            } else if("UnaryOperator".equals(semanticValue.get("kind")) && "&".equals(semanticValue.get("opcode"))) {
                                String location=declName(children(semanticValue).isEmpty()?Map.of():map(children(semanticValue).getFirst()));
                                if(location.isBlank())throw unsupported("address-of initializer must name a local scalar",semanticValue);
                                ss.add(Map.of("op","address_of","pointer",name,"location",location,"line",line(d),"col",col(d)));
                            } else {
                                String sourcePointer=declName(semanticValue);
                                if(sourcePointer.isBlank())throw unsupported("pointer initializer must be &local or another local pointer",semanticValue);
                                ss.add(Map.of("op","pointer_copy","pointer",name,"source",sourcePointer,"line",line(d),"col",col(d)));
                            }
                        } else if (isMemoryAccess(semanticValue)) {
                            MemoryRef ref = memoryRef(semanticValue);
                            ss.addAll(ref.operations());
                            ss.add(Map.of("op","heap_load","target",name,"pointer",ref.pointer(),"line",line(d),"col",col(d)));
                        } else if("CallExpr".equals(semanticValue.get("kind"))) ss.add(callStmt(name,semanticValue,line(d),col(d)));
                        else if("UnaryOperator".equals(semanticValue.get("kind")) && "*".equals(semanticValue.get("opcode"))) {
                            String pointer=declName(children(semanticValue).isEmpty()?Map.of():map(children(semanticValue).getFirst()));
                            if(pointer.isBlank())throw unsupported("dereference initializer requires a simple local pointer",semanticValue);
                            ss.add(Map.of("op","load","target",name,"pointer",pointer,"line",line(d),"col",col(d)));
                        } else { ExprText e=expr(value); ss.add(Map.of("op","assign","var",name,"expr",e.text,"line",line(d),"col",col(d))); }
                    }
                }
                return ss.isEmpty()?nextBlock:newBlock(ss,Map.of("kind","goto","target",nextBlock,"line",line(n),"col",col(n)));
            }
            if(k.equals("BinaryOperator") && "=".equals(n.get("opcode"))){
                List<Object> c=children(n);if(c.size()!=2)throw unsupported("unsupported assignment form",n);
                Map<String,Object> lhsNode=unwrapStructural(map(c.get(0))), rhsNode=unwrapStructural(map(c.get(1)));
                Map<String,Object> rhsSemantic=unwrapTransparent(rhsNode);
                Object stmt;
                if (isMemoryAccess(lhsNode)) {
                    MemoryRef ref = memoryRef(lhsNode);
                    List<Object> memoryOps = new ArrayList<>(ref.operations());
                    if (isMemoryAccess(rhsSemantic)) {
                        MemoryRef sourceRef = memoryRef(rhsSemantic); memoryOps.addAll(sourceRef.operations());
                        String temporary = "avntsd_memread_" + next;
                        memoryOps.add(Map.of("op","heap_load","target",temporary,"pointer",sourceRef.pointer(),"line",line(n),"col",col(n)));
                        memoryOps.add(Map.of("op","heap_store","pointer",ref.pointer(),"expr",temporary,"line",line(n),"col",col(n)));
                    } else {
                        memoryOps.add(Map.of("op","heap_store","pointer",ref.pointer(),"expr",expr(rhsNode).text,"line",line(n),"col",col(n)));
                    }
                    return newBlock(memoryOps,Map.of("kind","goto","target",nextBlock,"line",line(n),"col",col(n)));
                } else if("UnaryOperator".equals(lhsNode.get("kind")) && "*".equals(lhsNode.get("opcode"))) {
                    String pointer=declName(children(lhsNode).isEmpty()?Map.of():map(children(lhsNode).getFirst()));
                    if(pointer.isBlank())throw unsupported("store target must dereference a simple local pointer",lhsNode);
                    stmt=Map.of("op","store","pointer",pointer,"expr",expr(rhsNode).text,"line",line(n),"col",col(n));
                } else {
                    String lhs=declName(lhsNode);if(lhs.isBlank())throw unsupported("assignment target is not a simple local variable",n);
                    Map<String,Object> targetType=variableTypes.get(lhs);
                    boolean pointerTarget=targetType!=null && "pointer".equals(targetType.get("kind"));
                    if(pointerTarget) {
                        if("UnaryOperator".equals(rhsNode.get("kind")) && "&".equals(rhsNode.get("opcode"))) {
                            String location=declName(children(rhsNode).isEmpty()?Map.of():map(children(rhsNode).getFirst()));
                            if(location.isBlank())throw unsupported("address assignment must name a local scalar",rhsNode);
                            stmt=Map.of("op","address_of","pointer",lhs,"location",location,"line",line(n),"col",col(n));
                        } else {
                            String sourcePointer=declName(rhsNode);
                            if(sourcePointer.isBlank())throw unsupported("pointer assignment must be &local or another local pointer",rhsNode);
                            stmt=Map.of("op","pointer_copy","pointer",lhs,"source",sourcePointer,"line",line(n),"col",col(n));
                        }
                    } else if (isMemoryAccess(rhsSemantic)) {
                        MemoryRef ref = memoryRef(rhsSemantic);
                        List<Object> memoryOps = new ArrayList<>(ref.operations());
                        memoryOps.add(Map.of("op","heap_load","target",lhs,"pointer",ref.pointer(),"line",line(n),"col",col(n)));
                        return newBlock(memoryOps,Map.of("kind","goto","target",nextBlock,"line",line(n),"col",col(n)));
                    } else if("UnaryOperator".equals(rhsSemantic.get("kind")) && "*".equals(rhsSemantic.get("opcode"))) {
                        String pointer=declName(children(rhsSemantic).isEmpty()?Map.of():map(children(rhsSemantic).getFirst()));
                        if(pointer.isBlank())throw unsupported("load source must dereference a simple local pointer",rhsSemantic);
                        stmt=Map.of("op","load","target",lhs,"pointer",pointer,"line",line(n),"col",col(n));
                    } else if("CallExpr".equals(rhsSemantic.get("kind"))) stmt=callStmt(lhs,rhsSemantic,line(n),col(n));
                    else stmt=Map.of("op","assign","var",lhs,"expr",expr(rhsNode).text,"line",line(n),"col",col(n));
                }
                return newBlock(List.of(stmt),Map.of("kind","goto","target",nextBlock,"line",line(n),"col",col(n)));
            }
            if (k.equals("CXXDeleteExpr")) {
                if (Boolean.TRUE.equals(n.get("isArray"))) throw unsupported("delete[] is outside the current allocation profile",n);
                List<Object> operands=children(n);
                if (operands.isEmpty()) throw unsupported("delete expression has no operand",n);
                Map<String,Object> operand=unwrapTransparent(map(operands.getFirst()));
                String pointer=declName(operand);
                if(pointer.isBlank()) throw unsupported("delete operand must be a named pointer in the current lifetime profile",n);
                String deletedType=str(map(operand.get("type")).get("qualType")).replaceAll("\\*+$", "").trim();
                if (nonTrivialLifetimeTypes.contains(deletedType) || (!integralType(deletedType) && !trivialLifetimeTypes.contains(deletedType))) throw unsupported("delete of type '"+deletedType+"' lacks a proven trivial constructor/destructor profile",n);
                if (!integralType(deletedType) && !finalTypes.contains(deletedType)) throw unsupported("delete of non-final record type '"+deletedType+"' requires dynamic-type and virtual-destructor analysis",n);
                return newBlock(List.of(Map.of("op","deallocate","pointer",pointer,"line",line(n),"col",col(n))),Map.of("kind","goto","target",nextBlock,"line",line(n),"col",col(n)));
            }
            if(k.equals("CallExpr")) return newBlock(List.of(callStmt(null,n,line(n),col(n))),
                    Map.of("kind","goto","target",nextBlock,"line",line(n),"col",col(n)));
            if(k.equals("NullStmt"))return nextBlock;
            throw unsupported("statement kind '"+k+"' is outside the supported Clang source-lowering subset",n);
        }
        String compileFor(Map<String,Object> n,String nextBlock){
            List<Object> c=children(n);
            if(c.size()!=5) throw unsupported("malformed for statement",n);
            Map<String,Object> init=nullableMap(c.get(0));
            Map<String,Object> cond=nullableMap(c.get(2));
            Map<String,Object> inc=nullableMap(c.get(3));
            Object bodyNode=c.get(4);
            String condition=cond==null?"1":expr(cond).text;
            String header=newBlock(List.of(),Map.of("kind","pending"));
            String increment=header;
            if(inc!=null){
                Map<String,Object> update=forIncrement(inc);
                increment=newBlock(List.of(update),Map.of("kind","goto","target",header,"line",line(inc),"col",col(inc)));
            }
            String body=compileBody(bodyNode,increment);
            blocks.get(header).put("term",Map.of("kind","branch","cond",condition,"then",body,"else",nextBlock,"line",line(n),"col",col(n)));
            return init==null?header:compileStmt(init,header);
        }
        Map<String,Object> nullableMap(Object o){return o instanceof Map<?,?>?map(o):null;}
        Map<String,Object> forIncrement(Map<String,Object> n){
            String kind=str(n.get("kind"));
            if("UnaryOperator".equals(kind) && Set.of("++","--").contains(str(n.get("opcode")))){
                List<Object> c=children(n); if(c.size()!=1) throw unsupported("unsupported for-loop increment",n);
                String variable=declName(map(c.get(0))); if(variable.isBlank()) throw unsupported("for-loop increment must target a simple local variable",n);
                String delta="++".equals(n.get("opcode"))?"1":"-1";
                return Map.of("op","assign","var",variable,"expr",variable+(delta.equals("1")?" + 1":" - 1"),"line",line(n),"col",col(n));
            }
            if("BinaryOperator".equals(kind) && "=".equals(n.get("opcode"))){
                List<Object> c=children(n); if(c.size()!=2) throw unsupported("unsupported for-loop assignment increment",n);
                String variable=declName(map(c.get(0))); if(variable.isBlank()) throw unsupported("for-loop increment target must be a simple local variable",n);
                return Map.of("op","assign","var",variable,"expr",expr(map(c.get(1))).text,"line",line(n),"col",col(n));
            }
            throw unsupported("for-loop increment form is not supported: "+kind,n);
        }
        String compileBody(Object o,String cont){Map<String,Object> n=map(o);return n.get("kind").equals("CompoundStmt")?compileSeq(children(n),cont):compileStmt(n,cont);}
        String newBlock(List<Object> stmts,Map<String,Object> term){String id="b"+(next++);Map<String,Object>b=new LinkedHashMap<>();b.put("id",id);b.put("stmts",stmts);b.put("term",term);blocks.put(id,b);return id;}
        record ExprText(String text){}
        Map<String,Object> unwrapStructural(Map<String,Object> n) {
            String kind = str(n.get("kind"));
            if (Set.of("ParenExpr","ExprWithCleanups","MaterializeTemporaryExpr","ConstantExpr","FullExpr").contains(kind)) {
                List<Object> c = children(n);
                if (c.size() == 1) return unwrapStructural(map(c.getFirst()));
            }
            return n;
        }
        Map<String,Object> unwrapTransparent(Map<String,Object> n) {
            String kind = str(n.get("kind"));
            if (Set.of("ImplicitCastExpr","ParenExpr","ExprWithCleanups","MaterializeTemporaryExpr").contains(kind)) {
                List<Object> c = children(n);
                if (c.size() == 1) return unwrapTransparent(map(c.getFirst()));
            }
            return n;
        }
        ExprText expr(Map<String,Object> n){
            try { return new ExprText(Expr.show(astExpression(n))); }
            catch (Unsupported unsupported) { throw unsupported; }
            catch (RuntimeException failure) { throw unsupported("expression is not supported by the typed expression lowering: "+failure.getMessage(),n); }
        }
        Expr astExpression(Map<String,Object> raw) {
            Map<String,Object> n=raw; String kind=str(n.get("kind")); List<Object> c=children(n);
            if (Set.of("ParenExpr","ExprWithCleanups","MaterializeTemporaryExpr","ConstantExpr","FullExpr").contains(kind)) {
                if(c.size()!=1) throw unsupported("malformed transparent expression wrapper",n);
                return astExpression(map(c.getFirst()));
            }
            if (kind.equals("ImplicitCastExpr")) {
                if(c.size()!=1) throw unsupported("malformed implicit cast",n);
                Expr value=astExpression(map(c.getFirst())); String castKind=str(n.get("castKind"));
                if (Set.of("LValueToRValue","NoOp","FunctionToPointerDecay").contains(castKind)) return value;
                if (Set.of("IntegralCast","IntegralPromotion","IntegralToBoolean","BooleanToSignedIntegral","BooleanToUnsignedIntegral").contains(castKind)) {
                    String target=str(map(n.get("type")).get("qualType"));
                    if(!integralType(target)) throw unsupported("implicit cast target is outside the integral profile: "+target,n);
                    return new com.avntsd.expr.Expr.Cast(normalizeIntegralSpelling(target),value);
                }
                throw unsupported("implicit cast kind '"+castKind+"' is outside the current semantic profile",n);
            }
            if (Set.of("CStyleCastExpr","CXXStaticCastExpr","CXXFunctionalCastExpr").contains(kind)) {
                if(c.size()!=1) throw unsupported("cast expression has unsupported operand structure",n);
                String target=str(map(n.get("type")).get("qualType"));
                if(!integralType(target)) throw unsupported("explicit cast target is outside the integral profile: "+target,n);
                return new com.avntsd.expr.Expr.Cast(normalizeIntegralSpelling(target),astExpression(map(c.getFirst())));
            }
            if (kind.equals("DeclRefExpr")) {
                String name=str(map(n.get("referencedDecl")).get("name"));
                if(name.isBlank()) throw unsupported("unresolved declaration reference",n);
                return new com.avntsd.expr.Expr.Var(name);
            }
            if (kind.equals("IntegerLiteral")) {
                String value=str(n.get("value"));
                try { return new com.avntsd.expr.Expr.Num(Long.parseLong(value)); }
                catch(NumberFormatException ex) { throw unsupported("integer literal exceeds the current signed-64 expression carrier",n); }
            }
            if (kind.equals("CXXBoolLiteralExpr")) return new com.avntsd.expr.Expr.Num(Boolean.TRUE.equals(n.get("value"))?1:0);
            if (kind.equals("BinaryOperator")) {
                if(c.size()!=2) throw unsupported("binary operator has unsupported operand count",n);
                String op=str(n.get("opcode"));
                if(!Set.of("+","-","*","<","<=",">",">=","==","!=","&&","||").contains(op))
                    throw unsupported("binary operator '"+op+"' is outside the current expression profile",n);
                return new com.avntsd.expr.Expr.Bin(op,astExpression(map(c.get(0))),astExpression(map(c.get(1))));
            }
            if (kind.equals("UnaryOperator")) {
                if(c.size()!=1) throw unsupported("unary operator has unsupported operand count",n);
                String op=str(n.get("opcode"));
                if(op.equals("+")) return astExpression(map(c.get(0)));
                if(!Set.of("-","!").contains(op)) throw unsupported("unary operator '"+op+"' is outside the current expression profile",n);
                return new com.avntsd.expr.Expr.Un(op,astExpression(map(c.get(0))));
            }
            throw unsupported("AST expression kind '"+kind+"' is outside the current expression profile",n);
        }
        String normalizeIntegralSpelling(String raw) {
            String t=raw.replaceAll("\\b(const|volatile)\\b","").trim().replaceAll("\\s+"," ");
            return t.replaceAll("^signed$","int").replaceAll("^unsigned$","unsigned int");
        }

        record MemoryRef(List<Object> operations, String pointer) {}
        boolean isMemoryAccess(Map<String,Object> node) { String k=str(node.get("kind")); return k.equals("MemberExpr") || k.equals("ArraySubscriptExpr"); }
        MemoryRef memoryRef(Map<String,Object> node) {
            String kind=str(node.get("kind"));
            if (kind.equals("MemberExpr")) {
                List<Object> c=children(node); if(c.isEmpty()) throw unsupported("member expression has no base",node);
                Map<String,Object> base=unwrapTransparent(map(c.getFirst()));
                String source; List<Object> ops=new ArrayList<>();
                String baseName=declName(base);
                String baseType=str(map(base.get("type")).get("qualType"));
                if (isMemoryAccess(base)) {
                    MemoryRef parent=memoryRef(base); ops.addAll(parent.operations()); source=parent.pointer();
                } else if(pointerType(baseType)) { source=baseName; if(source.isBlank()) throw unsupported("member base pointer must be a named local",base); }
                else {
                    if(baseName.isBlank()) throw unsupported("member base object must be a named local or a previously lowered subobject",base);
                    source="avntsd_obj_"+next++;
                    ops.add(Map.of("op","heap_address","pointer",source,"object",baseName,"line",line(node),"col",col(node)));
                }
                String derived="avntsd_field_"+next++;
                String recordType=baseType.replaceAll("\\*+$", "").trim();
                boolean unionMember=unionTypes.contains(recordType);
                ops.add(Map.of("op","heap_field","pointer",derived,"source",source,"field",str(node.get("name")),"unionMember",unionMember,"line",line(node),"col",col(node)));
                return new MemoryRef(ops,derived);
            }
            if (kind.equals("ArraySubscriptExpr")) {
                List<Object> c=children(node); if(c.size()<2) throw unsupported("array subscript has malformed operands",node);
                Map<String,Object> base=unwrapTransparent(map(c.get(0))), idx=unwrapTransparent(map(c.get(1)));
                MemoryRef baseRef=null; String source; List<Object> ops=new ArrayList<>();
                if(isMemoryAccess(base)) { baseRef=memoryRef(base); ops.addAll(baseRef.operations()); source=baseRef.pointer(); }
                else {
                    String baseName=declName(base), baseType=str(map(base.get("type")).get("qualType"));
                    if(pointerType(baseType)) { source=baseName; if(source.isBlank()) throw unsupported("array base pointer must be a named local",base); }
                    else { if(baseName.isBlank()) throw unsupported("array base must be a named local object or pointer",base); source="avntsd_array_"+next++; ops.add(Map.of("op","heap_address","pointer",source,"object",baseName,"line",line(node),"col",col(node))); }
                }
                Integer constant=null;
                if("IntegerLiteral".equals(idx.get("kind"))) { Object v=idx.get("value"); try { constant=Integer.valueOf(String.valueOf(v)); } catch(NumberFormatException ignored) {} }
                boolean boundsProven=false;
                if (!pointerType(str(map(base.get("type")).get("qualType")))) {
                    String arrayType=str(map(base.get("type")).get("qualType"));
                    java.util.regex.Matcher extent=java.util.regex.Pattern.compile("\\[(\\d+)\\]").matcher(arrayType);
                    if (constant!=null && extent.find()) {
                        int length=Integer.parseInt(extent.group(1));
                        if(constant<0 || constant>=length) throw unsupported("constant array index "+constant+" is outside known extent [0, "+length+")",node);
                        boundsProven=true;
                    }
                }
                String derived="avntsd_index_"+next++;
                Map<String,Object> op=new LinkedHashMap<>(); op.put("op","heap_index"); op.put("pointer",derived); op.put("source",source); if(constant!=null)op.put("index",constant); op.put("boundsProven",boundsProven); op.put("line",line(node)); op.put("col",col(node)); ops.add(op);
                return new MemoryRef(ops,derived);
            }
            throw unsupported("expression is not a supported field or array access",node);
        }

        Map<String,Object> callStmt(String target,Map<String,Object> call,int ln,int column){List<Object> c=children(call);if(c.isEmpty())throw unsupported("call expression has no callee",call);Map<String,Object> calleeDecl=findReferencedDecl(map(c.get(0)));String callee=str(calleeDecl.get("name"));if(callee.isBlank())throw unsupported("indirect or unresolved call",call);String declId=str(calleeDecl.get("id"));String calleeSymbol=symbolsByDeclId.getOrDefault(declId, "");if("internal".equals(linkagesByDeclId.get(declId)))calleeSymbol="internal:"+path.toAbsolutePath().normalize()+"::"+calleeSymbol;List<String> args=new ArrayList<>();for(int i=1;i<c.size();i++){Map<String,Object> arg=map(c.get(i));String at=str(map(arg.get("type")).get("qualType"));if(!integralType(at) && !pointerType(at))throw unsupported("call argument has unsupported type '"+at+"'",arg);ExprText argument=expr(arg);if(pointerType(at) && !argument.text().matches("[A-Za-z_][A-Za-z0-9_]*"))throw unsupported("pointer call argument must be a named local pointer",arg);args.add(argument.text());}Map<String,Object> result=new LinkedHashMap<>();result.put("op","call");if(target!=null)result.put("var",target);result.put("callee",callee);if(!calleeSymbol.isBlank())result.put("calleeSymbol",calleeSymbol);result.put("args",args);result.put("line",ln);result.put("col",column);return result;}
        Map<String,Object> findReferencedDecl(Map<String,Object> n){if("DeclRefExpr".equals(n.get("kind"))){Map<String,Object> ref=map(n.get("referencedDecl"));if("FunctionDecl".equals(str(ref.get("kind"))))return ref;}for(Object x:children(n)){Map<String,Object> v=findReferencedDecl(map(x));if(!v.isEmpty())return v;}return Map.of();}
        String declName(Map<String,Object> n){if("DeclRefExpr".equals(n.get("kind")))return str(map(n.get("referencedDecl")).get("name"));if("ImplicitCastExpr".equals(n.get("kind"))||"ParenExpr".equals(n.get("kind"))){List<Object> c=children(n);return c.isEmpty()?"":declName(map(c.get(0)));}return "";}
        String slice(Map<String,Object> n){Map<String,Object> r=map(n.get("range"));Map<String,Object>b=map(r.get("begin")),e=map(r.get("end"));Object bo=b.get("offset"),eo=e.get("offset"),tl=e.get("tokLen");if(!(bo instanceof Number)||!(eo instanceof Number))return "";int a=((Number)bo).intValue(),z=((Number)eo).intValue()+ (tl instanceof Number?((Number)tl).intValue():1);if(a<0||z<a||z>src.length())return "";String s=src.substring(a,z).trim();return s.replaceAll("\\bstatic_cast<[^>]+>\\s*\\((.*)\\)","$1");}
        int line(Map<String,Object> n){Map<String,Object> l=map(n.get("loc"));if(l.get("line") instanceof Number x)return x.intValue();Map<String,Object> r=map(n.get("range"));Map<String,Object>b=map(r.get("begin"));if(b.get("line") instanceof Number x)return x.intValue();Object off=b.get("offset");if(off instanceof Number x){int end=Math.min(src.length(),x.intValue());return 1+(int)src.substring(0,end).chars().filter(c->c=='\n').count();}return 0;}
        int col(Map<String,Object> n){Map<String,Object> l=map(n.get("loc"));if(l.get("col") instanceof Number x)return x.intValue();Map<String,Object>b=map(map(n.get("range")).get("begin"));if(b.get("col") instanceof Number x)return x.intValue();Object off=b.get("offset");if(off instanceof Number x){int start=Math.max(0,Math.min(src.length(),x.intValue()));int prev=src.lastIndexOf('\n',Math.max(0,start-1));return start-prev;}return 0;}
        Map<String,Object> typeJson(String raw) {
            String normalized=raw.replaceAll("\\b(const|volatile)\\b", "").trim().replaceAll("\\s+", " ");
            Map<String,Object> result=new LinkedHashMap<>(); result.put("spelling",normalized);
            if(normalized.equals("void")) { result.put("kind","unknown"); result.put("bits",0); result.put("signed",false); return result; }
            if(pointerType(normalized)) { result.put("kind","pointer"); result.put("bits",0); result.put("signed",false); result.put("pointee",normalized.substring(0,normalized.lastIndexOf('*')).trim()); return result; }
            CppIntegerModel.IntegerType t=CppIntegerModel.lp64().resolve(normalized).orElseThrow(() -> new IllegalArgumentException("type is outside the LP64 semantic profile: "+raw));
            result.put("kind","integer"); result.put("bits",t.bits()); result.put("signed",t.signed()); return result;
        }
        boolean pointerType(String raw) {
            String t=raw.replaceAll("\\b(const|volatile)\\b", "").trim();
            return t.matches(".+\\*+");
        }
        boolean pointerToIntegralType(String raw) { return pointerType(raw) && integralType(raw.substring(0, raw.lastIndexOf('*')).trim()); }
        boolean aggregateOrArrayType(String raw) { String t=raw.trim(); return t.endsWith("]") || (!integralType(t) && !pointerType(t) && !t.contains("(") && !t.equals("void")); }
        boolean integralType(String raw){String t=raw.replaceAll("\\b(const|volatile)\\b", "").trim();return t.matches("(?:(?:signed|unsigned)\\s+)?(?:bool|char|short|int|long|wchar_t|char8_t|char16_t|char32_t)(?:\\s+(?:int|long)){0,2}") || t.matches("(?:unsigned|signed)\\s+(?:char|short|int|long(?:\\s+long)?)");}
        Unsupported unsupported(String m,Map<String,Object> n){return new Unsupported(m,line(n),1);}
    }
}
