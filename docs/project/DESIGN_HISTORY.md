# Design history

## Purpose

Records the sequence of engineering changes that shaped avntSD and the design principle that governed them.

## Scope

Covers the architecture-level evolution from the first IR prototype to the current release. Shipped behavior per version is in [Release notes](RELEASE_NOTES.md); file-level changes are in the root `CHANGELOG.md`. Each stage is summarized by what it added, not by the checks that were run.

## Timeline

| Stage | Engineering change |
|---|---|
| 0.1 | Hand-authored IR, function-level models, and rule experiments. |
| 0.2 | Clang JSON AST ingestion and normalized control-flow graph generation. |
| 0.3 | Reaching definitions, use-def links, and constant propagation. |
| 1.0 | CLI foundation, bounded symbolic execution, SMT-LIB2, and Z3 integration. |
| 1.1 | Explicit loop CFG construction and supplied loop-induction obligations. |
| 2.0 | Advanced model kernels for integer semantics, memory, calls, control effects, and replay. |
| 2.1 | Stable product identity, SARIF, resource controls, SBOM, and reproducible packaging. |
| 2.2.0 | Clang-derived types carried into IR and selected typed memory/SMT/replay paths. |
| 2.3.0 | Integer conversion-rank corrections, structured CLI reports, and replay evidence improvements. |
| 2.4.1 | Allocation-site summary identities; conservative alias and update semantics. |
| 2.5.0 | AbstractHeap-backed symbolic scalar memory transfers and initial loop-invariant candidate generation. |
| 2.6.0 | Clang-derived field/array/allocation operations, lifetime checks, and expanded monotone loop candidates. |
| 2.7.0 | Local abstract heap integrated into the interval-analysis state. |
| 2.8.0 | Complete nested pointer may-effect summaries applied to interval call transfer; expanded LP64 integer conversion matrix; CVE provenance gates. |
| 2.9.0 | Fail-closed Clang source feature gate; 50-record staged CVE intake corpus. |
| 2.9.1 | Expanded Clang source audit for async concurrency, coroutines, and non-local control transfer. |
| 2.9.2 | C17 translation-unit intake alongside the existing C++17 path. |
| 2.9.3 | Per-translation-unit compilation database intake for configured Clang AST parsing. |
| 2.9.4 | Project-wide canonical-symbol direct call graph across translation units, with conservative unresolved/ambiguous handling. |
| 2.9.5 | CLI-backed Local Control Room, canonical project symbol index, and cross-translation-unit scalar/pointer summary reporting. |
| 2.9.6 | Runtime JSON project catalog, contract graph, corpus admission accounting, and Control Room registry view. |
| 3.0.0 build integration | GN/Ninja compilation database export and validation. |
| 3.0.0 build provenance | Build-aware project summaries and compatibility gates. |
| 3.0.0 analysis integration | Shared analysis engine, bounded Cross-TU Memory SSA, language registry, security tasks, and Git partial scanning. |
| 3.0.0 | Stable bounded release: shared analyzer, language registry, security task profiles, partial Git intake. |
| 3.0.1 | Mixed authored-IR and source projects, solver output limits, atomics gates, V8 review profile. |
| 3.1.0 | MIT license, optional native hashing library, authenticated AST cache, parser and Git-intake hardening. |
| 3.2.0 | Command decomposition, `SolverBackend` and `Frontend` extension points, enforced package layering. |

## Design principle

avntSD must not produce a reassuring result merely because it failed to understand the source. Each model states what it represents, which assumptions it relies on, and where its authority ends. `VERIFIED` is a scoped statement about one property under one represented model, not a certificate that an entire program is secure.

## Limitations

The timeline is reconstructed from retained sources, fixtures and release notes. It does not claim commit-level precision.

## References

- [Release notes](RELEASE_NOTES.md)
- [Architecture overview](../architecture/OVERVIEW.md)
