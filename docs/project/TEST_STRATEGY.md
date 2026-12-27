# Test Strategy and Evidence Policy

## Purpose

The test system establishes narrowly scoped evidence about avntSD behavior. It is not a count of scripts and it is not a proxy for vulnerability-detection accuracy. Every test must identify the contract it exercises and the boundary of the conclusion it supports.

## Scope

Covers test layers, evidence rules, regression execution and corpus policy.

## Required test layers

| Layer | Required evidence | Typical location |
|---|---|---|
| Unit | Deterministic behavior of a class or function | `src/test/java/com/avntsd/unit/` |
| Domain contract | Lattice laws, alias relations, transfer invariants, lifetime rules | `src/test/java/com/avntsd/contracts/` |
| Frontend | AST lowering, source locations, diagnostics, unsupported syntax | `src/test/resources/` plus frontend tests |
| IR contract | Schema, type, CFG, and reference integrity | IR tests and versioned fixtures |
| Subsystem integration | Correct composition of analysis domains and conservative fallbacks | `scripts/smoke-*.sh` |
| Project integration | Multiple translation units, build provenance, project symbol identity, ambiguity, scalar summaries, and pointer may-effect mapping | project-level fixtures and CLI integration |
| CLI/report | Argument contract, exit status, JSON/SARIF schema, determinism, browser-to-CLI contract | CLI tests and smoke scripts |
| Differential | Valid comparison against an independent compiler or solver | explicitly versioned differential tests |
| Property/metamorphic | Invariants across generated or transformed inputs | property-test packages |
| Regression | Reproduction of a previously observed defect | named regression fixtures |
| Performance | Reproducible workload, environment, time and memory bounds | `benchmarks/` |
| Negative | Unsupported or ambiguous input remains diagnostic or inconclusive | negative frontend and semantic fixtures |

JUnit unit tests live under `src/test/java/com/avntsd/unit/`; JUnit integration tests live under `src/test/java/com/avntsd/integration/`; executable domain contracts live under `src/test/java/com/avntsd/contracts/`; bounded Java contract tests are classified under `src/test/java/com/avntsd/unit/` and named for their verified analysis domain. Shell smoke scripts, source fixtures, and benchmark data remain separate evidence forms. These are different evidence forms and must not be counted as interchangeable tests. New test code must follow the naming and ownership rules in `docs/project/ENGINEERING_STANDARDS.md`.

## Current executable entry points

The maintained orchestration entry points are:

```sh
scripts/build.sh
scripts/validate-manifests.py
scripts/smoke-compilation-database.sh
scripts/smoke-project-call-graph.sh
scripts/smoke-project-summaries.sh
scripts/smoke-cross-tu-memory-ssa.sh
scripts/smoke-symbol-keyed-summaries.sh
scripts/smoke-local-control-room.sh
scripts/smoke-c-frontend.sh
scripts/smoke-source-feature-gate.sh
scripts/smoke-heap-domain.sh
scripts/smoke-abstract-memory-analysis.sh
scripts/smoke-interprocedural-memory.sh
scripts/smoke-interprocedural-memory-transfer.sh
scripts/smoke-cpp-integral-conversions.sh
scripts/smoke-cpp-memory.sh
scripts/smoke-loop-frontend.sh
scripts/smoke-loop-inference.sh
scripts/smoke-loop-proofs.sh
scripts/smoke-symbolic-heap.sh
scripts/smoke-concurrency-model.sh
scripts/smoke-control-effects.sh
scripts/smoke-product-cli.sh
scripts/smoke-semantic-core.sh
scripts/test-analysis-domain-contracts.sh
scripts/smoke-git-partial-scan.sh
scripts/smoke-external-engine.sh
scripts/validate-real-world-corpus.py
scripts/benchmark.sh
scripts/regression-suite.sh
```

This list is an execution index, not a claim that every layer above is complete. In particular, the presence of a script does not establish broad language coverage, and the current corpus intake records are not independently reproduced vulnerability cases.

## Test result semantics

- `PASS`: all assertions in the named test completed successfully.
- `FAIL`: at least one required assertion failed.
- `SKIP`: the test intentionally did not execute under a documented condition.
- `TIMEOUT`: execution exceeded its configured time budget; this is not a pass.
- `NOT_RUN`: no execution evidence exists for the current validation run.
- `INCONCLUSIVE`: the analyzer cannot establish either the property or its violation within the modeled semantics.
- `DIAGNOSTIC`: the input or operation was rejected or explicitly excluded by a documented frontend/analysis gate.

