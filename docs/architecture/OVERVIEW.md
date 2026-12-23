# Architecture overview

## Purpose

Describes the analysis pipeline and the shared contracts that connect frontends, the semantic core, analyses, verification and reporting.

## Scope

Covers the runtime architecture. Package layering and extension points are specified in the layering and extension-point documents.

## Analysis pipeline

```text
C++ translation units
  |  Clang JSON AST + target ABI probe
  v
ClangFrontend
  |  typed source facts, source locations, supported CFG
  v
Normalized IR <---- legacy hand-authored IR remains loadable
  |
  +-- SemanticCore
  |     +-- source type index and return types
  |     +-- points-to inventory and alias classification
  |     +-- memory-effect inventory
  |     +-- cyclic CFG regions
  |
  +-- scan
  |     +-- concrete interpretation
  |     +-- interval abstract interpretation
  |     +-- reaching definitions / use-def / constants
  |
  +-- verify
        +-- path-sensitive symbolic state
        +-- supported local pointer and memory effects
        +-- Clang-typed QF_BV subset
        +-- signed-overflow obligations
        +-- SMT-LIB2 / Z3 queries
        +-- evidence / model / optional native replay
```

## Shared semantic contracts

- `ir` is the frontend-independent exchange layer. It stores source locations, control-flow blocks, operations, and optional `ValueType` metadata. Older untyped IR remains readable; missing type information is not inferred from a variable name.
- `semantic.SemanticCore` builds the common semantic index used by the `semantic` command. It reports source types, return types, flow-insensitive points-to sets, alias facts, memory operation counts, and cyclic CFG blocks.
- `semantic.AbstractHeap` provides a finite-path, field-sensitive abstract heap domain with explicit top, may-alias classification, strong/weak updates, join, partial order, widening, and freed-lifetime tracking. `ClangFrontend` lowers a bounded subset of local object/member paths, array indices, scalar pointer dereferences, and trivial-type allocation/deallocation into typed IR. `SymbolicVerifier` carries this same immutable state along each path. Unknown, wildcard, may-alias, uninitialized, and freed accesses remain inconclusive. Pointer arithmetic, globals/escapes, ownership, non-trivial object lifetime, and general C++ memory semantics remain excluded. The semantic JSON reports this source integration as `integrated-partial`.
- `symbolic.SymbolicVerifier` performs path-sensitive exploration. For Clang-typed functions it uses the QF_BV encoder for the documented integral grammar and the LP64 target profile. Legacy IR without source type metadata uses the mathematical-integer path.
- Both `SymbolicVerifier` and the ordinary interval-analysis state use `AbstractHeap.State` for the represented local address, pointer-copy, field/index, load/store, allocation, and lifetime operations. The interval solver applies complete same-module summaries and build-compatible Cross-TU canonical external-call pointer effects at call sites. Cross-TU constant writes update the caller abstract heap; unsupported argument mappings, incomplete summaries and mutating alias collisions invalidate precision.
- `analysis` contains reaching definitions, use-def, concrete interpretation, and interval analysis. These analyses consume normalized IR and conservatively invalidate facts for memory effects they do not model.
- `analysis.ProjectFunctionIndex` builds an analysis-time index of lowered project functions keyed by source translation unit, display name, and Clang-derived canonical symbol. `analysis.InterproceduralAnalysis` and `analysis.InterproceduralMemoryEffects` use this index for supported project-wide scalar return and pointer may-effect summaries. In `pipeline --execute` and the shared `Analyzer`, pointer-effect summaries are partitioned by complete compiler/build identity and applied to caller abstract-heap transfer. The evidence graph emits memory uses, definitions and phi nodes at represented CFG joins. Unresolved and ambiguous targets remain explicit. Branches, recursion, unsupported operations/arguments and unmodeled globals invalidate summary completeness.
- `analysis.LoopInvariantInference` emits explicitly unproved candidates for a narrow monotone scalar-loop shape: one conditional header, normalized `<`, `<=`, `>`, or `>=` guard, a matching unit increment/decrement, a unique pre-loop initialization, and no non-assignment effects in the loop SCC. Candidate formulas account for a skipped loop. It rejects noncanonical or side-effecting shapes. `analysis.LoopInvariantVerifier` separately checks initiation, preservation, and exit obligations; candidate generation never changes a result to `VERIFIED`.
- `analysis.CounterexampleReplay` compiles and executes a native harness with UBSan. It is native execution, not a sandbox.

## Project symbol and report integration

`ProjectFunctionIndex` is the current cross-translation-unit symbol registry. It joins canonical direct-call identities across the loaded translation units and provides unique, unresolved, or ambiguous resolution outcomes. The project call graph, scalar summary pass, and pointer may-effect pass share this index. The report schema is `avntsd-interprocedural/6`. This is a restricted integration boundary over normalized modules. The current Memory SSA graph covers admitted cross-TU pointer-parameter call effects and represented CFG joins, not every global, heap object or source load/store. It is not a complete C++ linker/ODR implementation.

The ordinary `scan` path, `pipeline --execute`, and `scan-git` all load their selected AVIR modules through the same `Analyzer`; that shared route constructs or receives the project memory model and applies supported build-compatible pointer effects to the abstract-heap transfer. The local Control Room is only a presentation/command bridge over these same CLI paths. `verify` retains its path-sensitive symbolic/SMT backend, while semantic inspection and dataflow commands expose specialized views of the same normalized IR and analysis contracts; these are analysis passes, not independent product rule engines. Project context is limited to the translation units actually supplied to the invocation. Unsupported alias, global, indirect-call and full C++ semantics remain fail-closed.

