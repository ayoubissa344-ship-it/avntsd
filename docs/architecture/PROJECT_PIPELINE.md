# Project pipeline

## Purpose

Specifies the manifest-driven project pipeline.

## Scope

Covers plan construction, execution through the shared analyzer and coverage reporting.

## One analysis core

avntSD has one normalized analysis path. Local source scanning, authored AVIR and partial Git intake are source adapters. They produce or load AVIR, preserve diagnostics and provenance, and delegate analysis to the shared `Analyzer`, abstract heap, rule evaluator, Cross-TU memory pass and shared report/evidence model. The Control Room is a CLI-backed presentation client; it does not host a second analyzer.

Optional solver/model-checker integrations remain explicitly selected backends. Their verdicts and bounds are identified in the report rather than silently combined with core analyzer results.

## Execution

`avntsd pipeline <project-root>` defaults to `PLAN_ONLY`: it inventories source and IR candidates, validates the project catalog and emits a deterministic contract schedule. It does not claim that candidate files were analyzed.

With `--execute --rules <file-or-directory>`, the pipeline loads authored AVIR where present or runs the Clang frontend, computes compatible project memory summaries, and invokes the same Analyzer used by ordinary source scanning. Findings and diagnostics are linked into the evidence graph. Coverage counts loaded and analyzed IR modules, not every discovered source file.

```sh
avntsd pipeline ./project --execute --rules ./rules --format json
avntsd pipeline ./project --execute --rules ./rules --clang clang++ --compile-commands ./compile_commands.json
```

## Cross-TU integration

Only complete build-identity groups are eligible. External canonical direct calls must resolve to exactly one definition in the compatible group. Supported pointer-parameter effects are applied to the caller's abstract heap. The evidence graph contains call effects, memory locations, uses, definitions, conservative havoc and phi nodes at represented CFG joins.

The integrated domain remains restricted to pointer-parameter effects. Cross-TU globals, arbitrary alias sets, indirect calls, virtual dispatch, ODR/linker behavior and complete C++ ABI semantics are not implemented. See [Cross-TU Memory SSA Mathematics](../specification/CROSS_TU_MEMORY_SSA.md).

## Git intake

`avntsd scan-git` uses a blobless partial clone, selects C/C++ files from a remote tree, materializes selected source blobs plus recursively reachable in-repository headers, then invokes Clang and the shared Analyzer. It reports selected and omitted files. It does not download the full repository by fallback. The current intake does not recreate complex build systems or all generated dependencies; V8-class analysis therefore remains a targeted, build-provenance-dependent effort. See [Git Partial Scanning](../reference/GIT_SCANNING.md).

## Coverage and trust

The product maintains separate registries for language semantics and security tasks:

- `contracts/language-semantics.json` tracks AST feature parsing, lowering, semantic status and tests.
- `contracts/security-task-registry.json` tracks targeted vulnerability tasks, acceptance criteria, tests and limitations.

`VERIFIED` is a property-scoped statement over the supplied rules, supported AVIR, active target profile and modeled paths. It is not a repository-wide security certificate.

## Stable-release exit criteria

The stable `3.0.0` scope is frozen around the declared language profile, supported Cross-TU pointer effects, targeted task packs, partial Git intake, reproducible package, mathematical specifications and regression validation. Features outside that explicit scope are future-version work, not an endlessly expanding precondition to release.
