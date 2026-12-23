package com.avntsd.cli;

import com.avntsd.engine.Engine;
import com.avntsd.json.Json;
import com.avntsd.registry.ProjectCatalog;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Prints the canonical language-feature registry for a language profile. */
final class LanguageSupportCommand implements Command {
    @Override public String name() { return "language-support"; }

    @Override
    public String help() {
        return "avntsd language-support [--profile C17|C23|CPP17|CPP20|CPP23] [--format text|json]\nPrints the canonical feature registry, separating Clang parsing, AVIR lowering and analyzer semantics.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--format", "--profile"), Set.of());
        if (!o.pos.isEmpty()) throw new UsageException("language-support accepts options only");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("language-support --format must be text or json");
        String profile = o.flags.getOrDefault("--profile", "").toUpperCase(Locale.ROOT);
        Path registryPath = ProjectCatalog.discoverRoot().resolve("contracts/language-semantics.json");
        if (!Files.isRegularFile(registryPath)) throw new IOException("language semantics registry not found: " + registryPath);
        Object parsed = Json.parse(Files.readString(registryPath));
        if (!(parsed instanceof Map<?,?> raw)) throw new IOException("language semantics registry must be a JSON object");
        @SuppressWarnings("unchecked") Map<String,Object> registry = (Map<String,Object>) raw;
        List<?> profiles = registry.get("frontend_profiles") instanceof List<?> values ? values : List.of();
        List<?> features = registry.get("features") instanceof List<?> values ? values : List.of();
        if (!profile.isBlank() && profiles.stream().noneMatch(item -> item instanceof Map<?,?> m && profile.equals(m.get("id"))))
            throw new UsageException("unknown language profile: " + profile);
        List<Object> selectedProfiles = profiles.stream().filter(item -> profile.isBlank() || (item instanceof Map<?,?> m && profile.equals(m.get("id")))).map(x -> (Object)x).toList();
        boolean cppProfile = profile.startsWith("CPP");
        List<Object> selectedFeatures = features.stream().filter(item -> item instanceof Map<?,?> m &&
                (profile.isBlank() || (cppProfile ? Set.of("CPP", "CORE", "INTEGER", "MEMORY", "CONTROL", "CALLS", "CONCURRENCY", "EXTENSIONS").contains(String.valueOf(m.get("family")))
                    : Set.of("C", "CORE", "INTEGER", "MEMORY", "CONTROL", "CALLS", "CONCURRENCY", "EXTENSIONS").contains(String.valueOf(m.get("family"))))))
                .map(x -> (Object)x).toList();
        if (format.equals("json")) {
            Map<String,Object> output = new LinkedHashMap<>();
            output.put("schema", "avntsd-language-support-report/1");
            output.put("tool", "avntSD"); output.put("version", Engine.VERSION);
            output.put("registry", registryPath.toString());
            output.put("profiles", selectedProfiles); output.put("features", selectedFeatures);
            out.println(Json.write(output, true));
        } else {
            out.println("avntSD language semantics registry");
            for (Object item : selectedProfiles) {
                Map<?,?> p = (Map<?,?>) item;
                out.println(p.get("id") + "  frontend=" + p.get("frontend") + "  analyzer=" + p.get("analysis"));
            }
            Map<String,Integer> counts = new TreeMap<>();
            for (Object item : selectedFeatures) {
                Map<?,?> f = (Map<?,?>) item;
                String state = String.valueOf(f.get("lowering_status"));
                counts.merge(state, 1, Integer::sum);
                out.println(f.get("id") + "  " + state + "  " + f.get("name") + "  [analysis=" + f.get("analysis_status") + "]");
            }
            out.println("FEATURES " + selectedFeatures.size() + "  LOWERING STATES " + counts);
            out.println("Clang parsing is not equivalent to AVIR lowering; lowering is not equivalent to analyzer semantics.");
        }
        return 0;
    }
}
