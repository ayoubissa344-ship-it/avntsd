# Component guide

## Purpose

This guide describes every component of avntSD from an implementer's point of view: what each subsystem is for, how it works, which guarantees it gives, how it fails, and how it is verified. It is written for engineers who audit or extend the tool and includes the known engineering limits of the current architecture.

## Scope

It covers the Java runtime (`src/main/java/com/avntsd`), the optional native library (`native/`), the launcher and scripts, and the validation system, as of version 3.2.3. Package layering is specified in [Layering](LAYERING.md) and the extension interfaces in [Extension points](EXTENSION_POINTS.md). Formal semantics are in the mathematics documents; user-facing command syntax is in [CLI](../reference/CLI.md).

## System overview

```text
                        +-----------------------------+
 C/C++ sources -------> | ir.ClangFrontend            |  clang -ast-dump=json (bounded, cached, HMAC-authenticated)
 compile_commands.json  |  CompileCommandDatabase     |
                        +--------------+--------------+
 authored AVIR JSON --> ir.IrLoader ---+--> ir.Ir  (frontend-independent typed IR + CFG)
                                       |
              +------------------------+--------------------------+
              v                        v                          v
   semantic.SemanticCore      analysis.* (data flow,       symbolic.SymbolicVerifier
   (types, points-to,         intervals + AbstractHeap,    (bounded paths -> SMT-LIB2 -> Z3)
    memory effects, SCCs)     loops, interprocedural)
              \                        |                          /
               +-----------> engine.Engine / Analyzer <----------+
                                       |  Finding {VIOLATION | POTENTIAL | INCONCLUSIVE | VERIFIED}
                                       v
                      report.Report / SarifReport  ->  CLI (text, JSON, SARIF 2.1.0) and web.LocalControlServer
```

Two design rules run through the whole system. **Fail closed:** anything the tool cannot model becomes an explicit diagnostic or `INCONCLUSIVE`, never a clean result. **Evidence before verdict:** a `VIOLATION` requires a reproduced concrete execution; a `VERIFIED` requires a proof inside a stated model, listed with its assumptions.

## Components

### Launcher and CLI (`bin/avntsd`, `cli`)

`bin/avntsd` is a POSIX shell launcher: it builds on first use, selects the jar or `build/classes`, and adds `-Davntsd.native.lib` when the native library has been built locally.

The command line is a set of independent commands. `Command` is the contract (`name`, `aliases`, `help`, `execute`); each command owns its option grammar and lives in its own class (`ScanCommand`, `VerifyCommand`, `DoctorCommand`, and so on). `CommandRegistry` holds the commands by name and alias and builds the built-in set. `CommandDispatcher` routes a command line, answers `help` and `--help`, and owns the exit-code policy (0 clean, 1 violation or strict uncertainty, 2 usage, 3 invalid rules or IR, 4 internal or I/O error). `Main` only constructs the built-in registry and delegates. Shared helpers are `ArgumentParser` (option grammar, no execution), `ReportWriter` (atomic output replacement), `ProjectInputs` (authored-IR discovery), `JsonViews`, `OptionValues` and `ProcessProbe`.

### Rule language (`rules`, `expr`)

`ExprParser` is a recursive-descent parser for integer-valued expressions (`||`, `&&`, equality, relational, additive, multiplicative, unary, primary), shared by rules and the IR. `RuleParser` validates rule files and converts every problem into a `Diagnostic`; a rule with any error is rejected whole rather than silently dropped. A `Rule` carries `function`, `at` (entry or return), `when`, `require`, and optional security metadata (CWE, severity).

### Intermediate representation (`ir.Ir`, `ir.IrLoader`)

`Ir` is the frontend-independent program form: modules of functions with typed statements, a CFG, optional `ValueType` metadata (spelling, category, width, signedness, pointee) and, for Clang-derived modules, canonical symbols. Optional typing keeps older hand-written modules readable; without types the analyses use mathematical integers and refuse to claim fixed-width C++ semantics. `IrLoader` validates the versioned JSON exchange format and emits diagnostics with file, line and column.

### Frontends (`ir`)

`Frontend` is the contract for source frontends: a `FrontendRequest` (project, compiler, arguments, optional compilation database) yields a `FrontendResult` (IR files and diagnostics). `FrontendRegistry` resolves frontends by identifier, and `ClangSourceFrontend` (`clang`) is the built-in one. Callers outside `ir` use only these types; `ClangFrontend` is package-private.