## Local Control Room integration

`web.LocalControlServer` serves the bundled HTML and SVG resources and delegates analysis actions to the real CLI entrypoint. It is loopback-only, fixed-project-root, command-allowlisted, and does not expose an arbitrary shell. The browser layer is a presentation and interaction client; it does not own a second parser, rule engine, solver, or synthetic finding database. See [`LOCAL_CONTROL_ROOM.md`](CONTROL_ROOM.md) for endpoint schemas and operational limits.

## Abstract heap invariants

The abstract heap is defined in [`ABSTRACT_HEAP.md`](../specification/ABSTRACT_HEAP.md). Its core safety rules are:

1. Unknown is top, never an empty set.
2. A store is strong only for one known abstract target.
3. Multiple possible targets require weak updates.
4. An unknown write may affect every later read.
5. A `NO_ALIAS` result requires every candidate pair to be disjoint.
6. Missing path facts cannot be used as evidence of safety.

## Result interpretation

`VERIFIED` is scoped to the selected rule, explored feasible paths, normalized IR, target profile, and listed assumptions. It is not a whole-program proof. `VIOLATION` may describe a property counterexample or modeled undefined behavior such as signed overflow. `INCONCLUSIVE` means the tool could not establish a conclusion. Integrations must not remap it to a clean result.

## Evidence

Symbolic reports preserve source and rule hashes, IR hash, solver version, path trace, SMT query by phase, model where available, assumptions, and replay outcome. Typed native replay also records source parameter types, compiler selection, execution mode, and generated harness. This makes the action reviewable; it does not make execution isolated.

## Product integration model

The current implementation has local and partial-Git source intake, normalized AVIR, canonical direct-call resolution, build-compatible pointer-effect transfer, a restricted Cross-TU Memory SSA evidence graph and project-level reporting. It does **not** implement complete C++ symbol/linker semantics, global-memory SSA, arbitrary pointer aliasing, or project-wide path-sensitive symbolic execution. The project call graph resolves only unique exact-name definitions; ambiguous and unresolved targets remain explicitly classified. These boundaries are part of the current architecture, not details to hide in release notes.

The intended product pipeline is:

```text
CLI / API
   |
   v
Project Manifest + Compilation Database
   |
   v
Project Model (translation units, toolchain, target, provenance)
   |
   v
Language Frontends -> Typed IR + Diagnostics
   |
   v
Canonical Symbol Graph + Project Dependency Graph
   |
   v
Analysis Scheduler
   |-- concrete and abstract interpretation
   |-- points-to and memory analysis
   |-- interprocedural summaries
   |-- symbolic verification and solver orchestration
   |-- rule and policy evaluation
   |
   v
Shared Evidence Model
   |
   v
JSON / SARIF / CLI / CI integrations
```

This diagram describes the target integration contract. It must not be read as a claim that every box is already implemented as one runtime service. Current implementation status is tracked by the subsystem manifests and release-specific validation reports.

### Integration invariants

1. **One project identity:** all translation units, compiler invocations, target assumptions, source hashes, and diagnostics belong to one explicit project model.
2. **One canonical symbol identity:** display names are not linker identities. Resolution must preserve language linkage, namespace/scope, overload signature, internal linkage, declaration/definition state, and ambiguity.
3. **One typed IR contract:** frontend-specific facts are normalized without discarding source provenance or unsupported-operation diagnostics.
4. **One analysis scheduler:** analyses declare required facts, produced facts, dependencies, resource budgets, and conservative fallback behavior.
5. **One evidence vocabulary:** findings, proof obligations, diagnostics, assumptions, counterexamples, and inconclusive paths use shared typed records.
6. **One reporter boundary:** JSON and SARIF render evidence; they do not independently infer whether a result is safe or verified.
7. **Manifest-backed ownership:** each subsystem declares its files, contracts, documentation, CLI surfaces, and dependencies in its directory manifest.

### Planned integration sequence

The sequence is intentionally dependency-driven:

1. canonical project and translation-unit model;
2. canonical C/C++ symbol identities and declaration/definition resolution;
3. unified project IR with cross-reference validation;
4. shared evidence and diagnostic model;
5. analysis scheduler and declared pass dependencies;
6. expand Cross-TU Memory SSA from pointer-parameter effects to source-derived globals and broader alias classes;
7. add build-system-aware repository integration and broader C++ AST lowering;
8. bounded project-wide symbolic execution and replayable evidence.

Do not implement later stages by passing ad hoc JSON between otherwise independent engines. Each stage must define a versioned contract and tests before downstream consumers depend on it.

## Language and task registries

`contracts/language-semantics.json` is the canonical AST-feature inventory for C17/C++17 parsing, lowering and analyzer semantics. `contracts/security-task-registry.json` records targeted security tasks, acceptance criteria and executable tests. Inspect language status with `avntsd language-support`; validate both registries with their linked scripts.

## Git repository intake

`scan-git` uses `blob:none` partial clone, materializes selected source blobs and reachable in-repository headers, and invokes the same Clang frontend and shared analyzer. It is a selective intake mechanism, not an automatic build-system reproducer. Generated headers, exact compiler flags, templates, inline definitions and large-repository target selection remain important limits.
