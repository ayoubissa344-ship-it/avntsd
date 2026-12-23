package com.avntsd.cli;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Runs short, bounded version probes of external tools; a failing or missing tool yields {@code null}. */
final class ProcessProbe {
    private ProcessProbe() {}


    static String firstLine(String value) {
        int newline = value.indexOf('\n');
        return (newline >= 0 ? value.substring(0, newline) : value).strip();
    }


    static String probe(List<String> command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!process.waitFor(4, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return process.exitValue() == 0 && !output.isBlank() ? output : null;
        } catch (Exception ignored) {
            if (process != null) process.destroyForcibly();
            return null;
        }
    }
}
