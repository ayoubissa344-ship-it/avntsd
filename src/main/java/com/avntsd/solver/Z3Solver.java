package com.avntsd.solver;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/** {@link SolverBackend} that drives a Z3 executable over the stable SMT-LIB2 stdin protocol. */
public final class Z3Solver implements SolverBackend {
    private final String executable;
    private final long timeoutMs;

    /** Creates a backend for one Z3 executable and per-query timeout. */
    public Z3Solver(String executable, long timeoutMs) {
        this.executable = java.util.Objects.requireNonNull(executable, "executable");
        this.timeoutMs = timeoutMs;
    }

    @Override public String id() { return "z3"; }
    @Override public long timeoutMs() { return timeoutMs; }
    private static final Map<String, String> VERSION_CACHE = new ConcurrentHashMap<>();
    private static final int MAX_SOLVER_OUTPUT_BYTES = 8 * 1024 * 1024;
    private static final int MAX_SOLVER_INPUT_BYTES = 16 * 1024 * 1024;
    @Override
    public SolverResult check(Set<String> variables, String assertion, boolean fetchModel) {
        long start = System.nanoTime();
        String version = version(executable);
        StringBuilder base = new StringBuilder();
        base.append("(set-option :produce-models true)\n");
        for (String v : new TreeSet<>(variables))
            base.append("(declare-const ").append(SmtLib.symbol(v)).append(" Int)\n");
        base.append("(assert ").append(assertion).append(")\n(check-sat)\n");

        ProcessResult first = run(executable, base.toString(), timeoutMs);
        long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
        if (first.status != SolverStatus.SAT || !fetchModel)
            return new SolverResult(first.status, null, first.output, elapsed, version);

        ProcessResult withModel = run(executable, base + "(get-model)\n", timeoutMs);
        elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
        if (withModel.status != SolverStatus.SAT)
            return new SolverResult(withModel.status, null, withModel.output, elapsed, version);
        return new SolverResult(SolverStatus.SAT, withModel.output, withModel.output, elapsed, version);
    }

    /** Execute a complete caller-authored SMT-LIB2 script without forcing Int declarations.
     * Used by typed theories such as QF_BV. The script must include check-sat.
     */
    @Override
    public SolverResult checkScript(String smtLib) {
        long start = System.nanoTime();
        String version = version(executable);
        ProcessResult result = run(executable, smtLib, timeoutMs);
        long elapsed = Duration.ofNanos(System.nanoTime() - start).toMillis();
        String model = null;
        if (result.status() == SolverStatus.SAT) {
            String output = result.output();
            int firstLine = output.indexOf('\n');
            model = firstLine >= 0 ? output.substring(firstLine + 1).strip() : output;
        }
        return new SolverResult(result.status(), model, result.output(), elapsed, version);
    }

    private record ProcessResult(SolverStatus status, String output) {}

    private static ProcessResult run(String executable, String input, long timeoutMs) {
        if (input.getBytes(StandardCharsets.UTF_8).length > MAX_SOLVER_INPUT_BYTES)
            return new ProcessResult(SolverStatus.ERROR, "SMT-LIB input exceeded the " + MAX_SOLVER_INPUT_BYTES + " byte safety limit");
        Process p;
        try {
            p = new ProcessBuilder(executable, "-smt2", "-in").redirectErrorStream(true).start();
        } catch (IOException e) {
            return new ProcessResult(SolverStatus.UNAVAILABLE, e.getMessage());
        }
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        AtomicReference<String> ioError = new AtomicReference<>();
        Thread reader = Thread.ofVirtual().start(() -> {
            try (InputStream stream = p.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = stream.read(buffer)) != -1) {
                    if (captured.size() + count > MAX_SOLVER_OUTPUT_BYTES) {
                        ioError.compareAndSet(null, "solver output exceeded the " + MAX_SOLVER_OUTPUT_BYTES + " byte safety limit");
                        p.descendants().forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) {} });
                        p.destroyForcibly();
                        return;
                    }
                    captured.write(buffer, 0, count);
                }
            } catch (IOException e) { ioError.compareAndSet(null, "failed to read solver output: " + e.getMessage()); }
        });
        Thread writer = Thread.ofVirtual().start(() -> {
            try (Writer w = new OutputStreamWriter(p.getOutputStream(), StandardCharsets.UTF_8)) {
                w.write(input); w.flush();
            } catch (IOException e) { ioError.set("failed to write SMT-LIB input: " + e.getMessage()); }
        });
        try {
            if (!p.waitFor(Math.max(1, timeoutMs) + 250, TimeUnit.MILLISECONDS)) {
                p.descendants().forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) {} });
                p.destroyForcibly(); p.waitFor(250, TimeUnit.MILLISECONDS); writer.join(250); reader.join(250);
                return new ProcessResult(SolverStatus.TIMEOUT, "process exceeded host timeout of " + timeoutMs + " ms");
            }
            writer.join(1000); reader.join(1000);
            String output = captured.toString(StandardCharsets.UTF_8);
            if (ioError.get() != null) return new ProcessResult(SolverStatus.ERROR, ioError.get());
            SolverStatus status = parseStatus(output);
            if (status == SolverStatus.ERROR && p.exitValue() != 0)
                return new ProcessResult(SolverStatus.ERROR, output + "\nexitCode=" + p.exitValue());
            return new ProcessResult(status, output);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); p.destroyForcibly(); writer.interrupt(); reader.interrupt();
            return new ProcessResult(SolverStatus.ERROR, "solver interrupted");
        }
    }

    private static SolverStatus parseStatus(String out) {
        for (String line : out.split("\\R")) {
            String s = line.strip();
            if (s.equals("sat")) return SolverStatus.SAT;
            if (s.equals("unsat") || s.equalsIgnoreCase("Error: unsat")) return SolverStatus.UNSAT;
            if (s.equals("unknown")) return SolverStatus.UNKNOWN;
            if (s.equals("timeout")) return SolverStatus.TIMEOUT;
        }
        return SolverStatus.ERROR;
    }

    private static String version(String executable) {
        return VERSION_CACHE.computeIfAbsent(executable, key -> {
            try {
                Process p = new ProcessBuilder(key, "-version").redirectErrorStream(true).start();
                if (!p.waitFor(1500, TimeUnit.MILLISECONDS)) {
                    p.descendants().forEach(child -> { try { child.destroyForcibly(); } catch (RuntimeException ignored) {} });
                    p.destroyForcibly(); return "unknown";
                }
                String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                return s.lines().findFirst().orElse("unknown");
            } catch (Exception e) { return "unavailable"; }
        });
    }
}
