package com.avntsd.cli;

import com.avntsd.engine.Engine;

/** Command index and per-command help text. */
final class HelpText {
    private HelpText() {}

    static final String INDEX = """
        avntSD %s - Automated Software Verification and Invariant Detection

        Usage:
          avntsd scan <project> [--rules <file|dir>] [--format text|json|sarif] [--output <file>]
          avntsd scan-git <git-url> --rules <file|dir> [--ref <branch|tag|commit>] [--include <glob>] [--header-include <glob>]
                           [--max-files <n>] [--keep-worktree] [--clang <path>] [--clang-arg <arg>] [--format text|json|sarif]
                       [--strict] [--clang <path>] [--clang-arg <arg>] [--compile-commands <file>]
          avntsd verify <project> [--rules <file|dir>] [--solver <path>] [--timeout-ms <n>]
                         [--format text|json|sarif] [--output <file>] [--strict] [--compile-commands <file>] [--replay --unsafe-allow-native-execution]
          avntsd doctor [--format text|json] [--clang <path>] [--solver <path>]
          avntsd ui <project> [--host 127.0.0.1] [--port 8765] [--compile-commands <file>]
          avntsd inspect <project|module.avir.json> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]
          avntsd semantic <project|module.avir.json> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]
          avntsd dataflow <project|module.avir.json> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]
          avntsd validate-rule <file.rule>
          avntsd capabilities [--format text|json]
          avntsd language-support [--profile C17|C23|CPP17|CPP20|CPP23] [--format text|json]
          avntsd engines [--format text|json]
          avntsd catalog [<repository-root>] [--format text|json]
          avntsd pipeline <project-root> [--repository-root <path>] [--format text|json]
          avntsd verify-cbmc <source.c|source.cpp> [--cbmc <path>] [--timeout-ms <n>] [--unwind <n>] [--unwindset <loop:n>] [--function <name>] [--include <dir>] [--define <macro>] [--format text|json] [--output <file>]
          avntsd completion <bash|zsh|fish>
          avntsd interprocedural <project|module.avir.json> [--format text|json] [--output <file>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>]
          avntsd loop-check --condition <expr> --invariant <expr> --transition <x=x+1;...> --exit <expr> [--pre <expr>] [--straight-line] [--solver <path>] [--timeout-ms <n>]
          avntsd integer-check <type> <add|sub> <left> <right> [--target lp64]
          avntsd replay <source.cpp> --function <name> (--args <n,n,...> --expect <n> | --model <z3-model> --parameters <p,p,...> --property <expr>) [--compiler <clang++>] [--timeout-ms <n>] [--unsafe-allow-native-execution]
          avntsd version | help

        scan is the primary source-analysis command; analyze remains as a compatibility alias.
        Release 3.2.3 retains the bounded 3.0.0 scope; it does not claim complete C/C++ semantics or universal vulnerability discovery.
        Mathematical specifications: docs/specification/MATHEMATICAL_FOUNDATIONS.md.
        <project> is a directory (searched for *.avir.json IR modules; if absent, C++ is lowered by Clang) or one IR file.
        Without --rules, *.rule files under <project> are used. Clang defaults to clang++.
        --strict also returns exit 1 for POTENTIAL / INCONCLUSIVE findings.
        Native replay requires the explicit --unsafe-allow-native-execution opt-in; use only trusted code in an isolated environment.
        Clang AST generation is bounded by a 30-second per-translation-unit timeout and a 64 MiB AST-output limit.
        SARIF output follows version 2.1.0 and can be consumed by compatible code-scanning systems.

        Exit codes: 0 clean / no established violation | 1 violation (or strict uncertainty)
                    2 usage/configuration error | 3 invalid rules/IR | 4 internal or I/O error
        """.formatted(Engine.VERSION);

    /** Returns the help of one command, or the index when {@code topic} is empty. */
    static String forTopic(CommandRegistry registry, String topic) {
        if (topic == null || topic.isBlank()) return INDEX;
        return registry.find(topic).map(Command::help)
                .orElse("Unknown help topic: " + topic + "\nUse 'avntsd help' for the command index.\n");
    }
}
