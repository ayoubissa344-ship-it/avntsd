package com.avntsd.cli;

import com.avntsd.engine.Engine;
import com.avntsd.engine.ProjectPipeline;
import com.avntsd.json.Json;
import com.avntsd.registry.ProjectCatalog;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Builds a manifest-driven project plan and optionally executes the shared analyzer. */
final class PipelineCommand implements Command {
    @Override public String name() { return "pipeline"; }

    @Override
    public String help() {
        return "avntsd pipeline <project-root> [--execute --rules <file|dir>] [--repository-root <path>] [--clang <path>] [--clang-arg <arg> ...] [--compile-commands <file>] [--format text|json]\nBuild a manifest-driven plan and execute the shared analyzer; compatible canonical cross-TU pointer effects are applied to abstract-heap transfer.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--repository-root", "--format", "--rules", "--clang", "--clang-arg", "--compile-commands"), Set.of("--execute"));
        if (o.pos.size() != 1) throw new UsageException("pipeline expects exactly one <project-root> path");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("pipeline --format must be text or json");
        Path repository = o.flags.containsKey("--repository-root") ? Path.of(o.flags.get("--repository-root")) : ProjectCatalog.discoverRoot();
        Path project = Path.of(o.pos.getFirst());
        Map<String,Object> report;
        if (o.flags.containsKey("--execute")) {
            if (!o.flags.containsKey("--rules")) throw new UsageException("pipeline --execute requires --rules <file-or-directory>");
            report = ProjectPipeline.execute(repository, project, Path.of(o.flags.get("--rules")),
                o.flags.getOrDefault("--clang", "clang++"), ArgumentParser.clangArgs(o), ArgumentParser.compileCommands(o));
        } else report = ProjectPipeline.plan(repository, project);
        if (format.equals("json")) out.println(Json.write(report, true));
        else {
            Map<String,Object> scheduler = JsonViews.objectMap(report.get("scheduler"));
            Map<String,Object> coverage = JsonViews.objectMap(report.get("coverage"));
            Map<String,Object> model = JsonViews.objectMap(report.get("projectModel"));
            Map<String,Object> db = JsonViews.objectMap(model.get("compileDatabase"));
            Map<String,Object> cve = JsonViews.objectMap(report.get("cveEvaluation"));
            Map<String,Object> execution = JsonViews.objectMap(report.get("engineExecution"));
            out.println("avntSD unified project pipeline " + Engine.VERSION);
            out.println("MODE       " + report.get("mode"));
            out.println("CATALOG    " + report.get("catalogIntegrity"));
            out.println("SCHEDULER  " + scheduler.get("componentCount") + " components; deterministic topological order");
            out.println("EXECUTION  " + execution.get("state"));
            out.println("INPUTS     " + coverage.get("sourceFilesDiscovered") + " source files; C17=" + coverage.get("c17Candidates") + " C++17=" + coverage.get("cpp17Candidates") + " IR=" + coverage.get("authoredIrModules"));
            out.println("COMPILE DB present=" + db.get("present") + " entries=" + db.get("entries"));
            out.println("COVERAGE   " + coverage.get("coverageStatus") + "; analyzed=" + coverage.get("filesAnalyzed") + "; findings=" + coverage.get("findingsProduced"));
            out.println("CVE        " + cve.get("state") + "; candidates=" + cve.get("candidateRecords") + "; benchmark-eligible=" + cve.get("benchmarkEligible"));
        }
        return 0;
    }
}
