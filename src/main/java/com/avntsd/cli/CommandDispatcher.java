package com.avntsd.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Routes a command line to a registered {@link Command} and owns the exit-code policy.
 *
 * <p>Exit status: 0 analysis complete without violation, 1 violation (or uncertainty with
 * {@code --strict}), 2 usage or configuration error, 3 invalid rules or IR, 4 internal or I/O error.
 * Commands themselves return 0, 1 or 3.
 */
public final class CommandDispatcher {
    private final CommandRegistry registry;

    public CommandDispatcher(CommandRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** Runs one command line. Never throws; every failure maps to an exit status. */
    public int run(String[] args, PrintStream out, PrintStream err) {
        try {
            if (args.length == 0) { err.print(HelpText.INDEX); return 2; }
            String name = args[0];
            List<String> rest = Arrays.asList(args).subList(1, args.length);
            if (name.equals("help")) {
                if (rest.size() > 1) throw new UsageException("help accepts at most one command name");
                out.print(HelpText.forTopic(registry, rest.isEmpty() ? "" : rest.getFirst()));
                return 0;
            }
            if (name.equals("--help") || name.equals("-h")) { out.print(HelpText.INDEX); return 0; }
            if (rest.contains("--help") || rest.contains("-h")) { out.print(HelpText.forTopic(registry, name)); return 0; }
            Command command = registry.find(name).orElseThrow(
                    () -> new UsageException("unknown command '" + name + "' (try 'avntsd help')"));
            return command.execute(new CommandContext(rest, args, out, err));
        } catch (UsageException usage) {
            err.println("error: " + usage.getMessage());
            return 2;
        } catch (IOException e) {
            err.println("I/O error: " + e.getMessage());
            return 4;
        } catch (RuntimeException e) {
            err.println("internal error: " + e);
            return 4;
        }
    }
}
