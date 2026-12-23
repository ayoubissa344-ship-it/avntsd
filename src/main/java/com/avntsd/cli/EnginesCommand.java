package com.avntsd.cli;

import com.avntsd.engine.Engine;
import com.avntsd.integration.CbmcBackend;
import com.avntsd.json.Json;

import java.io.IOException;
import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Discovers built-in and optional external analysis engines. */
final class EnginesCommand implements Command {
    @Override public String name() { return "engines"; }

    @Override
    public String help() {
        return "avntsd engines [--format text|json]\nDiscover built-in and optional external analysis engines.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--format"), Set.of());
        if (!o.pos.isEmpty()) throw new UsageException("engines takes options only");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("engines --format must be text or json");
        Map<String,Object> engines = new LinkedHashMap<>();
        engines.put("clang", Map.of("kind", "frontend", "available", ProcessProbe.probe(List.of("clang++", "--version")) != null));
        engines.put("z3", Map.of("kind", "smt_solver", "available", ProcessProbe.probe(List.of("z3", "-version")) != null));
        boolean cbmcAvailable;
        String cbmcPath = null;
        try { cbmcPath = CbmcBackend.resolveExecutable("cbmc").toString(); cbmcAvailable = true; }
        catch (IOException e) { cbmcAvailable = false; }
        Map<String,Object> cbmc = new LinkedHashMap<>(); cbmc.put("kind", "external_bounded_model_checker");
        cbmc.put("available", cbmcAvailable); cbmc.put("path", cbmcPath);
        cbmc.put("integration", "verify-cbmc"); cbmc.put("license", "4-clause BSD; installed separately; see THIRD_PARTY.md");
        engines.put("cbmc", cbmc);
        Map<String,Object> root = new LinkedHashMap<>(); root.put("schema", "avntsd-engines/1");
        root.put("tool", "avntSD"); root.put("version", Engine.VERSION); root.put("engines", engines);
        if (format.equals("json")) out.println(Json.write(root, true));
        else engines.forEach((name, data) -> out.println(name.toUpperCase(Locale.ROOT) + "  " + Json.write(data, false)));
        return 0;
    }
}
