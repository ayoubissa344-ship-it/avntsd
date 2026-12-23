package com.avntsd.cli;

import com.avntsd.engine.Engine;
import java.util.List;

/** Prints the product version. */
final class VersionCommand implements Command {
    @Override public String name() { return "version"; }
    @Override public List<String> aliases() { return List.of("--version"); }

    @Override
    public String help() {
        return "avntsd version\nPrint the product name and version.\n";
    }

    @Override
    public int execute(CommandContext context) {
        context.out().println("avntSD " + Engine.VERSION);
        return 0;
    }
}
