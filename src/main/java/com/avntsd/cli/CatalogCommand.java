package com.avntsd.cli;

import com.avntsd.json.Json;
import com.avntsd.registry.ProjectCatalog;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Loads and validates the repository catalog (manifests, contracts, corpora, baseline, SBOM). */
final class CatalogCommand implements Command {
    @Override public String name() { return "catalog"; }

    @Override
    public String help() {
        return "avntsd catalog [<repository-root>] [--format text|json]\nLoad and validate directory manifests, contracts, CVE and synthetic corpora, benchmark baseline, and CycloneDX SBOM into one project catalog.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) throws IOException {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--format"), Set.of());
        if (o.pos.size() > 1) throw new UsageException("catalog accepts at most one repository root");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("catalog --format must be text or json");
        Path root = o.pos.isEmpty() ? ProjectCatalog.discoverRoot() : Path.of(o.pos.getFirst());
        Map<String,Object> catalog = ProjectCatalog.load(root);
        if (format.equals("json")) out.println(Json.write(catalog, true));
        else {
            Map<String,Object> product = JsonViews.objectMap(catalog.get("product"));
            Map<String,Object> integrity = JsonViews.objectMap(catalog.get("integrity"));
            Map<String,Object> corpora = JsonViews.objectMap(catalog.get("corpora"));
            Map<String,Object> cve = JsonViews.objectMap(corpora.get("realWorldCandidates"));
            Map<String,Object> synthetic = JsonViews.objectMap(corpora.get("internalSynthetic"));
            Map<String,Object> benchmark = JsonViews.objectMap(catalog.get("benchmark"));
            Map<String,Object> sbom = JsonViews.objectMap(catalog.get("sbom"));
            out.println("avntSD project catalog - " + product.getOrDefault("current_version", "unknown"));
            out.println("INTEGRITY  " + integrity.get("status") + "  manifests=" + integrity.get("manifestCount")
                    + "  contracts=" + integrity.get("contractCount") + "  tracked-files=" + integrity.get("trackedFiles"));
            out.println("MODULES    " + ((List<?>) catalog.get("modules")).size());
            out.println("CLI        " + ((List<?>) catalog.get("cliCommands")).size() + " registered commands");
            out.println("CVE INTAKE " + cve.get("records") + " records; fixed-pins=" + cve.get("fixedRevisionPins")
                    + "; vulnerable-pins=" + cve.get("vulnerableRevisionPins") + "; fixtures=" + cve.get("fixtures")
                    + "; independent-reviews=" + cve.get("independentReviews") + "; benchmark-eligible=" + cve.get("eligibleCases"));
            out.println("SYNTHETIC  " + synthetic.get("cases") + " authored regression cases; fixtures=" + synthetic.get("fixturesPresent"));
            out.println("BENCHMARK  " + benchmark.get("caseCount") + " curated baseline cases (not an independent accuracy benchmark)");
            out.println("SBOM       " + sbom.get("format") + " " + sbom.get("specVersion") + "; components=" + sbom.get("components"));
            if (!"VALID".equals(integrity.get("status"))) for (Object error : (List<?>) integrity.get("errors")) out.println("ERROR      " + error);
        }
        return "VALID".equals(((Map<?,?>) catalog.get("integrity")).get("status")) ? 0 : 3;
    }
}
