# Interprocedural Function and Memory Summaries

## Purpose

`InterproceduralAnalysis` and `InterproceduralMemoryEffects` compute bounded summaries over the normalized IR. A project invocation can now resolve supported direct calls across translation units through `ProjectFunctionIndex`. The project index is an analysis-time symbol registry; it is not a complete compiler linker or a persistent unified project IR.

A pointer may-effect summary is:

\[
E(f,p) \subseteq Path \times \{READ, WRITE, DEALLOCATE, ESCAPE, UNKNOWN\}
\]

Examples:

- `buffer:READ` means the function may read through the formal pointer;
- `record.field(length):WRITE` means a write may occur through that member;
- `p[*]:DEALLOCATE` records a deallocation through an imprecise derived path;
- `p[*]:UNKNOWN` means an unresolved operation may affect the formal pointer.

Scalar return summaries are a separate relation and are not implied by memory purity.

## Scope

Covers scalar return summaries and pointer-parameter may-effect summaries, within one module and across the translation units of a project.

## Project symbol identity

For each lowered function, `ProjectFunctionIndex` records a project-qualified identity with the source translation unit, display name, and Clang-derived canonical symbol. The identity is suitable for matching normalized functions and report rows across the loaded project.

Resolution follows conservative rules:

1. A canonical direct-call symbol resolves only when it identifies one unique lowered definition.
2. A missing canonical definition stays `UNRESOLVED`.
3. Multiple definitions for the same canonical identity stay `AMBIGUOUS`.
4. Internal-linkage functions remain translation-unit scoped.
5. Legacy calls with no symbol metadata may use display-name fallback only when that display name is unique in the project.
6. A display-name fallback is not used to override a present but unresolved or ambiguous canonical symbol.

This covers supported direct-call identities, including the tested overload case. It does not implement full C++ name lookup, ODR diagnostics, linker symbol resolution, templates, virtual dispatch, function-pointer targets, weak/COMDAT selection, LTO, or all inline linkage behavior.

## Summary construction

The project-level `analyzeProject(...)` paths use the same project symbol registry for scalar return summaries and pointer-parameter may-effects. A supported caller can substitute a uniquely resolved acyclic callee summary across translation units. Memory effects are mapped from a callee's formal pointer paths through represented direct-variable actual arguments into the caller's pointer provenance.

Supported pointer origins are propagated through represented `PointerCopy`, `HeapField`, and `HeapIndex` IR operations. Direct reads, writes, heap reads/writes, deallocation, and returned pointers contribute may-effects. The project report includes project-qualified function identities and distinguishes resolved, unresolved, and ambiguous relationships.

The summary grammar is deliberately narrower than arbitrary C++:

- supported direct calls with canonical symbols;
- the represented integer/scalar return subset;
- direct variable pointer arguments with tracked provenance;
- represented field and array-index paths;
- acyclic, single-path functions for summaries marked complete.

Branches, cyclic CFGs, recursion, unsupported operations, unmapped arguments, unmodeled global/external state, or incomplete callees prevent a complete summary. When a pointer effect cannot be resolved, the project memory summarizer preserves uncertainty with an `UNKNOWN` may-effect for the tracked caller pointer parameter rather than guessing between targets or treating the effect set as empty.

## Consumer boundary

`avntsd interprocedural <project> --format json` emits `avntsd-interprocedural/6`. Its project section includes the canonical project call graph and supported project-wide scalar and pointer may-effect summary rows.

The ordinary `scan`/interval-transfer path still consumes module-local summary tables. Project-wide summaries are currently exposed by the `interprocedural` report and are **not yet applied automatically to every scan or verify operation**. The user interface displays those actual report results; it does not synthesize project-wide proof coverage.

For the ordinary interval call transfer, only complete same-module acyclic pointer summaries are consumed. At a call site, formal pointer paths are mapped through direct variable arguments; `READ` preserves memory, `WRITE` and `ESCAPE` invalidate the affected cell, and `DEALLOCATE` updates lifetime state. An incomplete local summary, unresolved call, non-variable argument, or malformed path causes conservative loss of heap precision. Unmodeled global/external references also make a summary incomplete.

These are may-effect summaries, not proofs that a function has no other side effects. An incomplete summary must never be interpreted as an empty summary.

## Contract tests

Run the project and module contracts:

```sh
scripts/smoke-project-call-graph.sh
scripts/smoke-project-summaries.sh
scripts/smoke-interprocedural-memory.sh
scripts/smoke-interprocedural-memory-transfer.sh
scripts/smoke-symbol-keyed-summaries.sh
```

The project summary contract checks unique cross-translation-unit scalar substitution, cross-translation-unit pointer write propagation, and ambiguity behavior. The local transfer contract checks preservation/invalidation of caller heap facts and incomplete-summary fallback. These synthetic contracts establish only the tested IR and frontend subset; they are not a real-world vulnerability recall benchmark.

## Project-wide summary integration

`pipeline --execute` invokes `InterproceduralMemoryEffects.analyzeProject` only within translation-unit groups whose complete source/build provenance is compatible. The project report records cross-TU calls, propagated parameter effects, and incompleteness reasons. This does not mean that the ordinary interval transfer consumes project-level summaries: scan-state substitution remains same-module, and the project-level result is report evidence only. See `CROSS_TU_IDENTITY.md` and `PROJECT_MEMORY_SUMMARIES_MATHEMATICS.md` for the admission predicate and formal model.
