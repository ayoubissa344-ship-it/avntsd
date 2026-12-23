package com.avntsd.architecture;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Executable definition of the avntSD layer model.
 *
 * <p>The rules read the production sources and report every dependency that points against the
 * layer direction. They are independent of any test framework so that the same check runs from
 * Maven (via {@code ArchitectureTest}) and from {@code scripts/test-architecture.sh}.
 *
 * <p>Layers are listed from the lowest to the highest. A package may reference its own package and
 * packages of strictly lower layers; a reference to the same layer or a higher layer is a violation.
 */
public final class ArchitectureRules {
    /** Root of the product namespace. */
    static final String ROOT = "com.avntsd";

    /** Layers from lowest to highest; each entry lists the packages of that layer. */
    static final List<Layer> LAYERS = List.of(
        new Layer("foundation", List.of("diag", "expr", "json", "lang", "util")),
        new Layer("infrastructure", List.of("integration", "ir", "registry", "rules", "solver")),
        new Layer("semantics", List.of("semantic")),
        new Layer("analysis", List.of("analysis")),
        new Layer("orchestration", List.of("engine", "symbolic")),
        new Layer("presentation", List.of("report", "web")),
        new Layer("entry-point", List.of("cli")));

    /**
     * Implementations that other packages must reach through their interface and registry only.
     * Key: simple name of the implementation; value: the only package allowed to reference it.
     */
    static final Map<String, String> IMPLEMENTATION_OWNERS = Map.of(
        "Z3Solver", "solver",
        "ClangFrontend", "ir",
        "ClangSourceFrontend", "ir");

    /** Package prefixes that production code may import besides the product itself. */
    static final List<String> ALLOWED_EXTERNAL_PREFIXES = List.of("java.", "javax.", "com.sun.net.httpserver.");

    /** Upper bound for the size of one production source file, in lines. */
    static final int MAX_SOURCE_LINES = 1000;

    /** Upper bound for the process entry point, which must stay a thin launcher. */
    static final int MAX_ENTRY_POINT_LINES = 60;

    private static final Pattern PACKAGE_DECL = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern IMPORT_DECL =
        Pattern.compile("^\\s*import\\s+(static\\s+)?([\\w.]+?)(\\.\\*)?\\s*;", Pattern.MULTILINE);
    private static final Pattern QUALIFIED_REFERENCE =
        Pattern.compile("(?<![\\w.])com\\.avntsd\\.([a-z][a-z0-9]*)\\.([A-Z]\\w*)");

    private ArchitectureRules() {}

    /** One named layer and the packages that belong to it. */
    record Layer(String name, List<String> packages) {}

    /** A dependency found in the sources: {@code from} references class {@code simpleName} of {@code to}. */
    private record Edge(String from, String to, String simpleName, String file, int line, String how) {}

