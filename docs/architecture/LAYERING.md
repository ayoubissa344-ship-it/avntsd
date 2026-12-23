# Package layering

## Purpose

Defines the layer model of the `com.avntsd` packages and the rules that keep dependencies pointing in one direction.

## Scope

Covers the production sources under `src/main/java`. Test code, scripts and the native library are outside the model. The model is enforced by `scripts/test-architecture.sh`.

## Definitions

- **Layer:** a named group of packages. Layers are ordered from the lowest to the highest.
- **Dependency:** an `import` (single-type, wildcard or static) or a fully qualified reference from one package to a class of another package.
- **Implementation detail:** a concrete class that other packages must reach only through an interface and its registry.

## Specification

### Layer model

| Level | Layer | Packages | Role |
|---|---|---|---|
| 0 | foundation | `diag`, `expr`, `json`, `lang`, `util` | Diagnostics, expression AST and parser, JSON, language-level integer model, hashing and product identity. No dependency on other layers. |
| 1 | infrastructure | `integration`, `ir`, `registry`, `rules`, `solver` | IR and frontends, rule language, SMT encoding and solver backends, external adapters, catalog. |
| 2 | semantics | `semantic` | Typed semantic index, abstract heap, typed SMT encoding. |
| 3 | analysis | `analysis` | Data flow, abstract interpretation, loops, interprocedural and project-level analyses. |
| 4 | orchestration | `engine`, `symbolic` | Rule evaluation, project pipeline, Git intake, path-sensitive symbolic verification. |
| 5 | presentation | `report`, `web` | Text, JSON and SARIF reports; the Control Room server. |
| 6 | entry point | `cli` | Commands, dispatcher and process entry point. |

### Rules

1. **Direction.** A package may depend on its own package and on packages of strictly lower layers. A dependency on the same layer or a higher layer is a violation.
2. **No cycles.** The package dependency graph is acyclic. With rule 1 this is implied; the checker still reports a cycle explicitly.
3. **Complete model.** Every package under `com.avntsd` belongs to exactly one layer, and every package named in the model exists. A new package MUST be classified before it is merged.
4. **Interfaces over implementations.** `solver.Z3Solver`, `ir.ClangFrontend` and `ir.ClangSourceFrontend` may be referenced only from their own package. All other code uses `SolverBackend` with `SolverRegistry`, and `Frontend` with `FrontendRegistry`.
5. **JDK only.** Production code imports only `java.*`, `javax.*`, `com.sun.net.httpserver.*` and `com.avntsd.*`.
6. **Size limit.** No production source file exceeds 1,000 lines, and `cli/Main.java` stays a launcher of at most 60 lines.

### Cross-layer decoupling

The Control Room (`web`) must execute analysis through the command line, which is a higher layer. It receives a `web.CommandRunner` from the `ui` command, so the dependency points from `cli` to `web` only. The product version lives in `util.ProductInfo` so that low layers can record it without depending on `engine`.

### Changing the model

The model is the `ArchitectureRules.LAYERS` constant in `src/test/java/com/avntsd/architecture/`. A change to it is a design decision: update this document and the release notes in the same change.

## Limitations

The checker reads imports and qualified names. It does not detect reflection, `ServiceLoader` lookups or string-built class names, and it does not measure coupling inside a package.

## Validation

- `scripts/test-architecture.sh` runs the self-check, which writes small source trees that each break one rule and requires the checker to report it, and then checks the real sources. Exit status 1 lists every violation with file and line.
- `ArchitectureTest` runs the same checks under Maven.

## References

- [Architecture overview](OVERVIEW.md)
- [Extension points](EXTENSION_POINTS.md)
- [Component guide](COMPONENT_GUIDE.md)