### Clang frontend (`ir.ClangFrontend`, `CompileCommandDatabase`, cache classes)

The frontend invokes Clang once per translation unit (`.c` in C17 mode, C++ extensions in C++17 mode) with a 30-second and 64 MiB bound, parses the JSON AST, and lowers only a documented subset: integral and pointer expressions, member and array paths, simple allocation/deallocation, conditionals, `while` and canonical `for`. Constructs outside the subset are rejected with coded diagnostics (for example `C013` exceptions, `C014` concurrency, atomics, unsupported standards) so the affected function is excluded visibly. An LP64 ABI probe validates sizes per language.

`CompileCommandDatabase` is a strict, bounded reader of `compile_commands.json` (`arguments[]` and quoted `command`), resolving paths against each entry's `directory`, rejecting duplicates and unsupported standards, and never executing the database's compiler token.

The AST cache (see [Incremental analysis](AST_CACHE.md)) is keyed by source digest, flags, engine version, Clang version and the digest of every Clang-reported dependency. In 3.1.0 each entry is authenticated by `AstCacheIntegrity` (HMAC-SHA-256, per-user 0600 key); unauthenticated entries are discarded. `DependencyDigests` memoizes dependency hashes per process (keyed by path, size, mtime and file identity) and hashes misses as a batch so the native multi-buffer kernels can be used.

### Semantic core (`semantic`)

`SemanticCore` is the shared index over IR: type metadata, local pointer targets, memory-effect coverage and cyclic CFG regions. It never turns an unknown target into a singleton. `AbstractHeap` is a finite, field-sensitive may-alias domain: a location is an allocation/root identity plus field and array-index selectors; unknown pointers are lattice top, not empty sets; joins and widening are defined and tested; allocation instances are path-local only while the explored path is acyclic. `TypedSmtLib` encodes the Clang-derived integral subset to QF_BV with LP64 promotions, usual arithmetic conversions, explicit casts and signed-overflow definedness predicates, and rejects types it cannot represent.

### Analyses (`analysis`)

- **Abstract interpretation:** `Absint` runs forward interval analysis with branch refinement and widening over `AbsState` (variable to `Interval`, or bottom), paired with `AbstractHeap.State`. `Interval` carries an `opaque` flag for values derived from unseen data, which is what separates `POTENTIAL` from `INCONCLUSIVE`.
- **Concrete search:** `Concrete` is a deterministic IR interpreter; runs that hit an unresolved call, unsupported statement, uninitialized read, 64-bit overflow or the step limit are aborted and prove nothing.
- **Data flow:** `DataFlow` computes reaching definitions, use-def and constants intraprocedurally.
- **Points-to:** `PointsToAnalysis` is a small conservative may-points-to over address/copy/load/store events.
- **Loops:** `LoopInvariantInference` generates candidates for one narrow canonical shape (unit step, one guard, unique initialization) and marks them unproved; `LoopInvariantVerifier` emits initiation, preservation and exit obligations for Z3.
- **Integers:** `lang.CppIntegerModel` implements promotions and arithmetic for the standard-integer subset per target profile; `BitVectorVerification` is a small QF_BV proof kernel.
- **Interprocedural and project level:** `FunctionIndex` and `ProjectFunctionIndex` resolve calls by canonical symbol only (display-name fallback only for unique legacy names); `InterproceduralAnalysis` produces scalar summaries for supported acyclic functions; `InterproceduralMemoryEffects` produces pointer-parameter read/write/free/escape may-effects; `ProjectCallGraph` and `ProjectMemorySsa` build the project call graph and a memory use/definition graph for uniquely resolved direct external calls; `CrossTuIdentity` refuses summary substitution whenever compilation or ABI metadata is unknown.
- **Model kernels without source integration:** `ConcurrencyModel` (vector-clock happens-before race screening) and `CxxControlEffects` (exception routing, closed-world virtual dispatch). They are tested but not yet fed from Clang.
- **Replay:** `CounterexampleReplay` recompiles and runs a counterexample against the original function. It executes native code and is opt-in behind `--unsafe-allow-native-execution`; it is not a sandbox.

### Solver backends (`solver`)

