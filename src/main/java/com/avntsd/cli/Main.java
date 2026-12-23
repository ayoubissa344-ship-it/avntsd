package com.avntsd.cli;

import java.io.PrintStream;

/**
 * Process entry point of the {@code avntsd} command line.
 *
 * <p>All behavior lives in {@link Command} implementations registered in {@link CommandRegistry};
 * {@link CommandDispatcher} routes the command line and owns the exit-code policy:
 * 0 analysis complete, no VIOLATION | 1 at least one VIOLATION (or POTENTIAL/INCONCLUSIVE with --strict) |
 * 2 usage/configuration error | 3 invalid rules or IR (diagnostics printed) | 4 internal or I/O error.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) { System.exit(run(args, System.out, System.err)); }

    /** Runs the built-in commands in-process and returns the exit status. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        return new CommandDispatcher(CommandRegistry.builtIn()).run(args, out, err);
    }
}
