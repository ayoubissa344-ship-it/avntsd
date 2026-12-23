package com.avntsd.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Writes CLI reports to stdout or atomically replaces a requested output file. */
final class ReportWriter {
    private ReportWriter() {}

    static void write(String report, String outputPath, PrintStream out, PrintStream err) throws IOException {
        if (outputPath == null) {
            out.print(report);
            return;
        }

        Path destination = Path.of(outputPath).toAbsolutePath().normalize();
        Path parent = destination.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".avntsd-report-", ".tmp");
        try {
            Files.writeString(temporary, report, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        err.println("report written: " + destination);
    }
}