`SolverBackend` is the contract between verification engines and an SMT solver: a bounded `check` over integer variables and a `checkScript` for complete SMT-LIB2 scripts such as typed QF_BV queries. `SolverRegistry` creates backends by identifier. `Z3Solver` is the built-in backend: it speaks SMT-LIB2 over stdin, caps input at 16 MiB and output at 8 MiB, enforces a timeout, and maps `unknown`, timeout, missing binary and output overflow to non-decisive statuses. `SmtLib` encodes the integer and boolean expression AST. `integration.CbmcBackend` is a separate, process-isolated adapter for CBMC; nothing is vendored.

### Symbolic verification (`symbolic`)

`SymbolicVerifier` enumerates bounded acyclic paths (limits: 256 paths, depth 512), builds path conditions with `SmtLib` or `TypedSmtLib`, and asks a `SolverBackend`. Paths with calls, unsupported statements, uninitialized reads, cycles or exhausted budgets can never support a proof. Only the decisive statuses `SAT` and `UNSAT` produce `VIOLATION` and `VERIFIED`; every other status yields `INCONCLUSIVE`.

### Decision engine (`engine`)

`Engine` evaluates one rule against one function in a fixed order: (1) identifiers the function lacks give `INCONCLUSIVE`; (2) a bounded concrete search (50,000 steps) that reproduces a violation gives `VIOLATION`; (3) otherwise interval analysis over all return sites gives `VERIFIED` (every site satisfies the property), `POTENTIAL` (a site may violate and the doubt does not come from unseen data), or `INCONCLUSIVE` (doubt comes only from unseen data). `Analyzer` orchestrates load, validate, evaluate and stops on invalid input rather than emitting partial results. `ProjectPipeline` builds a manifest-driven project plan, mixes authored AVIR and source, tracks coverage (`PARTIAL_WITH_WARNINGS/ERRORS`), and hashes inputs with `Hashing.sha256File`. `GitRepositoryScanner` performs partial-clone intake: only selected blobs and reachable headers are materialized; 3.1.0 adds option-injection, protocol, timeout and path hardening and replaces a quadratic include scan.

### Reporting (`report`, `diag`)

`Report` renders text and JSON with explicit assumptions and evidence. `SarifReport` emits SARIF 2.1.0; `VERIFIED` properties are not emitted as results, and `POTENTIAL`/`INCONCLUSIVE` keep distinct levels. `Diagnostic` is the single type for invalid or unsupported input.

### Registry and catalog (`registry`)

`ProjectCatalog` loads the directory manifests, the contract registry, the synthetic corpus, the CVE intake ledger, the benchmark baseline and the SBOM into one validated, read-only catalog (`avntsd catalog`, `GET /api/catalog`). It enforces root-contained references, CVE admission gates and duplicate-key rejection.

### Local Control Room (`web.LocalControlServer`)

A loopback-only HTTP bridge from the bundled browser UI to the real CLI: command allow-list, bounded request and response sizes, server timeouts, and since 3.1.0 literal `Host`/`Origin` validation without DNS resolution plus `Referrer-Policy` and `Cross-Origin-Resource-Policy` headers. It is not an authenticated remote service.

### JSON and utilities (`json`, `util`)

`Json` is a strict, dependency-free reader/writer (duplicate keys and non-standard constants rejected elsewhere by the artifact validator). In 3.1.0 its string and number paths were optimized (escape-free strings copied in one operation, no regular expression per number), roughly halving parse time of 16 MB ASTs with identical output. `TextFiles` decodes legacy encodings leniently. `Hashing` routes SHA-256 between the JDK and the native library; `NativeSha256` is the guarded loader.

### Native library (`native/`)

C++17 with a C ABI (`avntsd_*`), exposing SHA-256 one-shot, streaming and batch interfaces over five backends: portable, x86 SHA-NI, AVX2 8-lane multi-buffer, AVX-512 16-lane multi-buffer and ARMv8 SHA2. Architecture points:

