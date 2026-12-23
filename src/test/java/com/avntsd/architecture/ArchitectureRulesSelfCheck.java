package com.avntsd.architecture;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Proves that {@link ArchitectureRules} detects violations: each case writes a tiny source tree that
 * breaks exactly one rule and requires the checker to report it, and one valid tree that must pass.
 */
public final class ArchitectureRulesSelfCheck {
    private ArchitectureRulesSelfCheck() {}

    public static void main(String[] args) throws Exception {
        int failures = 0;
        failures += expectClean("valid downward dependency", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\nimport com.avntsd.expr.Expr;\npublic class Low {}\n",
            "expr/Expr.java", "package com.avntsd.expr;\npublic class Expr {}\n"));
        failures += expectViolation("upward import", "must not depend on", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\nimport com.avntsd.analysis.Absint;\npublic class Low {}\n",
            "analysis/Absint.java", "package com.avntsd.analysis;\npublic class Absint {}\n"));
        failures += expectViolation("same-layer import", "must not depend on", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\nimport com.avntsd.solver.SmtLib;\npublic class Low {}\n",
            "solver/SmtLib.java", "package com.avntsd.solver;\npublic class SmtLib {}\n"));
        failures += expectViolation("wildcard import", "must not depend on", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\nimport com.avntsd.analysis.*;\npublic class Low {}\n",
            "analysis/Absint.java", "package com.avntsd.analysis;\npublic class Absint {}\n"));
        failures += expectViolation("static import", "must not depend on", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\nimport static com.avntsd.analysis.Absint.run;\npublic class Low {}\n",
            "analysis/Absint.java", "package com.avntsd.analysis;\npublic class Absint {}\n"));
        failures += expectViolation("fully qualified reference", "must not depend on", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\npublic class Low { Object o = new com.avntsd.analysis.Absint(); }\n",
            "analysis/Absint.java", "package com.avntsd.analysis;\npublic class Absint {}\n"));
        failures += expectClean("package names in comments and strings are ignored", Tree.of(
            "ir/Low.java", "package com.avntsd.ir;\n/** see com.avntsd.analysis.Absint */\npublic class Low { String s = \"com.avntsd.analysis.Absint\"; String t = \"\"\"\n  com.avntsd.analysis.Absint\n  \"\"\"; }\n",
            "analysis/Absint.java", "package com.avntsd.analysis;\npublic class Absint {}\n"));
        failures += expectViolation("dependency cycle", "package dependency cycle", Tree.of(
            "ir/A.java", "package com.avntsd.ir;\nimport com.avntsd.analysis.B;\npublic class A {}\n",
            "analysis/B.java", "package com.avntsd.analysis;\nimport com.avntsd.ir.A;\npublic class B {}\n"));
        failures += expectViolation("unassigned package", "not assigned to a layer", Tree.of(
            "misc/M.java", "package com.avntsd.misc;\npublic class M {}\n"));
        failures += expectViolation("third-party import", "third-party", Tree.of(
            "util/U.java", "package com.avntsd.util;\nimport org.example.Lib;\npublic class U {}\n"));
        failures += expectViolation("implementation bypass", "implementation detail", Tree.of(
            "solver/Z3Solver.java", "package com.avntsd.solver;\npublic class Z3Solver {}\n",
            "analysis/Absint.java", "package com.avntsd.analysis;\nimport com.avntsd.solver.Z3Solver;\npublic class Absint {}\n"));
        failures += expectViolation("oversized entry point", "entry point", Tree.of(
            "cli/Main.java", "package com.avntsd.cli;\npublic class Main {\n" + "// filler\n".repeat(80) + "}\n"));
        if (failures > 0) {
            System.err.println("ARCHITECTURE SELF-CHECK FAIL: " + failures + " case(s)");
            System.exit(1);
        }
        System.out.println("ARCHITECTURE SELF-CHECK PASS: every rule detects its violation");
    }

    private static int expectClean(String name, Tree tree) throws IOException {
        List<String> found = withoutStaleModelNoise(tree.check());
        if (found.isEmpty()) return 0;
        System.err.println("FAIL (" + name + "): expected no violation, got " + found);
        return 1;
    }

    private static int expectViolation(String name, String fragment, Tree tree) throws IOException {
        List<String> found = withoutStaleModelNoise(tree.check());
        if (found.stream().anyMatch(v -> v.contains(fragment))) return 0;
        System.err.println("FAIL (" + name + "): expected a violation containing '" + fragment + "', got " + found);
        return 1;
    }

    /** The synthetic trees hold only a few packages, so "stale model entry" reports are irrelevant here. */
    private static List<String> withoutStaleModelNoise(List<String> all) {
        return all.stream().filter(v -> !v.startsWith("layer model lists package")).toList();
    }

    /** A throwaway source tree rooted at {@code com/avntsd}. */
    private record Tree(Path root) {
        static Tree of(String... pathAndContent) {
            try {
                Path root = Files.createTempDirectory("avntsd-arch");
                for (int i = 0; i < pathAndContent.length; i += 2) {
                    Path file = root.resolve("com/avntsd").resolve(pathAndContent[i]);
                    Files.createDirectories(file.getParent());
                    Files.writeString(file, pathAndContent[i + 1]);
                }
                return new Tree(root);
            } catch (IOException e) { throw new IllegalStateException(e); }
        }

        List<String> check() throws IOException {
            try { return ArchitectureRules.check(root); }
            finally { delete(); }
        }

        private void delete() throws IOException {
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
}
