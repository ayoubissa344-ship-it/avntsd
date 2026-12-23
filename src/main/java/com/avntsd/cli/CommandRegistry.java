package com.avntsd.cli;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Ordered set of commands addressable by name or alias. */
public final class CommandRegistry {
    private final Map<String, Command> byName = new LinkedHashMap<>();
    private final List<Command> commands = new ArrayList<>();

    /** Registers a command under its name and aliases; a duplicate name is rejected. */
    public CommandRegistry register(Command command) {
        Objects.requireNonNull(command, "command");
        List<String> names = new ArrayList<>();
        names.add(command.name());
        names.addAll(command.aliases());
        for (String name : names) {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("command name must not be blank");
            if (byName.containsKey(name)) throw new IllegalArgumentException("command already registered: " + name);
        }
        for (String name : names) byName.put(name, command);
        commands.add(command);
        return this;
    }

    /** Finds a command by name or alias. */
    public Optional<Command> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    /** Commands in registration order, without alias duplicates. */
    public List<Command> commands() {
        return Collections.unmodifiableList(commands);
    }

    /** Creates a registry holding every built-in avntSD command. */
    public static CommandRegistry builtIn() {
        CommandRegistry registry = new CommandRegistry();
        registry.register(new ScanCommand())
                .register(new ScanGitCommand())
                .register(new VerifyCommand())
                .register(new VerifyCbmcCommand())
                .register(new DoctorCommand())
                .register(new UiCommand(registry))
                .register(new InspectCommand())
                .register(new SemanticCommand())
                .register(new DataflowCommand())
                .register(new InterproceduralCommand())
                .register(new ValidateRuleCommand())
                .register(new CapabilitiesCommand())
                .register(new LanguageSupportCommand())
                .register(new EnginesCommand())
                .register(new CatalogCommand())
                .register(new PipelineCommand())
                .register(new LoopCheckCommand())
                .register(new IntegerCheckCommand())
                .register(new ReplayCommand())
                .register(new CompletionCommand(registry))
                .register(new VersionCommand());
        return registry;
    }
}
