package com.avntsd.cli;

import java.io.PrintStream;
import java.util.List;
import java.util.Objects;

/**
 * Everything a command receives from the dispatcher.
 *
 * @param arguments         arguments after the command name
 * @param originalArguments the complete command line including the command name, recorded in reports
 * @param out               standard output of the invocation
 * @param err               standard error of the invocation
 */
public record CommandContext(List<String> arguments, String[] originalArguments, PrintStream out, PrintStream err) {
    public CommandContext {
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments"));
        originalArguments = Objects.requireNonNull(originalArguments, "originalArguments").clone();
        Objects.requireNonNull(out, "out");
        Objects.requireNonNull(err, "err");
    }
}
