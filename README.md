# avntSD

![avntSD official logo](src/main/resources/web/assets/avntSD-logo.svg)

[![Java 21+](https://img.shields.io/badge/Java-21%2B-orange?logo=openjdk&logoColor=white)](https://openjdk.org/)
[![C++](https://img.shields.io/badge/Language-C%2B%2B-00599C?logo=cplusplus&logoColor=white)](https://isocpp.org/)
[![Clang](https://img.shields.io/badge/Frontend-Clang-262D3A?logo=llvm&logoColor=white)](https://clang.llvm.org/)
[![SMT](https://img.shields.io/badge/Verification-SMT--LIB2-6C3483)](https://smt-lib.org/)
[![Z3](https://img.shields.io/badge/Solver-Z3-4B8BBE)](https://github.com/Z3Prover/z3)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)
[![SARIF 2.1.0](https://img.shields.io/badge/Reports-SARIF%202.1.0-2F6F9F)](https://sarifweb.azurewebsites.net/)

**Automated Software Verification and Invariant Detection**  
**Purpose:** Static analysis and bounded verification of explicitly supported C/C++ and AVIR properties.  
**Scope:** Feature-gated C17/C++17 subsets, shared analysis core, bounded Cross-TU pointer effects, compilation-database workflows, and partial Git intake.  
**Current version:** `3.2.5` · **CLI:** `avntsd` · **Java:** 21+ · **C/C++ frontend:** Clang · **SMT:** Z3 · **Reports:** text, JSON, SARIF 2.1.0

avntSD is a static-analysis and bounded symbolic-verification tool for documented subsets of C17 and C++17 and their normalized intermediate representation. It uses one shared analysis core across local source, authored IR and partial Git intake. Its architecture connects Clang-derived source types, a typed IR, selected local-memory and alias effects, CFG analysis, fixed-width integer semantics, SMT queries, and auditable counterexample evidence.

> **Trust boundary:** avntSD is not a complete C++ verifier, a general-purpose vulnerability scanner, a malware sandbox, or a certification product. `VERIFIED` applies only to the selected property, represented paths, supported language subset, target profile, and listed assumptions. Unsupported constructs, incomplete semantics, solver failures, and incomplete exploration must remain visible and must not be treated as clean results.

## Stable product identity

The public product name is **avntSD**. The command is **`avntsd`**, Java namespace is `com.avntsd`, JAR name is `avntsd.jar`, source distribution is `avntsd.zip`, checksum file is `avntsd.sha256`, and SBOM file is `avntsd.cdx.json`. These names do not change between releases.

## Repository engineering model

The repository uses a `manifest.json` in every managed directory to record file ownership, subsystem kind, and local contracts. The root manifest links the product pipeline to subsystem owners and validation entry points. Test code is separated into unit, integration, domain-contract, and bounded smoke layers; fixtures and benchmark data remain separate. Repository structure, local documentation links, corpus fixture references, and explicit source-comment references are checked by `scripts/validate-manifests.py` and `scripts/validate-source-comments.py`. See [Engineering Standards](docs/project/ENGINEERING_STANDARDS.md), [Architecture](docs/architecture/OVERVIEW.md), and [Test Strategy](docs/project/TEST_STRATEGY.md).

## Requirements

- JDK 21 or newer.
- Clang/clang++ for source-level C/C++ parsing and the declared semantic subset.
- Z3 for symbolic verification. The included `bin/z3-native` helper can use an installed `libz3` shared library where supported.
- Python 3 for selected Z3 helper, packaging, benchmark, and replay paths.
- Maven is optional for the dependency-managed build and JUnit tests; the dependency-light core build uses `javac`.

Inspect the machine-readable product registry and its linked evidence records:

```sh
avntsd catalog --format text
avntsd catalog --format json
avntsd language-support --profile CPP17 --format json
```

The catalog links directory manifests, contract ownership, the synthetic regression corpus, CVE intake/provenance records, curated benchmark baseline, and CycloneDX SBOM. It preserves the distinction between advisory intake, analyzer evaluation, independent review, and benchmark eligibility. See [JSON Catalog](docs/reference/JSON_CATALOG.md).

Inspect the local toolchain:

```sh
bin/avntsd doctor
bin/avntsd doctor --format json
bin/avntsd capabilities --format json
```

`doctor` checks environment availability. It does not analyze a project or certify its security.

## Verify everything

```sh
scripts/run-all-checks.sh            # validators, build, native (ASan/UBSan/valgrind), tests, full regression
scripts/run-all-checks.sh --quick    # validators, build and unit tests only
```

The report is written to `build/check-report/summary.txt`. Exit status 0 means all stages succeeded, 1 a failure, 2 that nothing failed but a stage was skipped or incomplete (for example Z3 is not installed).

## Build and package

```sh
# Dependency-light build
scripts/build.sh
bin/avntsd version

# Maven build and JUnit tests, when Maven is installed
mvn verify

# Canonical release package
scripts/package.sh /path/to/output
```

The package command creates `avntsd.zip`, `avntsd.sha256`, and `avntsd.cdx.json`. Timestamps and archive path ordering are normalized for reproducibility. The archive contains source, tests and fixtures, documentation, examples, scripts, and the CLI launcher; it does not bundle Java, Clang, Z3, or Python runtimes.

## Recommended workflow

Inspect the target and semantic model before running rules:

```sh
bin/avntsd doctor --format json
bin/avntsd semantic ./project --format json --output reports/semantic.json
bin/avntsd scan ./project --rules ./rules --format sarif --output reports/scan.sarif

# Selective scan of a remote Git repository without downloading every blob
bin/avntsd scan-git https://example.invalid/owner/repository.git --ref main --rules ./rules --include 'src/**/*.cpp' --max-files 250 --format json
bin/avntsd verify ./project --rules ./rules --solver z3 --timeout-ms 10000 \
  --format sarif --output reports/verify.sarif --strict
```

`scan` is the primary rule-based source-analysis command. `analyze` remains a compatibility alias. `verify` performs bounded symbolic property checking. `semantic` displays the common semantic index: source types, return types, points-to sets, alias facts, memory effects, cyclic CFG regions, and explicit limitations. Its JSON uses structured type/alias objects under schema `avntsd-semantic/3` and declares the abstract-heap domain separately from source-extraction coverage.

## Native acceleration (optional)

avntSD ships an optional C++17 library with a stable C ABI (`native/include/avntsd/hash.h`) that accelerates SHA-256 with runtime-selected backends: portable C++, x86 SHA-NI, AVX2 (8-lane multi-buffer), AVX-512 (16-lane multi-buffer) and ARMv8 SHA2. Backends are chosen by CPU feature detection at run time, each is verified against known-answer vectors before first use, and the Java tool falls back to the JDK implementation whenever the library is absent, refused or fails its checks. Results are byte-identical on every path.

```sh
scripts/build-native.sh          # produces build/native/libavntsd_native.so (or .dylib)
bin/avntsd version               # the launcher loads the library automatically when present
```

The JDK already uses hardware SHA instructions, so the library is not used for single messages by default; it applies to batches of large messages. End-to-end analysis time is dominated by Clang and AST parsing, not hashing. See [`docs/architecture/NATIVE_ACCELERATION.md`](docs/architecture/NATIVE_ACCELERATION.md) for the routing policy and its limits.

## Semantic core

The supported source path is:

```text
C/C++ source -> Clang AST + language-specific LP64 ABI check -> typed IR
     -> CFG + typed local object/member/array/allocation operations
     -> AbstractHeap-backed field/index points-to, memory, and lifetime updates
     -> QF_BV integer semantics + signed-overflow obligations
     -> SMT/Z3 path queries -> evidence/model -> optional native replay

Semantic inspection also emits conservative invariant candidates for a narrow canonical
loop shape. Candidates are not proofs; initiation, preservation, exit, overflow, and
path-feasibility obligations remain separate proof obligations.
```

The IR stores optional `ValueType` metadata so older hand-authored modules remain readable. The field-sensitive heap domain is connected to Clang-derived local object, member, array-index, allocation, load/store, and deallocation operations. Allocation instances are treated as path-local only while the explored CFG path is acyclic; cyclic paths are already incomplete and cannot yield a proof. Unknown, wildcard/multi-target, escaped, or freed pointers remain inconclusive. This is still not a general source-level C++ heap model. The `interprocedural` project report now computes scalar return summaries and supported pointer read/write/deallocation/escape may-effects across translation units when canonical direct-call identity resolves to one unique definition. This project-wide reporting path is not yet consumed automatically by `scan` or `verify`; the interval heap transfer continues to consume complete same-module acyclic memory summaries. Incomplete summaries, branches, cycles, recursion, unresolved callees, unsupported argument mappings, and unmodeled global references invalidate memory precision rather than being treated as empty effects. Legacy IR without source types uses mathematical integers and must not be interpreted as fixed-width C++ arithmetic.

### Current coverage

| Area | Coverage | Boundary |
|---|---|---|
| Clang C/C++ frontend | Partial | `.c` files use C17 mode; C++ files use C++17 mode. Shared lowering remains a restricted integral/pointer subset, not a complete C or C++ frontend. |
| Type metadata | Integrated partial | Source spelling, category, bit width, signedness, pointee spelling; current source ABI profile is LP64. |
| CFG and loops | Partial | Supported conditionals, `while`, and canonical `for`; general loop control and symbolic cyclic summarization are not covered. |
| Data-flow | Implemented for IR | Reaching definitions, use-def, and constant propagation; not a complete alias-aware memory SSA. |
| Abstract interpretation | Partial, memory-integrated | Non-relational scalar intervals paired with `AbstractHeap.State`; represented pointer and local-memory operations participate in CFG joins and widening. Unsupported effects become opaque/top. |
| Integer semantics | Integrated partial | QF_BV path for supported integral expressions, promotions/conversions, selected arithmetic, and signed overflow. Not the full C++ abstract machine. |
| Pointer and local memory | Integrated partial | Clang-lowered local member paths, constant/wildcard array indices, pointer dereferences, trivial-type scalar/record `new`, constrained scalar `delete`, allocation-instance identities, field/index aliasing, and use-after-free detection use the shared AbstractHeap state. Pointer arithmetic, global/escaped storage, placement/array new-delete, non-trivial constructors/destructors, references, ownership transfer, active-union-member tracking, and full object lifetime semantics remain unsupported. |
| Symbolic verification | Partial | Bounded paths through Z3; unsupported semantics and incomplete cyclic exploration remain inconclusive. |
| Loop obligations | Partial | Emits unproved candidates for monotone unit-step scalar loops (ascending/descending, normalized comparisons, unique initialization, no non-assignment loop effects); candidate generation is not proof. The separate checker discharges supplied initiation, preservation, and exit obligations. Arbitrary loops remain unsupported. |
| Interprocedural | Partial | The `interprocedural` report emits project-wide scalar and supported pointer may-effect summaries for uniquely resolved canonical direct calls. The ordinary interval transfer still consumes complete same-module acyclic pointer summaries only. Recursive/cyclic/branching paths, ambiguous or unresolved calls, unsupported arguments, and unmodeled globals remain incomplete. |
| Exceptions, dispatch, concurrency | Model kernels, source integration pending | Exception routing and closed-world dispatch use explicit hierarchy metadata. The race model now supports vector-clock traces for spawn/join, mutex release/acquire, and single-object atomic release/acquire edges. Clang source extraction, exception CFGs, fences, full C++ memory ordering, and whole-program proofs are not integrated. |
| Counterexample replay | Partial, opt-in | Replays supported scalar models with original integer types; native execution is not sandboxed. |
| SARIF | Implemented | SARIF 2.1.0 for `scan` and `verify`, preserving explicit uncertainty levels. |

The authoritative runtime capability matrix is available through `avntsd capabilities`. Unsupported constructs must be diagnosed, excluded explicitly, or yield `INCONCLUSIVE`; they must never silently disappear from the analysis.

## CLI overview

```text
avntsd doctor [--format text|json] [--clang <path>] [--solver <path>]
avntsd scan <project|IR> [--rules <file|dir>] [--format text|json|sarif] [--output <file>] [--strict]
avntsd verify <project|IR> [--rules <file|dir>] [--solver <path>] [--timeout-ms <n>] [--format text|json|sarif] [--output <file>] [--strict]
                 [--replay --unsafe-allow-native-execution]
avntsd semantic <project|IR> [--format text|json] [--output <file>]
avntsd inspect <project|IR> [--format text|json] [--output <file>]
avntsd dataflow <project|IR> [--format text|json] [--output <file>]
avntsd interprocedural <project|IR> [--format text|json] [--output <file>]
avntsd ui <project> [--host 127.0.0.1] [--port 8765] [--compile-commands <file>]
avntsd validate-rule <file.rule>
avntsd loop-check ...
avntsd integer-check <type> <add|sub> <left> <right> [--target lp64]
avntsd replay <source.cpp> ... --unsafe-allow-native-execution
avntsd capabilities [--format text|json]
avntsd completion <bash|zsh|fish>
avntsd version | help [command]
```

The local browser Control Room is started with `avntsd ui ./project`; it calls the same CLI analysis/report paths and is documented in [`docs/architecture/CONTROL_ROOM.md`](docs/architecture/CONTROL_ROOM.md). The canonical logo asset and use rules are recorded in [`docs/project/BRAND_ASSETS.md`](docs/project/BRAND_ASSETS.md).

Command-specific help is available through `avntsd help verify` or `avntsd scan --help`. Completion scripts can be generated for Bash, Zsh, and Fish. `inspect`, `dataflow`, and `interprocedural` expose structured JSON reports for CI and tooling. See [`docs/reference/CLI.md`](docs/reference/CLI.md) for the schema contracts, workflows and exit-code contract.

## CI and code-scanning output

Both `scan` and `verify` support SARIF 2.1.0:

```sh
bin/avntsd scan ./project --rules ./rules --format sarif --output reports/scan.sarif

# Selective scan of a remote Git repository without downloading every blob
bin/avntsd scan-git https://example.invalid/owner/repository.git --ref main --rules ./rules --include 'src/**/*.cpp' --max-files 250 --format json
bin/avntsd verify ./project --rules ./rules --solver z3 --format sarif --output reports/verify.sarif
```

SARIF contains rule IDs, locations, severity, CWE metadata when supplied, analysis status, selected evidence, diagnostics, and summary counts. `VERIFIED` properties are not emitted as actionable SARIF results. `POTENTIAL` and `INCONCLUSIVE` remain distinct from established violations.

## Exit codes

- `0`: no established violation under the selected exit policy. Uncertainty may still exist unless `--strict` is used.
- `1`: established violation, or uncertainty under `--strict`.
- `2`: command usage or configuration error.
- `3`: invalid rules or IR.
- `4`: internal or I/O error.

## Execution safety and resource bounds

Clang AST extraction is limited to 30 seconds per translation unit and 64 MiB of AST JSON output. Exceeding either limit creates an explicit diagnostic; the affected translation unit is not treated as clean. These are resource controls, not a compiler sandbox.

Native replay compiles and executes source code. It is disabled unless the caller explicitly supplies `--unsafe-allow-native-execution` to `replay` or alongside `verify --replay`. Use it only for trusted code in an externally isolated container or VM with restricted privileges, filesystem, network, CPU, and memory. The flag is an acknowledgement, not a sandbox. See [`docs/architecture/SECURITY_MODEL.md`](docs/architecture/SECURITY_MODEL.md).

## Benchmark and adoption

`scripts/benchmark.sh` runs the bundled regression fixture and checks exact outcomes for named examples. It does not measure general precision, recall, false-negative rate or real-world generalization; independently labelled evidence is required for such claims (see [vulnerability evidence](docs/reference/VULNERABILITY_EVIDENCE.md) and [test strategy](docs/project/TEST_STRATEGY.md)).

The Clang source-coverage gate rejects exception-bearing functions with `C013` and recognized concurrency-bearing functions with `C014` until source-derived semantics exist (`scripts/smoke-source-feature-gate.sh`). The CVE records in the repository are advisory intake metadata, not detections.

## Architecture

The source tree is a layered set of packages whose dependencies point downward only; the rule is enforced by `scripts/test-architecture.sh`.

| Layer | Packages |
|---|---|
| entry point | `cli` |
| presentation | `report`, `web` |
| orchestration | `engine`, `symbolic` |
| analysis | `analysis` |
| semantics | `semantic` |
| infrastructure | `integration`, `ir`, `registry`, `rules`, `solver` |
| foundation | `diag`, `expr`, `json`, `lang`, `util` |

Three extension interfaces keep the core independent of concrete tools: `cli.Command` (every command is an independent class), `solver.SolverBackend` (Z3 is the built-in backend) and `ir.Frontend` (Clang is the built-in frontend). See [layering](docs/architecture/LAYERING.md) and [extension points](docs/architecture/EXTENSION_POINTS.md).

## Documentation

Start at the [documentation index](docs/README.md). Documents are grouped into `architecture/`, `reference/`, `specification/` and `project/`.

- [CLI reference](docs/reference/CLI.md), [rule language](docs/reference/RULE_LANGUAGE.md), [IR format](docs/reference/IR_FORMAT.md)
- [Architecture overview](docs/architecture/OVERVIEW.md), [component guide](docs/architecture/COMPONENT_GUIDE.md)
- [Security model](docs/architecture/SECURITY_MODEL.md), [language profile](docs/reference/CPP_LANGUAGE_PROFILE.md)
- [Test strategy](docs/project/TEST_STRATEGY.md), [release notes](docs/project/RELEASE_NOTES.md), [changelog](CHANGELOG.md)
- Governance: [`CONTRIBUTING.md`](CONTRIBUTING.md), [`SECURITY.md`](SECURITY.md), [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md), [`LICENSE`](LICENSE), [`LICENSE_STATUS.md`](LICENSE_STATUS.md)

## License

avntSD is released under the [MIT License](LICENSE). Third-party tools (Clang, Z3, the JDK) are used as external programs and are not bundled; see [`docs/project/THIRD_PARTY_NOTICES.md`](docs/project/THIRD_PARTY_NOTICES.md).

## Contributing and security

Contributions are welcome; read [`CONTRIBUTING.md`](CONTRIBUTING.md) first. Report vulnerabilities privately as described in [`SECURITY.md`](SECURITY.md). Project conduct is governed by [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md). Release history is in [`CHANGELOG.md`](CHANGELOG.md).
