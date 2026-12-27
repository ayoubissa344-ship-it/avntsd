# Changelog

All notable changes to avntSD are documented in this file. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/). Shipped-feature summaries by version are also kept in [`docs/project/RELEASE_NOTES.md`](docs/project/RELEASE_NOTES.md).

## [Unreleased]

### Fixed

- The `solverQueries` ledger of `verify` now lists every query sent to the solver. Precondition (`WHEN`) feasibility queries were missing when the precondition was satisfiable or undecided on the Clang-typed path, and earlier queries were missing when verification ended before a return path was checked or at a late encoding rejection. Verdicts, SMT queries and other report fields are unchanged.

## [3.2.3] - 2026-12-20

### Fixed

- Clang accepts `-fwchar-type` and `-fsigned-wchar` only as cc1 options, so the 3.2.2 candidates were rejected by the driver. The signedness normalization now forwards them with `-Xclang`.
- `scripts/run-all-checks.sh` skips the sanitizer and valgrind native stages on Android targets, where the runtime's libc++ does not support them.

## [3.2.2] - 2026-12-20

### Fixed

- The signedness normalization of 3.2.1 did not take effect with every Clang. The frontend now tries four flag combinations in order (`-fsigned-char` with `-fwchar-type=int`, `-fsigned-wchar`, either or none) and uses the first that satisfies the LP64 gate. When none does, the `C008` message includes the reason of the last attempt.
- `scripts/smoke-cpp-integral-conversions.sh` compares against Clang with the same signedness flags (`scripts/clang-abi-flags.sh`), so the oracle describes the model the frontend analyzes.

## [3.2.1] - 2026-12-20

### Fixed

- Targets whose plain `char` and `wchar_t` are unsigned (aarch64 Linux, Android, Termux) were rejected by the LP64 gate with `C008`, so every translation unit failed. When only the signedness differs and the build did not choose it explicitly, the frontend now parses with `-fsigned-char -fwchar-type=int -fsigned-wchar` and reports warning `C016`. An explicit `-funsigned-char` and any real ABI mismatch are still rejected.
- `scripts/run-regression.py` starts scripts through `python3` or `sh`, so a file system without the executable bit (shared storage on Android) no longer breaks the plan.
- `scripts/build-native.sh` no longer requests `-static-libstdc++` on Android targets, which made Clang look for a missing `libc++_shared`.

### Added

- `scripts/test-frontend-abi.sh`: ABI gate contract using a scripted fake compiler.
- [`docs/project/ISSUE_REGISTER.md`](docs/project/ISSUE_REGISTER.md): known issues with impact, fix plan and status.

## [3.2.0] - 2026-12-17

### Added

- `cli.Command`, `CommandContext`, `CommandRegistry` and `UsageException`: the command line is a set of independent commands; `Main` is a launcher and `CommandDispatcher` owns exit-code policy.
- `solver.SolverBackend`, `SolverRegistry`, `SolverResult` and `SolverStatus`: solver extension interface; `Z3Solver` is the built-in backend.
- `ir.Frontend`, `FrontendRequest`, `FrontendResult`, `FrontendRegistry` and `ClangSourceFrontend`: source-frontend extension interface.
- `report.ReportFormat` and `ReportFormats`: report-format extension interface; `scan --format` resolves formats through the registry.
- `web.CommandRunner`: the Control Room receives its command runner instead of depending on the command line.
- `util.ProductInfo`: product name and version for low layers.
- Architecture contract `scripts/test-architecture.sh` (layer direction, package cycles, implementation encapsulation, size limits) with a self-check that proves every rule detects its violation, and the Maven wrapper `ArchitectureTest`.
- Extension-point contract `scripts/test-extension-points.sh`.
- Documentation: [`docs/README.md`](docs/README.md) index, layering and extension-point specifications.

### Changed

- `Main` was split into one class per command (`DoctorCommand`, `InspectCommand`, `SemanticCommand`, `DataflowCommand`, `InterproceduralCommand`, `VerifyCbmcCommand`, and others). Command names, options, output and exit codes are unchanged. `avntsd completion` now lists every registered command, and `help` is available for `validate-rule` and `version`.
- `SmtLib` and `Z3Solver` moved to `com.avntsd.solver`; `CppIntegerModel` moved to `com.avntsd.lang`; this removed the package cycles between `ir`, `analysis`, `semantic` and `symbolic`.
- Verification engines (`SymbolicVerifier`, `LoopInvariantVerifier`, `BitVectorVerification`) accept a `SolverBackend`; the executable-path overloads remain.
- `ClangFrontend` is package-private and reached through `Frontend`.
- `scripts/build.sh` falls back to `-source`/`-target` on JDKs without `--release` support.
- Documentation was reorganized into `architecture/`, `reference/`, `specification/` and `project/` with subject-based file names. Version-named validation records and per-version history files were removed; the design history is one document. Documents no longer record operational results, and the documentation validator enforces both rules.

