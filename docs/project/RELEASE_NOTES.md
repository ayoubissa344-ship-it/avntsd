# avntSD Release Notes

## Purpose

This document records shipped product changes by stable version. It is the authoritative release-history summary, not a design specification or live test dashboard.

## Scope

Release notes cover user-visible CLI, analysis, report, packaging, and documentation changes. Engineering milestones are summarized in the [design history](DESIGN_HISTORY.md).

## 3.2.3

**Status:** Patch release; analysis scope unchanged.
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+ · **License:** MIT

- The wchar flags of the signedness normalization are forwarded with `-Xclang`, as Clang requires.
- Sanitizer and valgrind stages are skipped on Android targets.

## 3.2.2

**Status:** Patch release; analysis scope unchanged.
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+ · **License:** MIT

- The signedness normalization for targets with unsigned plain `char` and `wchar_t` tries several flag combinations, so it no longer depends on which wchar flags a Clang version accepts. A failed normalization states its reason in the `C008` message.

## 3.2.1

**Status:** Patch release; analysis scope unchanged.
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+ · **License:** MIT

- Translation units on targets with unsigned plain `char` and `wchar_t` (aarch64 Linux, Android) are accepted under the signed-char model with warning `C016`; explicit unsigned-char builds and other ABI mismatches are still rejected with `C008`. Results then describe signed-char semantics only.
- Regression and native build scripts work on file systems without executable bits and on Android toolchains.
- The known issues and their fix plans are in the [issue register](ISSUE_REGISTER.md).

## 3.2.0

**Status:** Architecture release; analysis scope unchanged from 3.1.x.
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+ · **License:** MIT

- The command line is decomposed into independent `Command` implementations registered in a `CommandRegistry`; `Main` is a thin launcher and `CommandDispatcher` owns exit-code policy. Command names, options, output and exit codes are unchanged. `avntsd completion` now lists every registered command, including `ui`, `catalog` and `pipeline`.
- Extension interfaces: `solver.SolverBackend` (with `SolverRegistry`; Z3 is the built-in backend) and `ir.Frontend` (with `FrontendRegistry`; Clang is the built-in frontend). Verification engines depend on the interfaces only.
- `report.ReportFormat` (with `ReportFormats`) makes `scan` report formats pluggable; `text`, `json` and `sarif` are built in.
- The package layering is now a checked contract: `scripts/test-architecture.sh` fails on any dependency that points against the layer direction, on package cycles, on use of an implementation that must be reached through its interface, and on oversized classes. The previous package cycles were removed by moving `SmtLib` and `Z3Solver` to `solver`, `CppIntegerModel` to `lang`, and the product version constant to `util.ProductInfo`.
- The Control Room receives its command runner from the launching command instead of depending on the command-line package.

### Release boundaries

Analysis capabilities are unchanged. Remaining engineering limits are listed in the [component guide](../architecture/COMPONENT_GUIDE.md#limitations).

## 3.1.0

**Status:** Hardening and packaging release; analysis scope unchanged from 3.0.x.
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+ · **License:** MIT

- Added the MIT [LICENSE](../../LICENSE) and project governance documents.
- Added the optional C++/C-ABI native SHA-256 library with portable, SHA-NI, AVX2, AVX-512 and ARMv8 backends; see [Native acceleration](../architecture/NATIVE_ACCELERATION.md).
- Faster JSON parsing of Clang ASTs with identical output.
- Authenticated AST cache (HMAC-SHA-256, per-user key).
- Fixed: whole-scan abort on non-UTF-8 sources; Control Room DNS-rebinding exposure (`Host` header); Git option-injection and descendant-process hardening; quadratic `#include` scan and header lookup; hard-coded frontend version in the cache key.

### Release boundaries

Analysis capabilities are unchanged. The ARMv8 native backend and the Windows and macOS native builds are provided as source and require validation on their target platforms.

## 3.0.1

**Status:** Maintenance release; retains the declared bounded 3.0.0 analysis scope.
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+

- Fixed mixed authored-AVIR and C/C++ project analysis, including regeneration of IR when source files change.
- Made project-pipeline and Git partial-scan coverage reflect frontend errors, warnings, unsupported source, and incomplete intake; preserved diagnostics in JSON and SARIF.
- Rejected unsupported compile-database language standards rather than silently reparsing under C17/C++17; tightened malformed and empty compiler-command validation.
- Added explicit C11/C++ atomics and compiler atomic-builtin gates until their memory-model semantics are implemented.
- Bounded solver input and output and verified that `UNKNOWN`, timeout, and output-limit failures remain `INCONCLUSIVE`.
- Added a machine-readable V8 security-review profile with build-provenance requirements, subsystem focus areas, and explicit semantic gates.
- Improved Git clone failure diagnostics and redacted remote credentials in the error path.

### Release boundaries

This release does not complete global alias-aware Cross-TU Memory SSA, full C++ object lifetime, templates, inline/header definitions, indirect or virtual dispatch, exception unwinding, atomics, the full GN build graph, or complete V8 compatibility. The V8 profile is a review procedure, not a V8 test result.

## 3.0.0

**Status:** Stable release for the bounded scope in [Release Scope](CAPABILITY_GATES.md).
**Product:** avntSD · **CLI:** `avntsd` · **Java:** 21+
**Artifacts:** `avntsd.zip`, `avntsd.sha256`, `avntsd.cdx.json`

- Unified local source analysis, authored AVIR, project-pipeline execution, and bounded Git partial scanning through the shared Analyzer and evidence/reporting model.
- Integrated build-compatible cross-translation-unit direct-call pointer-parameter effects into abstract-heap transfer, with conservative invalidation and represented memory-use/definition/CFG-join evidence.
- Added source and build identity gates so cross-TU summaries are not merged when required provenance is missing or incompatible.
- Added Clang-derived C17/C++17 source intake with a feature-level semantics registry; unsupported language features remain excluded or inconclusive.
- Added compilation-database ingestion and GN/Ninja database export/validation for existing build configurations.
- Added bounded Git partial-clone intake that selects source translation units and reachable in-repository headers without silently falling back to a full clone.
- Added targeted security-task profiles, mathematical specifications, documentation governance, structured JSON/SARIF output, and the local HTML Control Room.
- Updated CLI capabilities to distinguish integrated, partial, unsupported, and independently validated behavior.

### Release boundaries

Global/static arbitrary-alias Cross-TU Memory SSA, complete C/C++ semantics, full generated-build reproduction, and independently reviewed real-world vulnerability fixtures are not included. The CVE entries remain advisory intake metadata and are not analyzer detections; see [Vulnerability evidence](../reference/VULNERABILITY_EVIDENCE.md).

## 2.9.6 and earlier

Earlier releases are summarized in the [design history](DESIGN_HISTORY.md).

## Limitations

A stable version guarantees the documented interfaces and bounded contracts, not complete language conformance or universal vulnerability discovery.

## Validation

Packaging and verification commands are listed in [Capability gates](CAPABILITY_GATES.md) and [Test strategy](TEST_STRATEGY.md).

## References

[CLI](../reference/CLI.md) · [Architecture](../architecture/OVERVIEW.md) · [Mathematical Foundations](../specification/MATHEMATICAL_FOUNDATIONS.md) · [Security Validation](../reference/VULNERABILITY_EVIDENCE.md)
