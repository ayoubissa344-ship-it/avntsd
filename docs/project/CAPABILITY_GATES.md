# Capability gates

## Purpose

States the capability gates that bound the stable release and the evidence required to close each one.

## Scope

Covers the 3.x series.

## Release decision

Release 3.0.0 is stable for the bounded scope below. The broader capability requests are not represented as complete merely because corresponding registries or partial kernels exist.

| Gate | Current state | Evidence required to close |
|---|---|---|
| Global/alias-aware Cross-TU Memory SSA | PARTIAL: direct build-compatible pointer-parameter effects and represented CFG joins | Source-derived global/static object identities, conservative points-to/alias sets, shared-memory effects, indirect-call invalidation, cross-TU tests and soundness review |
| C/C++ security semantics | PARTIAL: Clang parses selected C17/C++17; AVIR lowering and transfer semantics cover a bounded subset | Feature-by-feature implementation and positive/negative tests for templates/instantiations, inline/header definitions, object lifetime, virtual dispatch, function pointers, conversions, exceptions, atomics and target ABI/ODR cases |
| GN/Ninja large-build integration | PARTIAL: consumes existing compilation databases; helper exports/validates GN/Ninja compile commands | Exact generated-header/action dependency resolution, response files, wrappers, toolchain/configuration variants, reproducible build provenance and a pinned V8 subsystem run |
| Real vulnerability validation | BLOCKED: 50 CVE intake records; 4 fixing commits pinned; 0 vulnerable revisions, 0 fixtures, 0 independent reviews, 0 benchmark-eligible cases | Legally admissible vulnerable/fixed revision pairs, reproducible fixtures and analyzer artifacts, reviewer distinct from fixture author, recorded review, and benchmark admission |

## Why this is not marked stable

A language parser accepting a translation unit does not mean the analyzer understands its semantics. A memory-effect graph over pointer parameters is not whole-program global Memory SSA. A compile database is not a complete build graph. An advisory index is not a vulnerability detection benchmark. Promoting any of these states to complete would make the release claims inaccurate.

## Stable-release acceptance policy

The stable release requires all four gates above to reach their documented acceptance state, plus:

- a completed aggregate regression report with no `FAIL`, `TIMEOUT`, or `NOT_RUN` entries;
- Maven/JUnit execution in a provisioned Java 21 environment;
- extracted-package validation, deterministic archive checksum and SBOM validation;
- independent review of the formal memory semantics and at least the admitted real-world vulnerability fixtures;
- published limitations, supported compiler versions, target ABI assumptions and reproducible commands.

No fixed number of additional feature rounds is promised. Once the four gates and release checks pass, feature development stops for 3.0.0 and only release-blocking fixes are accepted.
