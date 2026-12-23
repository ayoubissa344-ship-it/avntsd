package com.avntsd.web;

import java.io.PrintStream;

/**
 * Executes one avntSD command line in-process and returns its exit status.
 *
 * <p>The Control Room receives its runner from the caller so that the web layer never depends on
 * the command-line layer that launches it.
 */
@FunctionalInterface
public interface CommandRunner {
    int run(String[] arguments, PrintStream out, PrintStream err);
}
