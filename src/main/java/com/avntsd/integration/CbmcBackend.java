package com.avntsd.integration;

import com.avntsd.json.Json;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Optional process-isolated adapter for the upstream CBMC verifier. No CBMC code is vendored. */
public final class CbmcBackend {
    private CbmcBackend() {}

    public static final int MAX_OUTPUT_BYTES = 16 * 1024 * 1024;
    public enum Verdict { VERIFIED, VIOLATION, INCONCLUSIVE, ENGINE_ERROR }
    public record Result(Verdict verdict, Map<String,Object> report, int exitCode) {}

    public static Path resolveExecutable(String configured) throws IOException {
        if (configured == null || configured.isBlank()) configured = "cbmc";
        Path candidate = Path.of(configured);
        if (candidate.getNameCount() > 1 || configured.contains("/") || configured.contains("\\")) {
            Path absolute = candidate.toAbsolutePath().normalize();
            if (Files.isRegularFile(absolute) && Files.isExecutable(absolute)) return absolute;
            throw new IOException("CBMC executable is not an executable file: " + configured);
        }
        String path = System.getenv("PATH");
        if (path != null) for (String entry : path.split(java.io.File.pathSeparator)) {
            if (entry.isBlank()) continue;
            Path found = Path.of(entry).resolve(configured).toAbsolutePath().normalize();
            if (Files.isRegularFile(found) && Files.isExecutable(found)) return found;
        }
        throw new IOException("CBMC was not found on PATH; install CBMC or pass --cbmc <path>");
    }

    public static Result verify(List<Path> sources, String executable, long timeoutMs, int unwind,
                                List<Path> includeDirectories, List<String> defines,
                                String function, List<String> unwindSets) throws IOException, InterruptedException {
        if (sources == null || sources.isEmpty()) throw new IOException("at least one source file is required");
        List<Path> inputs = new ArrayList<>();
        for (Path source : sources) {
            Path input = source.toAbsolutePath().normalize();
            if (!Files.isRegularFile(input)) throw new IOException("source file does not exist or is not a regular file: " + input);
            inputs.add(input);
        }
        Path cbmc = resolveExecutable(executable);
        List<String> command = new ArrayList<>(List.of(cbmc.toString(), "--json-ui", "--bounds-check", "--pointer-check",
                "--signed-overflow-check", "--div-by-zero-check", "--memory-leak-check",
                "--pointer-overflow-check", "--undefined-shift-check", "--unwind", Integer.toString(unwind),
                "--unwinding-assertions"));
        for (Path include : includeDirectories) {
            Path normalized = include.toAbsolutePath().normalize();
            if (!Files.isDirectory(normalized)) throw new IOException("include directory does not exist: " + normalized);
            command.add("-I" + normalized);
        }
        for (String define : defines) {
            if (!define.matches("[A-Za-z_][A-Za-z0-9_]*(=.*)?")) throw new IOException("invalid macro definition: " + define);
            command.add("-D" + define);
        }
        for (String unwindSet : unwindSets) {
            if (!unwindSet.matches("[^:]+:[1-9][0-9]*")) throw new IOException("invalid unwind set: " + unwindSet);
            command.add("--unwindset"); command.add(unwindSet);
        }
        if (function != null && !function.isBlank()) {
            if (!function.matches("[A-Za-z_][A-Za-z0-9_:.$]*")) throw new IOException("invalid entry function name: " + function);
            command.add("--function"); command.add(function);
        }
        for (Path input : inputs) command.add(input.toString());
        long started = System.nanoTime();
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        Capture capture = new Capture(process);
        Thread reader = new Thread(capture, "avntsd-cbmc-output");
        reader.setDaemon(true);
        reader.start();
        boolean completed;
        try {
            completed = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            reader.interrupt();
            Thread.currentThread().interrupt();
            throw interrupted;
        }
        if (!completed) process.destroyForcibly();
        reader.join(Math.max(1000, Math.min(timeoutMs, 5000)));
        if (reader.isAlive()) {
            process.destroyForcibly();
            reader.interrupt();
        }
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (capture.failure != null) throw new IOException("failed while collecting CBMC output", capture.failure);
        if (capture.tooLarge) throw new IOException("CBMC output exceeded the 16 MiB safety limit");
        String raw = capture.text();
        int exit = completed && !process.isAlive() ? process.exitValue() : -1;
        Parsed parsed = parse(raw);
        Verdict verdict;
        if (!completed) verdict = Verdict.INCONCLUSIVE;
        else if (parsed.error || parsed.cproverStatus.equals("error")) verdict = Verdict.ENGINE_ERROR;
        else if (parsed.failed || parsed.cproverStatus.equals("failure")) verdict = Verdict.VIOLATION;
        else if (parsed.unknown || parsed.cproverStatus.equals("inconclusive")) verdict = Verdict.INCONCLUSIVE;
        else if (parsed.cproverStatus.equals("success") && !parsed.properties.isEmpty()
                && parsed.properties.stream().allMatch(p -> "SUCCESS".equals(p.get("status")) || "UNREACHABLE".equals(p.get("status"))))
            verdict = Verdict.VERIFIED;
        else verdict = Verdict.INCONCLUSIVE;

        Map<String,Object> report = new LinkedHashMap<>();
        report.put("schema", "avntsd-external-verification/1");
        report.put("tool", "avntSD");
        report.put("engine", "CBMC");
        report.put("engineExecutable", cbmc.toString());
        report.put("sources", inputs.stream().map(Path::toString).toList());
        Map<String,String> sourceHashes = new LinkedHashMap<>();
        for (Path input : inputs) sourceHashes.put(input.toString(), sha256File(input));
        report.put("sourceSha256", sourceHashes);
        report.put("verdict", verdict.name());
        report.put("exitCode", exit);
        report.put("elapsedMs", elapsed);
        report.put("timeoutMs", timeoutMs);
        report.put("unwindBound", unwind);
        report.put("unwindSets", unwindSets);
        report.put("entryFunction", function);
        report.put("includeDirectories", includeDirectories.stream().map(p -> p.toAbsolutePath().normalize().toString()).toList());
        report.put("defines", defines);
        report.put("command", command);
        report.put("properties", parsed.properties);
        report.put("cProverStatus", parsed.cproverStatus.isEmpty() ? null : parsed.cproverStatus);
        report.put("rawOutput", raw);
        report.put("limitations", List.of(
                "CBMC is an independent bounded model-checking backend; this result is not merged into avntSD's internal proof state.",
                "VERIFIED is limited by the selected unwind bounds and CBMC's supported language and model configuration.",
                "All listed translation units are passed to CBMC in one whole-program invocation.",
                "The source is passed to CBMC as a separate process; this adapter does not sandbox the verifier."));
        return new Result(verdict, report, exit);
    }