    /** Checks the production sources below {@code sourceRoot} and returns every violation, sorted. */
    public static List<String> check(Path sourceRoot) throws IOException {
        List<String> violations = new ArrayList<>();
        Map<String, Integer> layerOf = layerIndex();
        List<Edge> edges = new ArrayList<>();
        Set<String> existingPackages = new TreeSet<>();

        List<Path> files;
        try (Stream<Path> walk = Files.walk(sourceRoot)) {
            files = walk.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        for (Path file : files) {
            String relative = sourceRoot.relativize(file).toString().replace('\\', '/');
            String raw = Files.readString(file, StandardCharsets.UTF_8);
            long lines = raw.lines().count();
            if (lines > MAX_SOURCE_LINES)
                violations.add(relative + ": " + lines + " lines exceed the limit of " + MAX_SOURCE_LINES
                        + "; split the class by responsibility");
            if (relative.equals("com/avntsd/cli/Main.java") && lines > MAX_ENTRY_POINT_LINES)
                violations.add(relative + ": the entry point has " + lines + " lines (limit " + MAX_ENTRY_POINT_LINES
                        + "); command logic belongs in a Command implementation");

            String code = stripCommentsAndLiterals(raw);
            Matcher pm = PACKAGE_DECL.matcher(code);
            if (!pm.find()) { violations.add(relative + ": missing package declaration"); continue; }
            String declared = pm.group(1);
            if (!declared.startsWith(ROOT + ".")) {
                violations.add(relative + ": package '" + declared + "' is outside " + ROOT);
                continue;
            }
            String own = declared.substring(ROOT.length() + 1).split("\\.")[0];
            existingPackages.add(own);
            if (!layerOf.containsKey(own))
                violations.add(relative + ": package '" + own + "' is not assigned to a layer; add it to ArchitectureRules.LAYERS");

            Matcher im = IMPORT_DECL.matcher(code);
            while (im.find()) {
                String target = im.group(2);
                boolean wildcard = im.group(3) != null;
                int line = lineOf(code, im.start(2));
                if (target.startsWith(ROOT + ".")) {
                    String[] parts = target.substring(ROOT.length() + 1).split("\\.");
                    String pkg = parts[0];
                    String simple = wildcard ? "*" : parts[parts.length - 1];
                    edges.add(new Edge(own, pkg, simple, relative, line, "imports " + target + (wildcard ? ".*" : "")));
                } else if (ALLOWED_EXTERNAL_PREFIXES.stream().noneMatch(target::startsWith)) {
                    violations.add(relative + ":" + line + ": imports third-party '" + target
                            + "'; production code is limited to the JDK");
                }
            }
            String withoutImports = IMPORT_DECL.matcher(PACKAGE_DECL.matcher(code).replaceAll("")).replaceAll("");
            Matcher qm = QUALIFIED_REFERENCE.matcher(withoutImports);
            while (qm.find())
                edges.add(new Edge(own, qm.group(1), qm.group(2), relative, lineOf(withoutImports, qm.start()),
                        "references " + ROOT + "." + qm.group(1) + "." + qm.group(2)));
        }

        for (String modelled : layerOf.keySet())
            if (!existingPackages.contains(modelled))
                violations.add("layer model lists package '" + modelled + "' that has no sources; remove the stale entry");

        Map<String, Set<String>> graph = new TreeMap<>();
        for (Edge e : edges) {
            if (e.from().equals(e.to())) continue;
            Integer fromLayer = layerOf.get(e.from()), toLayer = layerOf.get(e.to());
            if (toLayer == null) {
                violations.add(e.file() + ":" + e.line() + ": " + e.how() + ", but package '" + e.to() + "' is not in the layer model");
                continue;
            }
            if (fromLayer != null && toLayer >= fromLayer)
                violations.add(e.file() + ":" + e.line() + ": " + e.how() + ": '" + e.from() + "' (layer "
                        + LAYERS.get(fromLayer).name() + ") must not depend on '" + e.to() + "' (layer "
                        + LAYERS.get(toLayer).name() + ")");
            graph.computeIfAbsent(e.from(), k -> new TreeSet<>()).add(e.to());
        }
        for (Edge e : edges) {
            String owner = IMPLEMENTATION_OWNERS.get(e.simpleName());
            if (owner != null && e.to().equals(owner) && !e.from().equals(owner))
                violations.add(e.file() + ":" + e.line() + ": " + e.how() + ": '" + e.simpleName()
                        + "' is an implementation detail of '" + owner + "'; use its interface and registry");
        }
        violations.addAll(cycles(graph));
        Collections.sort(violations);
        return violations;
    }

    /** Position of each package in the layer model, lowest layer first. */
    static Map<String, Integer> layerIndex() {
        Map<String, Integer> index = new LinkedHashMap<>();
        for (int i = 0; i < LAYERS.size(); i++)
            for (String pkg : LAYERS.get(i).packages())
                if (index.put(pkg, i) != null) throw new IllegalStateException("package in two layers: " + pkg);
        return index;
    }

    private static List<String> cycles(Map<String, Set<String>> graph) {
        List<String> found = new ArrayList<>();
        Set<String> done = new LinkedHashSet<>();
        for (String start : graph.keySet()) walk(start, graph, new ArrayList<>(), done, found);
        return found;
    }

    private static void walk(String node, Map<String, Set<String>> graph, List<String> stack,
                             Set<String> done, List<String> found) {
        int at = stack.indexOf(node);
        if (at >= 0) {
            List<String> cycle = new ArrayList<>(stack.subList(at, stack.size()));
            cycle.add(node);
            found.add("package dependency cycle: " + String.join(" -> ", cycle));
            return;
        }
        if (!done.add(node)) return;
        stack.add(node);
        for (String next : graph.getOrDefault(node, Set.of())) walk(next, graph, stack, done, found);
        stack.removeLast();
    }

    private static int lineOf(String text, int offset) {
        int line = 1;
        for (int i = 0; i < offset && i < text.length(); i++) if (text.charAt(i) == '\n') line++;
        return line;
    }

    /**
     * Blanks comments, string literals, text blocks and character literals while keeping every
     * newline, so that package names inside help text or documentation are never mistaken for code.
     */
    static String stripCommentsAndLiterals(String s) {
        StringBuilder out = new StringBuilder(s.length());
        int i = 0, n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            char d = i + 1 < n ? s.charAt(i + 1) : '\0';
            if (c == '/' && d == '/') {
                while (i < n && s.charAt(i) != '\n') { out.append(' '); i++; }
            } else if (c == '/' && d == '*') {
                out.append("  "); i += 2;
                while (i < n && !(s.charAt(i) == '*' && i + 1 < n && s.charAt(i + 1) == '/')) {
                    out.append(s.charAt(i) == '\n' ? '\n' : ' '); i++;
                }
                if (i < n) { out.append("  "); i += 2; }
            } else if (c == '"' && s.startsWith("\"\"\"", i)) {
                out.append("   "); i += 3;
                while (i < n && !s.startsWith("\"\"\"", i)) {
                    if (s.charAt(i) == '\\' && i + 1 < n) { out.append("  "); i += 2; continue; }
                    out.append(s.charAt(i) == '\n' ? '\n' : ' '); i++;
                }
                if (i < n) { out.append("   "); i += 3; }
            } else if (c == '"' || c == '\'') {
                out.append(' '); i++;
                while (i < n && s.charAt(i) != c && s.charAt(i) != '\n') {
                    if (s.charAt(i) == '\\' && i + 1 < n) { out.append("  "); i += 2; continue; }
                    out.append(' '); i++;
                }
                if (i < n && s.charAt(i) == c) { out.append(' '); i++; }
            } else {
                out.append(c); i++;
            }
        }
        return out.toString();
    }
}