These statuses are not interchangeable. In particular, an inconclusive result is not a safe result, and a skipped test is not a successful test.

## Fixture provenance

`src/test/resources/` contains internally authored fixtures unless a fixture explicitly declares otherwise. `tests/corpus/internal-synthetic/manifest.json` is the provenance registry for synthetic regression scenarios. `tests/corpus/real-world-candidates/manifest.json` is an intake and provenance tracker, not a benchmark of detected vulnerabilities. Its entries must not be described as analyzer detections or independently validated cases.

External source code, tests, and proof-of-concept material require immutable revision pinning, license review, provenance recording, and approval before inclusion. No corpus expansion may bypass those requirements.

## Evidence rules

1. A test proves only its explicit assertions.
2. A build proves compilation, not semantic correctness.
3. A frontend test proves only the constructs and compiler configuration it exercises.
4. A synthetic fixture is not evidence of real-world vulnerability recall.
5. A benchmark baseline is not an accuracy benchmark unless it has a defensible ground truth and independent labeling.
6. Differential agreement is meaningful only when both tools model the same language semantics and configuration.
7. Any source operation omitted from the IR must be diagnosed or make the affected result inconclusive.
8. Full regression claims require a completed run. Timeouts and unavailable dependencies must be reported explicitly.

## Execution reports

Execution-specific outcomes are generated artifacts, never design content. A generated report contains the source archive hash, tool versions, operating environment, exact commands, start and end times, and per-test status (`PASS`, `FAIL`, `SKIP`, `TIMEOUT`, `NOT_RUN`). Architecture and domain documents MUST NOT contain run results, timings, environment descriptions or rolling PASS/FAIL lists.

## Regression runner and reports

`scripts/regression-suite.sh` delegates to `scripts/run-regression.py`. The runner executes the declared plan with a per-test timeout (`AVNTSD_TEST_TIMEOUT_SECONDS`, default 120), isolates and terminates timed-out process groups, continues with independent tests, and writes one log per test plus a machine-readable `avntsd-regression-report/1`-style report under `build/validation/`. The report includes the source-tree SHA-256, toolchain versions, exact commands, durations, exit codes, and `PASS`/`FAIL`/`TIMEOUT` statuses. The latest report is `build/validation/latest.json`. A timeout or failed test makes the overall runner exit nonzero. Generated reports are execution artifacts and are not committed as design documentation.

## Subsystem contracts

- `scripts/test-architecture.sh` checks the package layer model: no dependency against the layer direction, no package cycle, no direct use of an implementation that must be reached through its interface, and size limits. Its self-check proves that every rule detects its violation. See [Layering](../architecture/LAYERING.md).
- `scripts/test-extension-points.sh` checks that solver backends, frontends and commands can be registered and used without Z3 or Clang, that duplicate and malformed identifiers are rejected, that an undecided solver answer can never produce `VERIFIED` or `VIOLATION`, and that the reported query ledger equals the queries a backend received on every kind of return. See [Extension points](../architecture/EXTENSION_POINTS.md).

- `smoke-project-call-graph.sh` checks unique canonical resolution, duplicate-definition ambiguity, overload-specific identity, and translation-unit-local internal linkage.
- `smoke-project-summaries.sh` checks supported cross-translation-unit scalar substitution and pointer write-effect propagation, plus contract-level ambiguity behavior, including an `UNKNOWN` may-effect rather than a guessed pointer effect for an ambiguous target.
- `smoke-cross-tu-memory-ssa.sh` verifies compatible cross-TU pointer transfer, downstream phi use, alias-collision invalidation, and build-configuration mismatch rejection.
- `smoke-symbol-keyed-summaries.sh` checks symbol-keyed summary behavior independently of project-level linking.
- `smoke-local-control-room.sh` checks the actual HTTP-to-CLI bridge, API contracts, real scan and SARIF results, allowlisted actions, origin validation, source path confinement, and the bundled brand asset.

The presence of these tests does not make the project symbol model a full linker or the Control Room an authenticated remote service.

## Machine-readable artifact contracts

The repository JSON corpus and project manifests are executable engineering inputs, not passive documentation. The regression plan runs `validate-json-artifacts.py` to reject duplicate object keys and non-standard numeric constants, `validate-manifests.py` to verify directory inventories and references, and `smoke-project-catalog.sh` to exercise the runtime catalog command. The local Control Room contract also requests `/api/catalog` and checks the same registry data path. These checks do not promote CVE intake records into evaluated findings or convert the curated benchmark into independent accuracy evidence.
