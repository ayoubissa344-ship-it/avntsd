# Security model and trust boundaries

## Purpose

Defines the trust boundaries and safe-operation requirements of avntSD.

## Scope

Covers source ingestion, solver and replay execution, the Control Room and Git intake.

## Intended use

avntSD is a static-analysis and bounded symbolic-verification research tool for a documented subset of C++ and its normalized IR. It is intended for controlled analysis, rule prototyping, and evaluation. It is not a complete C++ verifier, a general-purpose vulnerability scanner, a malware sandbox, or a certification system.

## Analysis trust boundaries

1. **Source ingestion:** Clang parses translation units. avntSD applies a per-translation-unit timeout and AST-output limit. Those controls bound selected resource use but do not isolate Clang from the host.
2. **Semantic lowering:** only documented AST constructs are lowered. Unsupported constructs must generate diagnostics or make the affected result inconclusive. They must not be silently dropped.
3. **Typed model:** the current C++ profile is LP64 and is checked against Clang's predefined target macros. Other target ABIs are rejected by the current source-lowering profile.
4. **Memory model:** source-level symbolic pointer reasoning uses the shared `AbstractHeap` state for selected local scalar address/copy/load/store operations and known local alias writes. The domain defines field/index paths, may-alias relations, lattice joins, strong/weak updates, and widening, but Clang does not yet extract arrays, fields, dynamic allocations, pointer arithmetic, or object lifetime into it. It is not a general source-level heap proof. See `ABSTRACT_HEAP.md`.
5. **Symbolic model:** the solver proves properties over the encoded state and explored paths. Unsupported operations, cycles, incomplete call semantics, timeouts, and unknown memory remain inconclusive.
6. **Evidence:** source hash, IR hash, rule metadata, assumptions, path trace, solver queries and model data should be retained with the report. A report detached from its source revision and rule pack is harder to audit.
7. **Replay:** replay compiles and executes native code. It is intentionally opt-in and remains unsafe for untrusted input without external isolation. Typed `verify --replay` records the source parameter types and generated harness in the JSON evidence. This improves auditability, not containment.
8. **Abstract-domain contract:** unknown locations are top, not empty; strong stores require a singleton known target; multi-target stores are weak; unknown writes are visible to later reads; and `NO_ALIAS` requires every candidate pair to be disjoint. These rules are implemented in the abstract-heap kernel, but only source constructs actually lowered into the IR can affect source-level verification.

## Result meanings

- `VERIFIED`: the selected property holds in every explored feasible path under the represented semantics and assumptions.
- `VIOLATION`: a counterexample or modeled undefined behavior was found.
- `POTENTIAL`: a static/abstract analysis reports a possible issue without a complete proof of reachability or violation.
- `INCONCLUSIVE`: the available semantics or analysis did not justify a conclusion.

An integration must preserve these distinctions. It must not convert `INCONCLUSIVE` into a clean result or silently omit unsupported diagnostics.

## Local service, intake and cache hardening

- **Control Room.** Binds to loopback. Requests are rejected unless the `Host` header is a literal loopback or `localhost` authority with the exact listening port; `Origin`, when present, is checked the same way. No DNS resolution is performed, so DNS-rebinding pages cannot read analysis output.
- **Git intake.** Remote and ref values that start with `-` or contain control characters are refused, `--` precedes the remote, credential prompts are disabled, only `file`, `https`, `ssh` and `git` transports are allowed, and a timed-out clone has its descendant processes killed. Paths containing a `.git` component are rejected case-insensitively.
- **AST cache.** Entries are authenticated with a per-user HMAC (see [Incremental analysis](AST_CACHE.md)).
- **Native library.** Loaded only from an explicit absolute path, refused if group/other-writable, ABI-checked and known-answer tested (see [Native acceleration](NATIVE_ACCELERATION.md)).
- **Text decoding.** Source files and compiler output that are not valid UTF-8 are decoded leniently instead of aborting the scan.

## Native replay precautions

Use a disposable container or VM with no secrets, no host credentials, restricted filesystem access, no network, non-privileged user, CPU/memory limits, and a short wall-clock timeout. These controls must be configured outside avntSD. `--unsafe-allow-native-execution` records explicit operator acknowledgement; it does not create any of these protections. Review the recorded harness and compiler configuration before relying on replay evidence. A replay result is corroborating evidence for the exact execution environment, not a proof that all executions behave the same way.

## Adoption requirements for security teams

Before using avntSD as a production gate, an adopting team should:

- pin compiler, solver, JDK, rules, and project revision;
- validate SARIF mapping against its own code-scanning platform;
- build independently labelled corpora with confirmed true positives, false positives, false negatives, and inconclusive cases;
- evaluate unsupported-source diagnostics and timeout/error paths;
- review semantic soundness and rule assumptions independently;
- review the abstract-heap domain separately from the currently narrower Clang-to-IR memory extraction path;
- isolate source parsing and native replay at the OS/container boundary;
- retain SBOM, release checksum, source revision, and report artifacts;
- follow `LICENSE_STATUS.md`; no operative project license is approved in the current repository record.

The bundled regression examples are internal fixtures. They do not establish general detection accuracy or production readiness.
