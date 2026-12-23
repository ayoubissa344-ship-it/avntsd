package com.avntsd.cli;

import com.avntsd.web.LocalControlServer;
import java.util.Objects;

/** Starts the loopback-only Control Room, which executes analysis actions through this command line. */
final class UiCommand implements Command {
    private final CommandRegistry registry;

    UiCommand(CommandRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override public String name() { return "ui"; }

    @Override
    public String help() {
        return "avntsd ui <project> [--host 127.0.0.1] [--port 8765] [--compile-commands <file>]\nStart the loopback-only Control Room connected to the real CLI.\n";
    }

    @Override
    public int execute(CommandContext context) {
        CommandDispatcher dispatcher = new CommandDispatcher(registry);
        return LocalControlServer.run(context.arguments(), context.out(), context.err(), dispatcher::run);
    }
}
