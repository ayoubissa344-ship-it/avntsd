# C and C++ Language-Semantics Coverage Registry

## Purpose

avntSD does not attempt to reimplement the complete C or C++ grammar in Java. Clang owns parsing, name lookup and target-aware type information. avntSD owns the semantic contract that maps selected Clang AST constructs into AVIR and the analysis transfers that consume AVIR.

This separation is deliberate:

1. **Parse:** Clang accepts a translation unit under an explicitly selected language standard and target configuration.
2. **Lower:** the frontend maps a supported AST construct to one or more typed AVIR operations and control-flow edges.
3. **Interpret:** the analyzer gives those AVIR operations operational semantics in the interval, abstract-heap, symbolic or interprocedural domains.
4. **Verify:** a feature-specific regression establishes the supported behavior and its failure boundary.

A successful parse is not evidence that avntSD lowered the construct. A successful lowering is not evidence that every required semantic rule is implemented.

## Scope

Covers the feature registry and the separation of parsing, lowering and analyzer semantics.

## Canonical registry

`contracts/language-semantics.json` is the canonical feature inventory. It records a stable feature ID, relevant Clang AST kinds, lowering state, analyzer state, executable regression paths and a human-readable boundary. `schemas/language-semantics.schema.json` defines its data shape, and `scripts/validate-language-semantics.py` checks IDs, states, active profiles and test links.

Inspect it through the CLI:

```sh
avntsd language-support
avntsd language-support --profile CPP17 --format json
avntsd language-support --profile C17 --format json
```

A new language feature must be registered before implementation. Its engineering sequence is:

- identify the Clang AST node kinds and the relevant standard-version rules;
- specify the AVIR representation and source provenance;
- define transfer semantics, including aliasing, lifetime, integer and control-flow effects;
- implement lowering and analyzer behavior without dropping unsupported child operations;
- add a positive regression, a negative/unsupported regression and, where applicable, a cross-TU regression;
- promote the registry state only after all linked tests pass and the documentation states the exact target assumptions.

The registry is a semantic work queue and coverage ledger, not a count of implemented language features.

## Enabled language profiles

The source frontend currently enables **C17** for `.c` files and **C++17** for `.cpp`, `.cc`, `.cxx` and `.c++` files. Both profiles are partial. C23, C++20 and C++23 are explicitly not enabled as frontend profiles. Passing a compiler flag that requests another standard does not override avntSD's selected frontend profile.

The frontend uses Clang's AST output. It does not contain a hand-maintained parser for the complete C/C++ grammar. This gives broad syntax parsing and compiler type information while keeping the analyzer's actual semantic coverage explicit.

## Current semantic boundary

The registry currently enumerates 42 features. That number is inventory size, not a support percentage. Implemented areas include a bounded integral subset, selected control-flow, local pointer/memory operations, selected object/array operations, direct calls and build-compatible cross-TU pointer effects. Many constructs remain parse-only, gated or not lowered.

Notably incomplete or unavailable areas include general pointer arithmetic, source-derived global-memory effects, indirect calls, templates, lambdas, non-trivial constructors/destructors, complete exceptions, source-derived concurrency and atomic memory-order semantics, C++ modules, and complete target ABI/ODR behavior. C11 `_Atomic`/`atomic_*`, C++ atomic facilities, and recognized `__atomic_*`/`__sync_*` compiler builtins are conservatively gated with `C014`; this does not imply complete recognition of custom synchronization wrappers. Header declarations may be consumed for compilation context, but inline/template function definitions in headers are not yet a general lowered input surface. This is a material limitation for large C++ frameworks.

## Result semantics

A finding refers only to the rule and the AVIR function that was actually analyzed. `VERIFIED` does not mean that the whole translation unit, repository or language standard was verified. If frontend diagnostics omit a function, if a feature is gated, or if an effect becomes unknown, reports must preserve that boundary and must not promote it to a clean result.

See also [Clang Frontend](../architecture/CLANG_FRONTEND.md), [C++ Language Profile](CPP_LANGUAGE_PROFILE.md), [Architecture](../architecture/OVERVIEW.md), and [Security Task Profiles](SECURITY_TASK_PROFILES.md).


The `language-support --format json` CLI response is defined by [`schemas/language-support-report.schema.json`](../../schemas/language-support-report.schema.json). The underlying registry uses [`schemas/language-semantics.schema.json`](../../schemas/language-semantics.schema.json).
