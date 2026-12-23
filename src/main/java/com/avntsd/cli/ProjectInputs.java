package com.avntsd.cli;

import com.avntsd.engine.Analyzer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Discovery of authored IR modules inside a project argument. */
final class ProjectInputs {
    private ProjectInputs() {}

    /**
     * Returns the hand-authored {@code *.avir.json} modules of {@code project}, excluding IR that the
     * source frontend generated under {@code .avntsd/ir}.
     */
    static List<Path> findAuthoredIr(Path project) throws IOException {
        List<Path> all = Analyzer.find(project, ".avir.json");
        if (!Files.isDirectory(project)) return all;
        Path generated = project.resolve(".avntsd/ir").toAbsolutePath().normalize();
        return all.stream().filter(p -> !p.toAbsolutePath().normalize().startsWith(generated)).toList();
    }
}