### Removed

- `docs/VALIDATION_*.md` run records and `docs/history/`.

## [3.1.0] - 2026-12-15

### Added

- MIT `LICENSE`; project governance files (`CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`).
- Optional native library (`native/`): C++17 with a stable C ABI for SHA-256 with portable, x86 SHA-NI, AVX2 (8-lane), AVX-512 (16-lane) and ARMv8 SHA2 backends, runtime CPU detection, per-backend known-answer self-tests, a JNI shim, CMake and plain-shell builds, native tests and a benchmark. See [`docs/architecture/NATIVE_ACCELERATION.md`](docs/architecture/NATIVE_ACCELERATION.md).
- `NativeSha256` loader with explicit-path loading only, permission checks, ABI-version check and a Java-side known-answer test; `Hashing.sha256Batch` and streaming `Hashing.sha256File`.
- Authenticated AST cache (HMAC-SHA-256 with a per-user 0600 key); entries that fail verification are discarded and regenerated.
- Per-process dependency-digest memoization (`DependencyDigests`).
- Smoke tests `smoke-native-hashing.sh` and `smoke-security-hardening.sh`.
- `scripts/run-all-checks.sh`: one-command validators, build, native sanitizer, unit and regression run with a PASS/FAIL/SKIP report.
- [`docs/architecture/COMPONENT_GUIDE.md`](docs/architecture/COMPONENT_GUIDE.md): component-level engineering description and architecture assessment.

### Fixed

- A single non-UTF-8 source file aborted the whole scan with an I/O error; sources, compiler output and served files are now decoded leniently.
- Control Room accepted any `Host` header, allowing DNS-rebinding access to analysis output; the `Host` and `Origin` headers are now checked against literal loopback authorities with the exact port, without DNS resolution.
- Git intake now rejects remote or ref values that begin with `-` or contain control characters, passes `--` before the remote, disables credential prompts, restricts transport protocols, and kills descendant processes on timeout; `.git` path components are rejected case-insensitively.
- The `#include` scan regular expression had quadratic behaviour on long whitespace runs; header lookup no longer scans the whole tree for each header.
- The AST cache key contained a hard-coded frontend version string; it now uses the engine version.

### Changed

- JSON parser fast paths (escape-free strings copied in one operation, no per-number regular expression): faster parsing of large Clang AST documents with byte-identical outputs.
- File digests are computed by streaming instead of reading whole files.

### Known limitations

- Native hashing is not an end-to-end optimization: the JDK already uses hardware SHA instructions, and hashing is a small share of analysis time.
- The ARMv8 native backend and the Windows and macOS native builds require validation on their target platforms.
- Z3-dependent regression checks require an installed Z3.

## [3.0.1]

