# Issue register

## Purpose

Lists the known engineering issues of avntSD with their impact, the planned fix and the current status, so that each limit is a tracked item rather than an implicit one.

## Scope

Covers product limits, architecture debt and platform gaps as of version 3.2.3. It does not record test or run results; verification entry points are in the [test strategy](TEST_STRATEGY.md).

## Status values

| Status | Meaning |
|---|---|
| Fixed | Corrected in code and covered by a contract |
| Partial | Part of the issue is corrected; the remainder is stated |
| Open | Planned, not started |
| By design | Intentional boundary; changing it is a design decision |

## Language and frontend

| ID | Issue | Planned fix | Status |
|---|---|---|---|
| ISS-001 | Plain `char` and `wchar_t` are unsigned on aarch64 Linux and Android, so the LP64 gate rejected every translation unit (`C008`). | Parse under the signed-char model with `-fsigned-char` and the first accepted wchar flag combination when the build did not choose signedness, and report `C016`. Contract: `scripts/test-frontend-abi.sh`. | Fixed |
| ISS-002 | Only a narrow C17 and C++17 subset is lowered: integer and pointer expressions, array and field paths, simple allocation, conditions, standard `while` and `for`. | Extend the lowering one construct at a time (`switch`, `do`, ranged `for`, structs by value). Each addition needs a gate diagnostic removed only together with a differential contract. | Open |
| ISS-003 | Functions with exceptions (`C013`), concurrency (`C014`), atomics and unsupported standards are excluded. | Remove an exclusion only when source-derived semantics exist (see ISS-004). | Open |
| ISS-004 | `ConcurrencyModel` and `CxxControlEffects` are not connected to Clang input. | Lower `try`/`catch`/`throw` to `CxxControlEffects` and thread, mutex and atomic calls to `ConcurrencyModel` events, behind the existing gates, with contracts per construct. | Open |
| ISS-005 | One ABI model (LP64). Only signedness differences are normalized (ISS-001). | Parameterize `CppIntegerModel` by data model (ILP32, LLP64) and carry the model in the cache fingerprint. | Partial |
| ISS-006 | `compile_commands.json` entries with duplicates or unsupported standards are rejected and the recorded compiler command is not executed. | None; this is a security decision. A relaxation requires a new entry in the [security model](../architecture/SECURITY_MODEL.md). | By design |

## Analysis and verification

| ID | Issue | Planned fix | Status |
|---|---|---|---|
| ISS-010 | `LoopInvariantInference` handles one canonical shape (one step, one condition, unique initialization) and marks results unproven. | Add shapes (multiple exits, nested counters) with each candidate proved by the solver before use. | Open |
| ISS-011 | `SymbolicVerifier` covers acyclic paths only, with limits of 256 paths and depth 512. | Loop summarization through proved invariants; configurable limits with an explicit report of the limit that was reached. | Open |
| ISS-012 | A path with calls, unsupported statements, uninitialized reads or an exhausted budget cannot support `VERIFIED`. | None; this is the fail-closed rule. | By design |
| ISS-013 | Concrete execution stops at 50,000 steps, at 64-bit overflow, or at an unresolved call. | None; it proves nothing on stopping. | By design |
| ISS-014 | Interprocedural analysis summarizes scalar returns of acyclic functions only; `CrossTuIdentity` refuses summaries without ABI and compile data. | Summaries for recursive components through fixpoints; pointer-effect summaries across translation units. | Open |
| ISS-015 | `CounterexampleReplay` runs recompiled native code without isolation and is disabled behind `--unsafe-allow-native-execution`. | Optional container or seccomp runner; the opt-in stays. | By design |
| ISS-016 | No differential comparison with CBMC or Frama-C. | A corpus of equal-semantics programs with a script that compares verdicts and reports every disagreement; meaningful only with identical language and bound configuration. | Open |

## Architecture

| ID | Issue | Planned fix | Status |
|---|---|---|---|
| ISS-020 | `ClangFrontend` combines process execution, cache, AST reading and lowering. | Split into process runner, AST cache, ABI gate and lowering classes behind the existing `Frontend` interface; the 1,000-line limit prevents growth meanwhile. | Open |
| ISS-021 | `SymbolicVerifier` combines path enumeration, encoding and solver orchestration. | Split into path enumerator, encoder and orchestrator; `SolverBackend` already isolates the solver. | Open |
| ISS-022 | Analyses have no registered extension interface. | An `Analysis` contract (input IR, output findings and diagnostics) with a registry, following the pattern of `SolverBackend`. | Open |
| ISS-023 | `verify` and `scan-git` use fixed report formats. | Give their results a `ReportFormat.Input` equivalent. | Open |
| ISS-024 | A solver backend cannot be chosen from the command line. | `--solver-backend <id>` resolved through `SolverRegistry`. | Open |

## Performance

| ID | Issue | Planned fix | Status |
|---|---|---|---|
| ISS-030 | The dominant cost is Clang AST generation and whole-document JSON parsing, bounded at 64 MiB and 30 seconds per translation unit. | A streaming or lazily materialized AST reader. | Open |
| ISS-031 | Translation units are processed sequentially. | Parallel per-unit processing with a bounded worker pool and deterministic report order. | Open |
| ISS-032 | The native hashing library does not speed up single messages or end-to-end analysis. | None; keep it optional and out of the default path. | By design |

## Dependencies and platforms

| ID | Issue | Planned fix | Status |
|---|---|---|---|
| ISS-040 | Solver-dependent paths need an installed Z3 and end `INCONCLUSIVE` without it. `Z3Solver` caps input at 16 MiB and output at 8 MiB. | Keep fail-closed; document installation per platform. | By design |
| ISS-041 | A complete verification needs the full toolchain; `run-all-checks.sh` exits 2 when a stage is incomplete. | None; a skipped stage is reported as incomplete, never as success. | By design |
| ISS-042 | The Android native library linked against a missing `libc++_shared`. | Omit `-static-libstdc++` on Android targets. | Fixed |
| ISS-043 | Scripts failed on file systems without executable bits. | Run scripts through `sh` and `python3` in the regression runner. | Partial |
| ISS-044 | The ARMv8 native backend and the Windows and macOS builds need validation on their targets, and so do the CI workflows. | Run the workflows on those targets and keep failures as register items. | Open |

## Control Room and input handling

| ID | Issue | Planned fix | Status |
|---|---|---|---|
| ISS-050 | The Control Room is a loopback bridge without user authentication. | None; it is not a network service. | By design |
| ISS-051 | `TextFiles` decodes legacy encodings leniently, which can differ from strict reading. | A strict mode that reports a diagnostic on malformed input. | Open |

## Validation

The register is reviewed with each release. A status changes to Fixed only together with a contract or test that fails without the fix.

## References

- [Component guide](../architecture/COMPONENT_GUIDE.md)
- [Extension points](../architecture/EXTENSION_POINTS.md)
- [Release notes](RELEASE_NOTES.md)
