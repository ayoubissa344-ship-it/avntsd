package com.avntsd.cli;

import com.avntsd.integration.CbmcBackend;
import com.avntsd.json.Json;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

/** Runs CBMC as an optional bounded model-checking backend. */
final class VerifyCbmcCommand implements Command {
    @Override public String name() { return "verify-cbmc"; }

    @Override
    public String help() {
        return "avntsd verify-cbmc <source.c|source.cpp> [--cbmc <path>] [--timeout-ms <n>] [--unwind <n>] [--unwindset <loop:n>] [--function <name>] [--include <dir>] [--define <macro>] [--format text|json] [--output <file>]\nRun CBMC as an optional bounded model-checking backend for assertions, pointer safety, bounds and signed overflow.\nThe verdict is bounded by the unwind limit. CBMC must be installed separately.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out(), context.err());
    }


    private static int run(List<String> rest, PrintStream out, PrintStream err) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--cbmc", "--timeout-ms", "--unwind", "--unwindset", "--function", "--include", "--define", "--format", "--output"), Set.of());
        if (o.pos.isEmpty()) throw new UsageException("verify-cbmc expects one or more source files");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("verify-cbmc --format must be text or json");
        long timeout = OptionValues.parseTimeout(o.flags.getOrDefault("--timeout-ms", "60000"));
        int unwind;
        try { unwind = Integer.parseInt(o.flags.getOrDefault("--unwind", "8")); }
        catch (NumberFormatException e) { throw new UsageException("--unwind must be an integer between 1 and 100000"); }
        if (unwind < 1 || unwind > 100000) throw new UsageException("--unwind must be an integer between 1 and 100000");
        List<Path> sources = o.pos.stream().map(Path::of).toList();
        for (Path source : sources) if (!Files.isRegularFile(source)) throw new UsageException("source file does not exist: " + source);
        List<Path> includes = OptionValues.splitMulti(o.flags.get("--include")).stream().map(Path::of).toList();
        List<String> defines = OptionValues.splitMulti(o.flags.get("--define"));
        List<String> unwindSets = OptionValues.splitMulti(o.flags.get("--unwindset"));
        Path cbmcExecutable;
        try { cbmcExecutable = CbmcBackend.resolveExecutable(o.flags.getOrDefault("--cbmc", "cbmc")); }
        catch (IOException missing) { throw new UsageException(missing.getMessage()); }
        CbmcBackend.Result result;
        try {
            result = CbmcBackend.verify(sources, cbmcExecutable.toString(), timeout, unwind,
                    includes, defines, o.flags.get("--function"), unwindSets);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("CBMC execution was interrupted", interrupted);
        }
        String report;
        if (format.equals("json")) report = Json.write(result.report(), true) + "\n";
        else {
            StringBuilder b = new StringBuilder();
            b.append("ENGINE: CBMC\nVERDICT: ").append(result.verdict()).append("\n");
            b.append("SOURCES: ").append(sources.size()).append(" translation unit(s)\n");
            b.append("EXIT: ").append(result.exitCode()).append("\n");
            Object properties = result.report().get("properties");
            if (properties instanceof List<?> list) for (Object item : list) b.append("PROPERTY: ").append(Json.write(item, false)).append("\n");
            b.append("BOUND: unwind=").append(unwind).append(" timeoutMs=").append(timeout).append("\n");
            b.append("NOTE: independent bounded result; inspect JSON evidence and CBMC's model configuration.\n");
            report = b.toString();
        }
        ReportWriter.write(report, o.flags.get("--output"), out, err);
        return switch (result.verdict()) {
            case VERIFIED -> 0;
            case VIOLATION, INCONCLUSIVE -> 1;
            case ENGINE_ERROR -> 4;
        };
    }
}