Maintenance release. See [`docs/project/RELEASE_NOTES.md`](docs/project/RELEASE_NOTES.md#301).

## [3.0.0]

Stable release for the bounded scope in [`docs/project/CAPABILITY_GATES.md`](docs/project/CAPABILITY_GATES.md).

## Earlier releases

Per-release engineering notes for 2.x are kept below; the reconstructed development history is in [`docs/project/DESIGN_HISTORY.md`](docs/project/DESIGN_HISTORY.md).

### v2.9.2 C translation-unit intake

The Clang frontend now discovers `.c` files and invokes Clang in C17 mode while retaining C++17 mode for `.cpp`, `.cc`, `.cxx`, and `.c++`. C and C++ units receive language-specific ABI probes. This adds C translation-unit intake only; it does not imply complete C language semantics, headers-as-units, or broader memory/concurrency coverage. Run `scripts/smoke-c-frontend.sh` to verify mixed C/C++ intake.


### v2.9.3 Compilation database intake

The Clang frontend can now consume a standard `compile_commands.json` file. Use `--compile-commands <file>` with `scan`, `verify`, `semantic`, `inspect`, `dataflow`, or `interprocedural`. Each translation unit is parsed with its own working directory and compiler flags; both `arguments[]` and quoted `command` entries are supported. Relative source and include paths are resolved against each entry's `directory`. The frontend still enforces its C17/C++17 language profile and LP64 target model.

Example:

```sh
bin/avntsd scan ./v8 --compile-commands ./out/compile_commands.json \
  --rules ./rules --format sarif --output reports/v8.sarif
```

The selected Clang executable is controlled by `--clang` (default `clang++`); the database's compiler executable token is not executed. Shell expansion, environment-variable expansion, response-file expansion, and multiple build configurations for the same source file are not supported. Duplicate source entries are rejected instead of silently choosing one. Compilation database intake does not itself add cross-translation-unit IR, whole-project call-graph resolution, or complete C++ semantics. See [`docs/architecture/CLANG_FRONTEND.md`](docs/architecture/CLANG_FRONTEND.md).

### 3.0.1 maintenance notes

Release 3.0.1 retains the bounded 3.0.0 analysis scope and hardens failure reporting, build-configuration handling, resource limits and solver fail-closed behavior. It fixes mixed authored-AVIR/source project intake, reports partial frontend coverage in project and Git scans, preserves diagnostics in JSON/SARIF, rejects unsupported language standards instead of silently downgrading them, gates C11/C++ atomics and compiler atomic builtins, and bounds Z3 input/output handling. It also adds a reproducible V8 security-review profile; it does not claim that V8 source has been analyzed or that V8 vulnerabilities have been found.

Release 3.0.0 remains the stable architectural baseline for the bounded capabilities defined in [Release Scope](docs/project/CAPABILITY_GATES.md).

The source frontend uses Clang for C17/C++17 parsing, but semantic coverage remains feature-gated and partial. GN/Ninja compilation-database export and ingestion are supported for existing configurations; generated-build completeness is not claimed. Global/static arbitrary-alias Memory SSA, complete C/C++ semantics, and independent real-world vulnerability validation remain outside this release. The CVE intake corpus is not an accuracy benchmark.

Start with [Mathematical Foundations](docs/specification/MATHEMATICAL_FOUNDATIONS.md) for the mathematical documentation and [Documentation Standard](docs/project/DOCUMENTATION_STANDARD.md) for document conventions. See [Security Validation Evidence](docs/reference/VULNERABILITY_EVIDENCE.md) for vulnerability-admission policy and the [V8 Security Review Profile](docs/reference/V8_REVIEW_PROFILE.md) for V8-specific build provenance, review scope, and semantic gates.

### v2.9.6 Machine-readable Project Catalog

- Added `avntsd catalog` to load directory manifests, module ownership, a canonical 28-contract registry with consumer links, the synthetic corpus, CVE intake ledger, curated benchmark baseline, and CycloneDX SBOM into one validated JSON catalog.
- Added `GET /api/catalog` and a Registry tab to the local Control Room.
- Added Draft 2020-12 JSON Schema documents for core project and evidence records.
- Added duplicate-key and non-standard JSON constant rejection across repository JSON artifacts.
- Added runtime checks for manifest inventories, root-contained references, CVE admission gates, benchmark paths, and SBOM metadata.
- Added catalog and JSON integrity contracts to the regression plan.

### v2.9.5 Project summaries and Local Control Room

`avntsd interprocedural <project> --format json` emits schema `avntsd-interprocedural/6`. The project call graph, scalar summary pass, and pointer may-effect pass share `ProjectFunctionIndex`, which uses translation-unit-qualified canonical identities. Clang-derived mangled names distinguish supported overloads; internal-linkage functions remain translation-unit scoped. Before the 3.0.0 integration milestone, project summaries were report-level only. The current shared `Analyzer` can apply a restricted subset of build-compatible direct external pointer-parameter effects to abstract-heap transfer and emits corresponding Cross-TU Memory SSA evidence. This does not provide complete global-memory SSA, arbitrary alias resolution, or complete C++ ODR, template, virtual-dispatch, function-pointer, inline, or linker semantics.

The bundled browser interface starts with `bin/avntsd ui ./project`. It calls the actual CLI and displays its reports instead of using demonstration findings or client-side regex scans. The bridge is loopback-only and command-allowlisted, and is not an authenticated remote service. See [`docs/architecture/CONTROL_ROOM.md`](docs/architecture/CONTROL_ROOM.md).

Validate with `scripts/smoke-project-call-graph.sh`, `scripts/smoke-project-summaries.sh`, and `scripts/smoke-local-control-room.sh`.

### v2.9.4 Project-wide direct call graph

The 2.9.4 release introduced a first project-wide direct-call graph over loaded translation units and preserved unresolved/ambiguous targets rather than guessing. It did not yet provide project-wide scalar or memory summary substitution; those bounded reporting passes were added in 2.9.5.
