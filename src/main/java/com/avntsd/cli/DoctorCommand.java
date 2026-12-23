package com.avntsd.cli;

import com.avntsd.engine.Engine;
import com.avntsd.json.Json;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Checks the local toolchain (Java, Clang, Z3, CBMC, Python) without analyzing a project. */
final class DoctorCommand implements Command {
    @Override public String name() { return "doctor"; }

    @Override
    public String help() {
        return """
                avntsd doctor [--format text|json] [--clang <path>] [--solver <path>]
                Inspect Java, javac, Clang, Z3, Python and host platform availability.
                Environment readiness is not a project-security certification.
                """;
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out(), context.err());
    }


    private static int run(List<String> rest, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--format", "--clang", "--solver"), Set.of());
        if (!o.pos.isEmpty()) throw new UsageException("doctor takes options only");
        String format = o.flags.getOrDefault("--format", "text");
        if (!format.equals("text") && !format.equals("json")) throw new UsageException("doctor --format must be text or json");

        int javaFeature = Runtime.version().feature();
        boolean javaOk = javaFeature >= 21;
        String javac = ProcessProbe.probe(List.of("javac", "-version"));
        String clangCommand = o.flags.getOrDefault("--clang", "clang++");
        String clangVersion = ProcessProbe.probe(List.of(clangCommand, "--version"));
        boolean clangOk = clangVersion != null;
        String solverCommand = o.flags.getOrDefault("--solver", "z3");
        String solverVersion = ProcessProbe.probe(List.of(solverCommand, "-version"));
        if (solverVersion == null && !o.flags.containsKey("--solver") && Files.isExecutable(Path.of("bin/z3-native"))) {
            solverCommand = "bin/z3-native";
            solverVersion = ProcessProbe.probe(List.of("./" + solverCommand, "-version"));
        }
        boolean solverOk = solverVersion != null;
        String cbmcVersion = ProcessProbe.probe(List.of("cbmc", "--version"));
        boolean cbmcOk = cbmcVersion != null;
        String python = ProcessProbe.probe(List.of("python3", "--version"));
        boolean pythonOk = python != null;
        String state = !javaOk || !clangOk ? "BLOCKED" : (solverOk ? "READY" : "PARTIAL");

        Map<String, Object> checks = new LinkedHashMap<>();
        checks.put("java", Map.of("ok", javaOk, "version", Runtime.version().toString(), "required", ">=21"));
        checks.put("javac", Map.of("ok", javac != null, "version", javac == null ? "unavailable" : javac.strip()));
        checks.put("clang", Map.of("ok", clangOk, "command", clangCommand, "version", clangVersion == null ? "unavailable" : ProcessProbe.firstLine(clangVersion)));
        checks.put("z3", Map.of("ok", solverOk, "command", solverCommand, "version", solverVersion == null ? "unavailable" : ProcessProbe.firstLine(solverVersion),
                "requiredFor", "symbolic verification; not required for non-symbolic scan"));
        checks.put("cbmc", Map.of("ok", cbmcOk, "version", cbmcOk ? ProcessProbe.firstLine(cbmcVersion) : "unavailable",
                "requiredFor", "optional bounded C/C++ model checking via verify-cbmc"));
        checks.put("python", Map.of("ok", pythonOk, "version", pythonOk ? ProcessProbe.firstLine(python) : "unavailable",
                "requiredFor", "bin/z3-native and selected replay/helper paths"));
        checks.put("platform", Map.of("os", System.getProperty("os.name", "unknown"),
                "architecture", System.getProperty("os.arch", "unknown"), "typedTargetProfile", "LP64"));

        if (format.equals("json")) {
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("schema", "avntsd-doctor/1");
            report.put("tool", "avntSD");
            report.put("version", Engine.VERSION);
            report.put("status", state);
            report.put("checks", checks);
            out.println(Json.write(report, true));
        } else {
            out.println("avntSD environment check - " + state);
            out.println("JAVA   " + (javaOk ? "PASS" : "FAIL") + "  runtime " + Runtime.version() + " (requires 21+)");
            out.println("JAVAC  " + (javac != null ? "PASS" : "WARN") + "  " + (javac == null ? "not found" : javac.strip()));
            out.println("CLANG  " + (clangOk ? "PASS" : "FAIL") + "  " + clangCommand + (clangOk ? " - " + ProcessProbe.firstLine(clangVersion) : " not found"));
            out.println("Z3     " + (solverOk ? "PASS" : "OPTIONAL") + "  " + solverCommand + (solverOk ? " - " + ProcessProbe.firstLine(solverVersion) : " unavailable; symbolic verification will be inconclusive"));
            out.println("CBMC   " + (cbmcOk ? "AVAILABLE" : "OPTIONAL") + "  " + (cbmcOk ? ProcessProbe.firstLine(cbmcVersion) : "not found; external bounded model checking unavailable"));
            out.println("PYTHON " + (pythonOk ? "AVAILABLE" : "OPTIONAL") + "  " + (pythonOk ? ProcessProbe.firstLine(python) : "not found; native helper paths may be unavailable"));
            out.println("HOST   " + System.getProperty("os.name", "unknown") + " / " + System.getProperty("os.arch", "unknown") + "  typed source model: LP64");
            out.println("Scope: environment checks only; Clang additionally verifies LP64 compatibility per source project.");
        }
        return javaOk && clangOk ? 0 : 1;
    }
}