    private static String sha256File(Path file) throws IOException {
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) >= 0) digest.update(buffer, 0, n);
            }
            StringBuilder out = new StringBuilder();
            for (byte value : digest.digest()) out.append(String.format("%02x", value));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Parsed(String cproverStatus, boolean failed, boolean unknown, boolean error,
                          List<Map<String,Object>> properties) {}

    private static Parsed parse(String raw) {
        String overall = "";
        boolean failed = false, unknown = false, error = false;
        List<Map<String,Object>> properties = new ArrayList<>();
        try {
            Object root = Json.parse(raw);
            List<Map<String,Object>> objects = new ArrayList<>();
            collect(root, objects);
            for (Map<String,Object> object : objects) {
                Object status = object.get("cProverStatus");
                if (status instanceof String s) overall = s.toLowerCase(Locale.ROOT);
                if (object.containsKey("property") && object.containsKey("status")) {
                    Map<String,Object> item = new LinkedHashMap<>();
                    for (String key : List.of("property", "description", "status", "sourceLocation", "trace"))
                        if (object.containsKey(key)) item.put(key, object.get(key));
                    properties.add(item);
                    String state = String.valueOf(object.get("status")).toUpperCase(Locale.ROOT);
                    failed |= state.equals("FAILURE") || state.equals("FAIL");
                    unknown |= state.equals("UNKNOWN") || state.equals("NOT CHECKED") || state.equals("NOT_CHECKED");
                    error |= state.equals("ERROR");
                }
            }
        } catch (RuntimeException ignored) {
            unknown = true;
        }
        if (overall.equals("failure")) failed = true;
        if (overall.equals("inconclusive")) unknown = true;
        if (overall.equals("error")) error = true;
        return new Parsed(overall, failed, unknown, error, List.copyOf(properties));
    }

    @SuppressWarnings("unchecked")
    private static void collect(Object value, List<Map<String,Object>> out) {
        if (value instanceof Map<?,?> map) {
            Map<String,Object> typed = (Map<String,Object>) map;
            out.add(typed);
            for (Object child : typed.values()) collect(child, out);
        } else if (value instanceof List<?> list) {
            for (Object child : list) collect(child, out);
        }
    }

    private static final class Capture implements Runnable {
        private final Process process;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private volatile Throwable failure;
        private volatile boolean tooLarge;
        Capture(Process process) { this.process = process; }
        @Override public void run() {
            try (InputStream in = process.getInputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) >= 0) {
                    synchronized (bytes) {
                        if (bytes.size() + n > MAX_OUTPUT_BYTES) {
                            tooLarge = true;
                            process.destroyForcibly();
                            return;
                        }
                        bytes.write(buffer, 0, n);
                    }
                }
            } catch (Throwable t) { failure = t; }
        }
        String text() { synchronized (bytes) { return bytes.toString(StandardCharsets.UTF_8); } }
    }
}
