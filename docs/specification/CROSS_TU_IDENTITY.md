# Canonical Cross-Translation-Unit Identity

## Purpose

Defines the build identity under which cross-translation-unit summaries may be applied.

## Scope

Covers the compiler, target and ABI compatibility gates for project-level summaries.

## Current status

Build provenance is carried by Clang-generated AVIR modules and consumed by `pipeline --execute` and `scan-git`. Project-wide pointer-parameter summaries are admitted only within exact build-compatible groups. The ordinary analyzer now consumes those admitted summaries as part of its abstract-heap call transfer.

The current memory graph includes call-effect uses and definitions plus explicit `memory-phi` nodes at represented CFG joins. This is a restricted Cross-TU Memory SSA integration, not a complete program-wide memory SSA graph. See [Cross-TU Memory SSA Mathematics](CROSS_TU_MEMORY_SSA.md) for the formal model.

## Translation-unit identity

A translation unit identity includes normalized source path and source-content SHA-256. Build compatibility additionally requires complete equality of language, language standard, target ABI, compile-configuration fingerprint, compiler identity and compiler version. Different but equivalent command spellings may be rejected because the policy intentionally prefers false incompatibility to an unproven merge.

Missing provenance is `INDETERMINATE`; any known mismatch is `INCOMPATIBLE`. A module without complete metadata is analyzed in isolation and cannot authorize Cross-TU substitution.

## Symbol identity

Cross-TU composition requires an externally linked canonical symbol and exactly one definition within the compatible build group. Internal-linkage, unknown-linkage, unresolved and ambiguous symbols are not merged. Display-name equality is not a symbol identity.

## Integrated memory effects

The supported effect set is `READ`, `WRITE`, `DEALLOCATE`, `ESCAPE` and `UNKNOWN`, with represented member/index paths and selected constant write values. Direct calls transfer supported effects into the caller's `AbstractHeap`. Incomplete summaries or unsupported actual-argument mappings invalidate memory precision. Multiple mutating formals mapped to the same actual pointer cause conservative havoc.

The evidence graph records translation-unit identity, compatible build groups, call sites, abstract memory locations, definitions, uses, phi inputs, havoc events and source/TU relationships.

## Current limitations

- Source-derived external globals and cross-TU global read/write effects are not integrated.
- Arbitrary pointer alias sets and pointer arithmetic are not implemented.
- Function pointers, indirect calls, complete virtual dispatch and dynamic interposition are not resolved.
- Full C++ ODR, templates, inline header definitions, modules and complete ABI semantics are not implemented.
- Exceptions, destructor unwinding and source-derived C/C++ concurrency semantics remain gated or unsupported.
- The memory SSA graph is limited to admitted cross-TU pointer-parameter call effects; it does not rename every source load/store or every heap object in the project.

A report state of `INTEGRATED_CROSS_TU_POINTER_EFFECTS` confirms this restricted integration only. It is not a claim that arbitrary project memory effects have been modeled.
