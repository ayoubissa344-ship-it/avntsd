package com.avntsd.ir;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Input of one source-frontend run.
 *
 * @param project          project directory searched for translation units
 * @param compiler         compiler executable used to parse sources
 * @param compilerArguments extra compiler arguments applied to every translation unit
 * @param compileCommands  optional {@code compile_commands.json}; {@code null} selects directory discovery
 */
public record FrontendRequest(Path project, String compiler, List<String> compilerArguments, Path compileCommands) {
    public FrontendRequest {
        Objects.requireNonNull(project, "project");
        Objects.requireNonNull(compiler, "compiler");
        compilerArguments = List.copyOf(Objects.requireNonNull(compilerArguments, "compilerArguments"));
    }

    /** A request that discovers translation units by walking {@code project}. */
    public static FrontendRequest of(Path project, String compiler, List<String> compilerArguments) {
        return new FrontendRequest(project, compiler, compilerArguments, null);
    }
}
