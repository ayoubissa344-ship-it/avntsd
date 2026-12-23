package com.avntsd.cli;

import java.io.IOException;
import java.util.List;

/**
 * One avntSD command.
 *
 * <p>Commands are the unit of extension of the command line: each is registered in a
 * {@link CommandRegistry}, parses its own options, and returns the process exit status. A command
 * MUST NOT call {@code System.exit}; signal usage errors with {@link UsageException} and let the
 * dispatcher translate exceptions into the documented exit codes.
 */
public interface Command {
    /** Primary command name as typed after {@code avntsd}. */
    String name();

    /** Additional names that select the same command. */
    default List<String> aliases() { return List.of(); }

    /** Help text printed by {@code avntsd help <name>} and {@code avntsd <name> --help}. */
    String help();

    /** Runs the command and returns its exit status. */
    int execute(CommandContext context) throws IOException;
}
