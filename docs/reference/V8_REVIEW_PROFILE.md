# V8 Security Review Profile

## Purpose

This profile defines a reproducible, evidence-led workflow for reviewing the V8 JavaScript and WebAssembly engine with avntSD. It identifies security-relevant subsystems, the build provenance needed for a meaningful analysis, and the semantic conditions that must prevent unsupported code from being reported as clean.

## Scope

This profile is a target-specific review specification, not a claim that avntSD currently supports the complete V8 codebase or that a V8 vulnerability has been discovered. It covers selected C/C++ translation units and properties that can be represented by the current bounded frontend and analysis domains. Any source excluded by the C/C++ feature gates, build configuration, translation-unit limits, missing generated headers, or unresolved semantics remains outside the analysis result.

## Target subsystems

The following source areas are review priorities. They are focus areas for triage and rule design, not assertions that every file in each directory can currently be analyzed.

| V8 source area | Security questions to investigate |
|---|---|
| `src/sandbox/` | Are sandbox-relative offsets, indices, tags, and pointer-table lookups validated before use? Can integer conversion or offset arithmetic escape the intended sandbox range? |
| `src/objects/` and `src/heap/` | Are object sizes and element bounds preserved across allocation, resizing, garbage collection, write barriers, and object-layout transitions? Are handles and references used within valid lifetimes? |
| `src/handles/`, `src/api/`, and `include/` | Do embedder-facing APIs preserve ownership, handle-scope, lifetime, and validation requirements across trust boundaries? |
| `src/compiler/`, `src/codegen/`, and `src/builtins/` | Do optimized paths preserve bounds, type, and representation assumptions across lowering, speculation, deoptimization, and fallback paths? |
| `src/wasm/` | Are memory indices, sizes, page arithmetic, conversions, and bounds checks consistent across validation, compilation, and execution? |

The V8 sandbox uses bounded address-space and pointer-management mechanisms. Those mechanisms make pointer-table integrity, offset validation, and sandbox-boundary transitions high-value review topics; they do not make every pointer operation in the repository equivalent or automatically analyzable by avntSD.

## Required build provenance

A review run MUST record all of the following before findings are interpreted:

1. Exact V8 Git commit and repository remote.
2. GN arguments and the exact GN output directory.
3. Compiler executable, compiler version, target triple, ABI, sysroot, and relevant toolchain identity.
4. A compilation database generated from the same configured build directory, with its SHA-256 hash and entry count.
5. Selected translation units, excluded translation units, and the reason for every exclusion.
6. Generated-header availability and the build steps that produced those headers.
7. The avntSD version, ruleset hash, solver version, analysis limits, and report hash.

A compilation database must come from the configured GN/Ninja build, not from hand-written or guessed compiler flags. The V8 source checkout guide uses `depot_tools` and `fetch v8`; after configuration, the IDE/build documentation describes deriving `compile_commands.json` from Ninja's compilation database output. See the official [V8 source checkout guide](https://v8.dev/docs/source-code), [GN build guide](https://v8.dev/docs/build-gn), and [IDE setup guide](https://v8.dev/docs/ide-setup).

## Suggested review sequence

1. Pin the V8 commit and create a reproducible GN build configuration.
2. Generate the compilation database from that exact build directory and validate it with `avntsd`.
3. Run a source inventory and frontend-only intake first. Review every error, warning, unsupported construct, missing header, and omitted translation unit.
4. Select a bounded subsystem and a small set of directly related translation units. Preserve exact source and build provenance.
5. Analyze only properties whose relevant operations are represented by the current AVIR and abstract domains.
6. Trace candidate findings to source, build command, rule, interprocedural effect summary, and a reproducible witness or proof obligation.
7. Independently reproduce every candidate against the exact V8 revision before classifying it as a confirmed vulnerability.

The partial Git intake command is useful for triage, but it is not a replacement for a build-derived compilation database. For V8, the primary path is a local checkout and `pipeline --execute` with the actual build's `compile_commands.json`.

## Security properties for bounded analysis

The initial review should prioritize the following property families where the source is lowered and the rule's assumptions are satisfied:

- Integer overflow, signedness changes, narrowing conversions, and size calculations feeding allocation or bounds checks.
- Constant and represented array/member bounds, including index and offset calculations.
- Supported local allocation/deallocation and lifetime paths, including represented use-after-free cases.
- Direct cross-translation-unit pointer-parameter writes and supported memory effects where compiler, ABI, standard, and build fingerprints match.
- Unknown external effects, ambiguous aliases, unresolved calls, and unsupported control flow remaining explicitly inconclusive.
- Consistency between a validated condition and subsequent use of the value or pointer it protects.

A rule must identify the exact source operation, target types, assumptions, and required dataflow or memory evidence. Demo rules are not a V8 security ruleset. Rules must be reviewed against the target source and must not promote an unmodeled operation to a clean result.

## Hard semantic gates in the current analyzer

The following capabilities are not complete and MUST be treated as blockers or explicit partial coverage when relevant to a selected V8 subsystem:

- C17 and C++17 profiles are partial. Other language standards are rejected rather than silently downgraded.
- Template instantiations, inline/header definitions, full overload/ODR/linker behavior, and complete generated-header/build-graph reconstruction are not general supported inputs.
- Indirect calls, function pointers, complete virtual dispatch, and broad dynamic call targets are not modeled comprehensively.
- C++ object lifetime, non-trivial construction/destruction, exception unwinding, and destructor-driven control flow are incomplete or gated.
- C11 atomics, C++ atomics, compiler atomic builtins, memory orders, fences, and the full concurrency model are gated rather than analyzed as ordinary scalar operations.
- Global/static arbitrary aliases and whole-program Cross-TU Memory SSA are incomplete. The implemented Cross-TU transfer is restricted to represented direct-call pointer-parameter effects under compatible build identities.
- General pointer arithmetic, arbitrary heap aliasing, and complete sandbox-pointer provenance are not claimed.

An error or warning in any selected translation unit downgrades the coverage state. A missing translation unit, generated header, compile command, or required semantic model must never be presented as a clean scan.

## Result classification and evidence

- `VIOLATION` or a candidate finding is a lead requiring source-level validation; severity and confidence must reflect available evidence.
- `VERIFIED` applies only to the selected rule, supported model, and documented assumptions. It does not establish whole-function, translation-unit, repository, or V8 correctness.
- `INCONCLUSIVE`, `PARTIAL_WITH_WARNINGS`, `PARTIAL_WITH_ERRORS`, and blocked intake states are material outcomes and must remain in JSON/SARIF reports.
- A V8 issue is confirmed only after independent reproduction on the pinned revision and build configuration, with a minimized reproducer or an equivalent source-level proof and responsible disclosure review.

## Validation status

This profile has not been validated against V8 source. A V8 checkout and a V8 build-derived `compile_commands.json` are prerequisites that this repository does not contain. Until a run on a pinned revision with real build provenance exists, V8 compatibility is not established, and the absence of V8 findings means that no analysis took place, not that V8 has no vulnerabilities. The machine-readable gate is recorded in `contracts/v8-security-review-profile.json`.

## Release boundary

This profile makes V8 analysis more disciplined and reproducible; it does not add missing C++ semantics by documentation alone. V8-specific automated rules, deeper frontend lowering, template/inline support, alias-aware global memory, indirect/virtual call effects, and complete build integration require separate implementation and regression evidence before they can be marked supported.
