package com.avntsd.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Collections;

/** Parses the existing avntSD command-line option grammar without executing commands. */
final class ArgumentParser {
    private static final char REPEATED_VALUE_SEPARATOR = 31;
    private static final Set<String> REPEATED_OPTIONS = Set.of(
        "--clang-arg", "--include", "--header-include", "--define", "--unwindset"
    );

    private ArgumentParser() {}

    /** Parsed positional arguments and option values. Package visibility preserves Main's current access pattern. */
    static final class Parsed {
        final List<String> pos;
        final Map<String, String> flags;

        Parsed(List<String> pos, Map<String, String> flags) {
            this.pos = List.copyOf(pos);
            this.flags = Collections.unmodifiableMap(new LinkedHashMap<>(flags));
        }
    }

    static Parsed parse(List<String> arguments, Set<String> valued, Set<String> bool) {
        List<String> positional = new ArrayList<>();
        Map<String, String> options = new LinkedHashMap<>();

        for (int i = 0; i < arguments.size(); i++) {
            String token = arguments.get(i);
            if (!token.startsWith("--")) {
                positional.add(token);
                continue;
            }

            if (bool.contains(token)) {
                options.put(token, "true");
                continue;
            }
            if (!valued.contains(token)) {
                throw new UsageException("unknown option '" + token + "'");
            }
            if (i + 1 >= arguments.size()) {
                throw new UsageException("option " + token + " requires a value");
            }

            String value = arguments.get(++i);
            if (REPEATED_OPTIONS.contains(token) && options.containsKey(token)) {
                options.put(token, options.get(token) + REPEATED_VALUE_SEPARATOR + value);
            } else {
                options.put(token, value);
            }
        }
        return new Parsed(positional, options);
    }

    static List<String> clangArgs(Parsed options) {
        String raw = options.flags.get("--clang-arg");
        if (raw == null || raw.isEmpty()) return List.of();
        return Arrays.asList(raw.split(String.valueOf(REPEATED_VALUE_SEPARATOR), -1));
    }

    static Path compileCommands(Parsed options) {
        String value = options.flags.get("--compile-commands");
        return value == null ? null : Path.of(value);
    }
}
