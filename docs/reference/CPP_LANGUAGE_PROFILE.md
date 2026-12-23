# C and C++ Source-Language Profile

## Purpose

States the C and C++ language profile accepted by the frontend and the constructs it rejects.

## Scope

Covers C17, C++17 and the LP64 target profile.

## Current frontend profile

avntSD uses Clang to parse and type-check source, then lowers a documented subset of Clang's AST into AVIR. The active source standards are C17 for `.c` files and C++17 for `.cpp`, `.cc`, `.cxx` and `.c++` files. C23, C++20 and C++23 are explicitly not enabled as source frontend profiles.

The canonical feature inventory is [Language Semantics Coverage](LANGUAGE_COVERAGE.md), stored in `contracts/language-semantics.json` and displayed by:

```sh
avntsd language-support
avntsd language-support --profile CPP17 --format json
```

The registry separates Clang parsing, AVIR lowering and analyzer semantics. `PARTIAL` means a restricted subset is implemented and regression-tested. `CLANG_PARSE` means the compiler can parse the construct but avntSD does not claim corresponding lowering/analysis. `FRONTEND_GATED` means recognized constructs are excluded with diagnostics. `NOT_LOWERED` and `NOT_ENABLED` mean no source-analysis support is claimed.

## Why the parser is not handwritten

Maintaining a separate full C/C++ grammar would duplicate parsing, name resolution, target typing, preprocessing and compiler extension behavior. Instead, Clang is the grammar and target-type authority; avntSD maintains an explicit semantic rule registry keyed by AST kinds. Each registered feature still requires its own AVIR representation, transfer semantics, proof obligations and executable tests. This is how language coverage expands without treating parser acceptance as semantic support.

## Important exclusions

The current frontend does not claim complete support for pointer arithmetic, globals, arbitrary aliases, function pointers, indirect/virtual dispatch, templates, lambdas, non-trivial constructors/destructors, C++ modules, full object lifetime, exceptions, or source-derived concurrency. Header declarations may be available to Clang, but inline/template function bodies in headers are not yet a complete lowering surface. Build-generated headers and exact compilation commands remain important for large projects.

## Result interpretation

`VERIFIED` applies only to the selected rule, represented AVIR, explored paths, target profile and listed assumptions. Unsupported source constructs must remain gated, diagnosed or inconclusive. They must never disappear silently from coverage.
