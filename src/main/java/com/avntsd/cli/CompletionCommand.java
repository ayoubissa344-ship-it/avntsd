package com.avntsd.cli;

import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Emits shell completion definitions for command and option names. */
final class CompletionCommand implements Command {
    private final CommandRegistry registry;

    CompletionCommand(CommandRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override public String name() { return "completion"; }

    @Override
    public String help() {
        return "avntsd completion <bash|zsh|fish>\nEmit shell completion definitions for the avntsd command.\n";
    }

    @Override
    public int execute(CommandContext context) {
        return run(context.arguments(), context.out());
    }

    private String commandNames() {
        List<String> names = new ArrayList<>();
        for (Command command : registry.commands()) names.add(command.name());
        names.add("help");
        return String.join(" ", names);
    }


    private int run(List<String> rest, PrintStream out) {
        if (rest.size() != 1) throw new UsageException("completion expects one shell: bash, zsh, or fish");
        String commands = commandNames();
        String options = "--help --version --rules --format --output --solver --timeout-ms --clang --clang-arg --compile-commands --strict --replay --unsafe-allow-native-execution --function --args --expect --model --parameters --property";
        switch (rest.getFirst()) {
            case "bash" -> out.println("_avntsd_complete() {\n  local words=\"" + commands + " " + options + "\"\n  COMPREPLY=( $(compgen -W \"$words\" -- \"${COMP_WORDS[COMP_CWORD]}\") )\n}\ncomplete -F _avntsd_complete avntsd");
            case "zsh" -> out.println("#compdef avntsd\n_avntsd() {\n  local -a commands options\n  commands=(" + commands + ")\n  options=(" + options + ")\n  _arguments '1:command:->command' '*::argument:->args' && return 0\n  case $state in\n    command) _describe 'avntsd command' commands ;;\n    args) _describe 'avntsd option' options ;;\n  esac\n}\ncompdef _avntsd avntsd");
            case "fish" -> {
                for (String command : commands.split(" ")) out.println("complete -c avntsd -f -n '__fish_use_subcommand' -a '" + command + "'");
                for (String option : options.split(" ")) out.println("complete -c avntsd -l '" + option.substring(2) + "'");
            }
            default -> throw new UsageException("completion shell must be bash, zsh, or fish");
        }
        return 0;
    }
}
