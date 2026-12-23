# Clang Source Frontend

## Purpose

Specifies how the Clang source frontend parses, type-checks and lowers C and C++ sources.

## Scope

Covers C17 and C++17 intake under the LP64 profile, diagnostics for rejected constructs, and resource bounds.

## Parsing and lowering

Clang provides source parsing, AST structure, symbol information and target-aware type facts. avntSD lowers supported AST operations into its frontend-independent AVIR and emits diagnostics when a construct cannot be represented. The frontend is intentionally not a second implementation of the C/C++ grammar.

Active source profiles are C17 (`.c`) and C++17 (`.cpp`, `.cc`, `.cxx`, `.c++`) under the documented LP64 target profile. C23/C++20/C++23 are not enabled frontend profiles. Run `avntsd language-support` or read [Language Semantics Coverage](../reference/LANGUAGE_COVERAGE.md) for the canonical AST-feature registry.

The parser/semantic boundary is strict:

- Clang parse success does not mean a function was lowered.
- AVIR lowering does not mean the analyzer models every operation.
- A gated, skipped or unsupported function is not a clean function.
- A property proof applies only to the analyzed IR and stated target/build assumptions.

## Supported source subset

The exact coverage is maintained by the registry. Current implemented areas include supported free-function definitions, scalar integral expressions, selected integral conversions, local scalar declarations, structured `if`/`while`/canonical `for` CFGs, a bounded local pointer and abstract-heap subset, selected member/array/allocation operations, direct calls, same-module effects, and build-compatible Cross-TU pointer-parameter effects.

Cross-TU execution uses canonical external symbols and complete build provenance. Constant pointer writes can be transferred into caller abstract-heap state; call-effect memory uses/definitions and explicit CFG phi nodes are represented in the evidence graph. It is not a general global-memory or arbitrary-alias analysis.

## Explicit exclusions and fail-closed gates

Recognized exception syntax, concurrency APIs, coroutines and `setjmp`/`longjmp` constructs are excluded by source feature gates because source-derived exceptional CFG and concurrency semantics are not implemented. Templates, lambdas, indirect calls, global-memory effects, general pointer arithmetic, non-trivial object lifetime and complete header inline/template definitions are not claimed as supported.

## Compilation databases

The frontend accepts `compile_commands.json` for local project analysis:

```sh
avntsd scan ./project --rules ./rules --compile-commands ./build/compile_commands.json --format sarif
avntsd pipeline ./project --execute --rules ./rules --compile-commands ./build/compile_commands.json --format json
```

Entries require `directory`, `file`, and `arguments[]` or `command`. The database is parsed without invoking a shell; environment expansion, command substitution and response-file expansion are not performed. The frontend uses the selected Clang executable, preserves supported per-TU flags and replaces the source standard with the active C17/C++17 profile. Duplicate source entries are rejected rather than choosing an arbitrary build configuration.

## Git partial scan

`avntsd scan-git` uses a blobless partial clone to materialize selected C/C++ source files and reachable in-repository headers, then calls the same Clang frontend and analyzer. The scanner does not currently build GN/Ninja projects or recreate generated headers. See [Git Partial Scanning](../reference/GIT_SCANNING.md).
