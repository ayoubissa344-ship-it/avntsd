# Targeted Security Task Profiles

## Purpose

Defines the targeted security task profiles supported by the analysis kernel.

## Scope

Covers task definitions, participating components and the conditions that force an inconclusive result.

## Product strategy

avntSD is organized around one analysis kernel and a set of task profiles. A task profile states exactly what the analyzer is being asked to establish, which semantic components participate, what test evidence constitutes success, and which constructs force an inconclusive or gated result.

The source frontends (local project, authored AVIR and partial Git intake) are adapters. They feed the same AVIR validation, `Analyzer`, interval domain, abstract heap, project memory analysis, evidence graph and report format. They do not carry separate vulnerability engines. Optional tools such as CBMC or Z3 are explicitly selected verification backends and their results remain distinguished from the core analyzer's results.

## Canonical task registry

`contracts/security-task-registry.json` defines the current targeted tasks. Each entry has a stable identifier, classes, engine path, acceptance criteria, linked executable tests and limitations. Run the contract check with:

```sh
scripts/validate-security-tasks.py
```

Current task families include:

- fixed-width integer overflow, signedness and truncation in the supported LP64 subset;
- constant local array/member access bounds;
- represented allocation, deallocation and use-after-free lifetime cases;
- cross-translation-unit pointer-parameter writes;
- mutating pointer-argument alias collisions;
- unknown external-call memory invalidation;
- fail-closed exception and concurrency gates;
- large Git repository intake and targeted source triage.

A task marked `PARTIAL_VALIDATED` is validated only for the exact preconditions and source patterns in its acceptance criteria. `FAIL_CLOSED_VALIDATED` means the analyzer correctly refuses to claim certainty in a dangerous ambiguous case; it does not mean the vulnerability class is completely detected. `FRONTEND_GATED` means affected source constructs are excluded with explicit diagnostics rather than analyzed under incomplete semantics.

## What counts as a strong result

A strong result is not a high count of alerts. It is a finding or proof with:

1. a specific rule and source location;
2. a supported lowering path and target/build provenance;
3. a concrete witness or a stated abstract proof obligation;
4. memory and call-effect evidence sufficient to reproduce the result;
5. explicit assumptions and unsupported operations;
6. a regression that fails if the result is lost or becomes unsound.

The primary quality metrics are validated task coverage, evidence completeness, sound fail-closed behavior, reproducibility and independently reviewed true/false positives. Alert volume and raw LOC are not quality metrics.

## Large repositories and V8-class codebases

V8 is an intended stress target, not a claim of current full compatibility. A meaningful V8 campaign will require build-accurate GN/Ninja compilation commands, generated headers, the repository's exact toolchain and defines, broader header definition support, template instantiation handling, inline methods, indirect/virtual call resolution, global-memory effects and significantly deeper C++ lifetime/exception semantics.

The present partial Git scanner makes selective repository intake possible without downloading every blob. It can select translation units, materialize direct in-repository headers and run the shared analyzer on the supported subset. It cannot make missing build configuration or unsupported C++ semantics disappear. Its output must identify unscanned files and frontend omissions.

## V8 security review profile

The target-specific V8 profile is defined in [V8 Security Review Profile](V8_REVIEW_PROFILE.md) and `contracts/v8-security-review-profile.json`. It specifies build provenance, source focus areas, bounded security properties, semantic gates, and result-classification requirements. Its status is `PROFILE_DEFINED_NOT_V8_VALIDATED`: no V8 translation unit has been analyzed in the current workspace. A real V8 campaign requires a pinned checkout and the matching GN/Ninja-generated compilation database.

## Release boundary

Release 3.0.0 established the bounded stable architecture. Release 3.0.1 is a maintenance increment that improves partial-coverage reporting, compile-database validation, atomic feature gates, and solver resource safety. Neither release promises complete C/C++ conformance or universal vulnerability discovery. New semantic coverage must be backed by positive, negative, cross-translation-unit (where applicable), and fail-closed regression evidence.
