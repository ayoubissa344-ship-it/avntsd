# Documentation index

## Purpose

Entry point to the avntSD documentation: what exists, where it lives, and in which order to read it.

## Scope

Covers every maintained document under `docs/`. Root-level files (`README.md`, `CHANGELOG.md`, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `LICENSE`) and directory READMEs follow community conventions and are listed in the root `README.md`. The writing and naming rules are in the [documentation standard](project/DOCUMENTATION_STANDARD.md).

## Organization

| Folder | Content | Read it to |
|---|---|---|
| `architecture/` | Structure, components and runtime design | understand how avntSD is built and extended |
| `reference/` | Commands, formats, profiles and registries | use or integrate the tool |
| `specification/` | Semantics and mathematics of the analyses | review the soundness boundary of a result |
| `project/` | Standards, policy, release and licensing information | contribute, release or audit |

## Architecture

- [Overview](architecture/OVERVIEW.md): analysis pipeline and shared semantic contracts.
- [Layering](architecture/LAYERING.md): layer model and the rules enforced by the architecture test.
- [Extension points](architecture/EXTENSION_POINTS.md): `Command`, `SolverBackend` and `Frontend`.
- [Component guide](architecture/COMPONENT_GUIDE.md): every component, its guarantees and the known engineering limits.
- [Project pipeline](architecture/PROJECT_PIPELINE.md), [Clang frontend](architecture/CLANG_FRONTEND.md), [AST cache](architecture/AST_CACHE.md).
- [Control Room](architecture/CONTROL_ROOM.md), [Security model](architecture/SECURITY_MODEL.md), [Native acceleration](architecture/NATIVE_ACCELERATION.md).

## Reference

- [CLI](reference/CLI.md), [Rule language](reference/RULE_LANGUAGE.md), [IR format](reference/IR_FORMAT.md), [JSON catalog](reference/JSON_CATALOG.md).
- [Language coverage](reference/LANGUAGE_COVERAGE.md), [C and C++ profile](reference/CPP_LANGUAGE_PROFILE.md), [Analysis domains](reference/ANALYSIS_DOMAINS.md).
- [Git scanning](reference/GIT_SCANNING.md), [Build database](reference/BUILD_DATABASE.md).
- [Security task profiles](reference/SECURITY_TASK_PROFILES.md), [V8 review profile](reference/V8_REVIEW_PROFILE.md), [Vulnerability evidence](reference/VULNERABILITY_EVIDENCE.md).

## Specification

- [Mathematical foundations](specification/MATHEMATICAL_FOUNDATIONS.md) and [semantic mathematics](specification/SEMANTIC_MATHEMATICS.md).
- Memory: [abstract heap](specification/ABSTRACT_HEAP.md), [abstract interpretation with memory](specification/ABSTRACT_INTERPRETATION_MEMORY.md), [alias analysis](specification/ALIAS_ANALYSIS.md), [C++ memory semantics](specification/CPP_MEMORY_SEMANTICS.md).
- Calls and projects: [interprocedural effects](specification/INTERPROCEDURAL_MEMORY_EFFECTS.md), [cross-TU identity](specification/CROSS_TU_IDENTITY.md), [symbol resolution](specification/CROSS_TU_SYMBOL_RESOLUTION.md), [cross-TU memory SSA](specification/CROSS_TU_MEMORY_SSA.md).
- Other analyses: [data flow](specification/DATA_FLOW.md), [symbolic verification](specification/SYMBOLIC_VERIFICATION.md), [integer semantics](specification/CPP_INTEGER_SEMANTICS.md), [concurrency and exceptions](specification/CONCURRENCY_EXCEPTIONS.md).

## Project

- [Documentation standard](project/DOCUMENTATION_STANDARD.md), [engineering standards](project/ENGINEERING_STANDARDS.md), [test strategy](project/TEST_STRATEGY.md).
- [Release notes](project/RELEASE_NOTES.md), [issue register](project/ISSUE_REGISTER.md), [capability gates](project/CAPABILITY_GATES.md), [design history](project/DESIGN_HISTORY.md).
- [Licensing](project/LICENSING.md), [third-party notices](project/THIRD_PARTY_NOTICES.md), [brand assets](project/BRAND_ASSETS.md).

## Validation

`python3 scripts/validate-documentation.py` checks structure, naming, local links and the absence of operational results. `python3 scripts/validate-manifests.py` checks directory inventories.

## References

- [Documentation standard](project/DOCUMENTATION_STANDARD.md)
