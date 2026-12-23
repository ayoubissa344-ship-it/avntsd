package com.avntsd.architecture;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Framework-free runner of {@link ArchitectureRules}: {@code java ArchitectureContract [source-root]}.
 * Exit status 0 means the production sources respect the layer model; 1 lists every violation.
 */
public final class ArchitectureContract {
    private ArchitectureContract() {}

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : "src/main/java");
        if (!Files.isDirectory(root)) {
            System.err.println("source root does not exist: " + root);
            System.exit(2);
        }
        List<String> violations = ArchitectureRules.check(root);
        if (!violations.isEmpty()) {
            System.err.println("ARCHITECTURE FAIL: " + violations.size() + " violation(s)");
            violations.forEach(v -> System.err.println("  " + v));
            System.exit(1);
        }
        System.out.println("ARCHITECTURE PASS: " + ArchitectureRules.LAYERS.size() + " layers, "
                + ArchitectureRules.layerIndex().size() + " packages, no upward, cyclic or implementation-bypassing dependency");
    }
}