- **Dispatch:** CPUID/`xgetbv` (x86) or `HWCAP`/`sysctl`/Windows APIs (ARM) at first use; every backend must pass a known-answer self-test or it is disabled; `AVNTSD_NATIVE_BACKEND` and `avntsd_set_backend()` override.
- **Multi-buffer kernels:** messages are sorted by length, grouped, transposed into lanes (8x8 and 16x16 transposes), compressed in parallel with per-lane masks for different block counts, and tails or lopsided groups fall back to single-stream.
- **ISA discipline:** translation units built with ISA flags contain only kernels and internal-linkage helpers, no STL, so no vector instructions can leak into code that runs on older CPUs.
- **Hardening:** hidden visibility with a version script, no exceptions or RTTI, static libstdc++, stack protector, `_FORTIFY_SOURCE`, full RELRO, non-executable stack, 2^61-1 length overflow checks.
- **JNI shim:** a thin adapter with the entry points listed in the version script.

The measured value is narrow; see [Native acceleration](NATIVE_ACCELERATION.md): no gain for single messages (the JDK is already hardware-accelerated), gains only for large-message batches on AVX-512, and no end-to-end speedup of analysis.

### Scripts and validation system (`scripts`)

- `run-all-checks.sh`: one command for everything below with a PASS/FAIL/SKIP report; skipped or Z3-incomplete runs exit 2, never 0.
- `run-regression.py`: the declared regression plan with per-step logs and a JSON report under `build/validation/`.
- `validate-*.py`: repository governance (manifests, documentation, source-comment references, JSON artifacts, language registry, security-task registry, V8 profile, corpus metadata).
- `smoke-*.sh` and `test-*.sh`: end-to-end and contract tests per subsystem, including `smoke-native-hashing.sh` and `smoke-security-hardening.sh` added in 3.1.0.
- `build.sh`, `build-native.sh`, `package.sh`, `sbom.sh`: reproducible build and release packaging.

## Limitations

These are engineering observations, not marketing claims. Each has an identifier, a planned fix and a status in the [issue register](../project/ISSUE_REGISTER.md).

1. **Limited C/C++ coverage.** The supported C17 and C++17 subset, interprocedural reach, general loops and memory semantics are intentionally narrow. The frontend reports incomplete coverage through diagnostics instead of hiding it. The feature inventory is in [Language coverage](../reference/LANGUAGE_COVERAGE.md).
2. **Concurrency and exception models are not integrated with Clang.** `ConcurrencyModel` and `CxxControlEffects` are model kernels with their own contracts. The frontend excludes functions that contain exception or concurrency constructs with diagnostics `C013` and `C014`.
3. **Responsibilities concentrate in a few large classes.** `ClangFrontend` combines process execution, caching, AST traversal and lowering; `SymbolicVerifier` combines path enumeration, encoding and solver orchestration. The command line has been decomposed, and the architecture test caps every source file at 1,000 lines so that concentration cannot grow unnoticed.
4. **Extension interfaces are partial.** Commands, solver backends, source frontends and report formats (for `scan`) are registered interfaces. Analyses are still selected by code paths and have no formal extension interface; `verify` and `scan-git` use fixed report formats.
5. **Platform verification is incomplete.** Z3-dependent checks require an installed Z3. The ARMv8 native backend and the Windows and macOS native builds, as well as the CI workflows, need validation on their target platforms.
6. **No independent comparison with established verifiers.** CBMC is available as an optional adapter, but there is no differential test corpus against CBMC or Frama-C. Such a comparison is meaningful only when both tools model the same language semantics and configuration.
7. **Performance.** The dominant cost of analysis is Clang AST generation and JSON parsing, not hashing. Further gains are more likely from a streaming or lazily materialized AST reader and from parallel per-translation-unit work than from native code.

## Validation

`scripts/run-all-checks.sh` runs every stage: repository validators, the build, the architecture and extension-point contracts, unit and contract tests, the native library with sanitizers when available, and the regression plan. Its report is written to `build/check-report/summary.txt`. Exit status 0 means every stage succeeded, 1 means a failure, and 2 means no failure but at least one stage was skipped or incomplete (for example, Z3 is missing), so a complete verification requires the full toolchain. `scripts/test-architecture.sh` runs the layering contract alone.

## References

- [Architecture overview](OVERVIEW.md), [Layering](LAYERING.md), [Extension points](EXTENSION_POINTS.md)
- [Security model](SECURITY_MODEL.md), [Native acceleration](NATIVE_ACCELERATION.md)
- [Test strategy](../project/TEST_STRATEGY.md)
- [Semantic mathematics](../specification/SEMANTIC_MATHEMATICS.md), [Abstract heap](../specification/ABSTRACT_HEAP.md)
