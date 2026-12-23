package com.avntsd.cli;

import com.avntsd.analysis.ProjectMemorySsa;
import com.avntsd.engine.Analyzer;
import com.avntsd.engine.Engine;
import com.avntsd.json.Json;

import java.io.IOException;
import java.io.PrintStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Prints the implemented, partial and unsupported analysis boundaries. */
final class CapabilitiesCommand implements Command {
    @Override public String name() { return "capabilities"; }

    @Override
    public String help() {
        return "avntsd capabilities [--format text|json]\nPrints the implemented, partial and unsupported analysis boundaries, including the stable release scope.\n";
    }

    @Override
    public int execute(CommandContext context) throws IOException {
        return run(context.arguments(), context.out());
    }


    private static int run(List<String> rest, PrintStream out) {
        ArgumentParser.Parsed o = ArgumentParser.parse(rest, Set.of("--format"), Set.of());
        if (!o.pos.isEmpty()) throw new UsageException("capabilities takes --format only");
        String format = o.flags.getOrDefault("--format", "text");
        if (!Set.of("text", "json").contains(format)) throw new UsageException("capabilities --format must be text or json");
        Map<String,String> items = new LinkedHashMap<>();
        items.put("typed_ir", "INTEGRATED: Clang-derived integer and restricted pointer type metadata in normalized IR");
        items.put("local_memory", "INTEGRATED_PARTIAL: Clang lowers local aggregate/member paths, array subscripts, scalar pointer dereferences, trivial-type new/delete, and allocation-site identities into typed IR; AbstractHeap tracks field/index aliasing, path-local allocation instances, scalar values, and freed lifetimes; unknown indices, escaping pointers, non-trivial object effects, and unsupported forms remain inconclusive");
        items.put("integer_semantics", "INTEGRATED_PARTIAL: Clang-derived LP64 standard-integer types feed QF_BV verification for supported integral promotions/conversions, +, -, *, comparisons, logical operators, assignments, returns and signed-overflow obligations; floating, enum, user-defined, literal-selection and unsupported operator semantics remain outside the profile");
        items.put("cfg_loops", "PARTIAL: if/else, while and canonical for CFGs; interval analysis uses CFG fixpoints; symbolic cycles remain inconclusive; narrow canonical loops emit unproved invariant candidates");
        items.put("loop_inference", "CANDIDATE_GENERATION_ONLY: ascending/descending unit-step scalar loops, normalized comparison direction, unique dominating initialization, and side-effect restrictions; candidates account for skipped-loop paths and are never proofs");
        items.put("heap_domain", "INTEGRATED_PARTIAL: finite-path AbstractHeap lattice participates in source-derived member, array, allocation, load/store, alias, and lifetime transfers; global storage, general pointer arithmetic, escape analysis, placement/array new-delete, and non-trivial object lifetimes remain outside the source profile");
        items.put("smt", "PARTIAL: bounded path-sensitive Z3 verification; cycles and unsupported semantics are inconclusive");
        items.put("interprocedural", "INTEGRATED_PARTIAL: the shared Analyzer applies complete same-module pointer-parameter effects and build-compatible cross-TU direct external pointer-parameter effects to abstract-heap transfer; ProjectMemorySsa emits memory-use/definition and represented CFG-join evidence. Global/static objects, general points-to sets, arbitrary aliasing, indirect calls, function pointers, virtual dispatch and complete C++ ODR/linker semantics remain unsupported or inconclusive.");
        items.put("concurrency_model", "MODEL_KERNEL_WITH_SOURCE_GATE: vector-clock model supports explicit spawn/join and selected mutex/atomic edges; recognized source concurrency constructs are excluded from IR with C014; no source event graph, fences, consume dependencies, or complete C++ memory-model proof");
        items.put("exception_dispatch", "MODEL_KERNEL_WITH_SOURCE_GATE: explicit hierarchy-aware handler routing; source functions containing recognized try/catch/throw AST nodes are excluded from IR with C013; exceptional CFG, destructor unwinding, noexcept, and whole-program closed-world proof are not integrated");
        items.put("source_coverage_gate", "FAIL_CLOSED_PARTIAL: Clang AST audit excludes recognized exception and concurrency functions with C013/C014; custom wrappers and unrecognized APIs may evade recognition; warnings mean NOT_ANALYZED, never SAFE");
        items.put("replay", "PARTIAL: selected scalar replay requires explicit native-execution acknowledgement and is not sandboxed");
        items.put("external_cbmc", "OPTIONAL_BACKEND: CBMC bounded model checking for C/C++; checks bounds, pointer safety, signed overflow, division by zero and loop unwinding; independent result, not merged into internal proof state");
        items.put("sarif", "IMPLEMENTED: SARIF 2.1.0 for scan and verify");
        items.put("operations", "IMPLEMENTED: doctor, JSON output, stable archive naming, SHA-256 and CycloneDX SBOM");
        items.put("benchmarks", "REGRESSION_FIXTURES_ONLY: curated internal fixtures validate named contracts; the real-world CVE intake corpus has no vulnerable revision fixtures or independent reviews and is not an accuracy benchmark");
        items.put("release_scope", "STABLE_BOUNDED_SCOPE: release 3.0.0 documents and supports only the explicitly implemented language and analysis subset; unsupported semantics remain excluded or INCONCLUSIVE");
        items.put("mathematical_specifications", "DOCUMENTED: abstract domains, transfer functions, Cross-TU build compatibility, pointer-effect summaries, memory SSA joins and symbolic verification assumptions are indexed in docs/specification/MATHEMATICAL_FOUNDATIONS.md");
        if (format.equals("json")) {
            Map<String,Object> root = new LinkedHashMap<>(); root.put("schema", "avntsd-capabilities/1");
            root.put("tool", "avntSD"); root.put("version", Engine.VERSION); root.put("capabilities", items);
            out.println(Json.write(root, true));
        } else {
            out.println("avntSD " + Engine.VERSION + " - capability matrix");
            items.forEach((key, value) -> out.println(String.format(Locale.ROOT, "%-22s %s", key.toUpperCase(Locale.ROOT), value)));
            out.println("Unsupported or incomplete semantic paths are never interpreted as verified.");
        }
        return 0;
    }
}
