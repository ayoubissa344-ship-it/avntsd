# Cross-Translation-Unit Symbol Resolution

## Purpose

The project call graph must not infer function identity from a source-level spelling alone. In C++, a display name can denote overloads, namespaced declarations, or functions with different linkage. In C, file-local `static` functions may share a spelling while denoting unrelated entities.

## Scope

Covers canonical symbol identity and call resolution across the translation units supplied to one invocation.

## Current identity model

Each lowered function carries:

- `name`: source-level display name used in diagnostics and UI labels;
- `symbol`: Clang-derived mangled identity when Clang provides one, otherwise the source-level symbol spelling;
- `linkage`: `internal`, `external`, or `unknown`.

For functions with internal linkage, the frontend prefixes the symbol with the normalized translation-unit path. Calls carry both `callee` (display name) and optional `calleeSymbol` (canonical target identity). The project graph indexes lowered definitions by `symbol` and resolves a call only when that identity maps to exactly one lowered definition.

Legacy AVIR documents without symbol metadata remain loadable. Their graph edges use exact display-name matching, preserving compatibility but not gaining the precision of Clang-derived identity.

## Resolution outcomes

- One matching lowered definition: edge is emitted.
- No matching lowered definition: call is `unresolved`.
- Multiple matching lowered definitions: call is `ambiguous`; no edge is guessed.

## Explicit limits

This is a canonical direct-symbol resolver for the lowered subset, not a full linker. It does not yet model all C++ language linkage rules, anonymous-namespace identity, template specialization/linkage, inline and weak/COMDAT behavior, LTO, virtual dispatch, function pointers, dynamic symbol interposition, or ODR diagnostics. A declaration may be known to Clang but its definition may not be present or lowered in the analyzed project. Such a call remains unresolved.

The graph does not yet propagate scalar or memory summaries across translation-unit boundaries. A resolved edge is structural call-graph evidence, not proof that the callee's effects have been incorporated into the caller's abstract state.

## Validation

`scripts/smoke-project-call-graph.sh` exercises unique cross-TU external resolution, duplicate external definitions, fail-closed handling of C++ overloads, and same-named internal-linkage functions in separate translation units. These fixtures validate only the cases named above.
