# Engineering Standards

## Purpose

Defines naming, layering, testing and documentation standards for avntSD contributors.

## Scope

Applies to all repository content.

## 1. Product identity

The product name is **avntSD**. The command-line executable is **`avntsd`**. The Java root package is **`com.avntsd`**, the Maven artifact is **`avntsd`**, and repository-local machine-readable metadata uses the `avntsd-*` schema prefix. These names are not interchangeable in user-facing prose: use the product name for the product, the lowercase form for executable commands and artifact identifiers, and the package name only for Java namespaces.

Do not introduce alternate spellings, decorative capitalization, unexplained abbreviations, or one-off subsystem names. A new public name requires an architecture decision record and updates to the root manifest, CLI reference, and release documentation.

## 2. Naming conventions

| Surface | Required convention | Examples |
|---|---|---|
| Java types | `UpperCamelCase`; descriptive noun or noun phrase | `ProjectCallGraph` |
| Java methods/fields | `lowerCamelCase`; behavior-oriented verbs for methods | `resolveDefinition` |
| Java packages | lowercase semantic domain | `com.avntsd.semantic` |
| JUnit tests | `<Subject>Test.java` | `ClangFrontendTest.java` |
| Executable contracts | `<Subject>Contract.java` | `AbstractHeapContract.java` |
| Standalone smoke tests | `<subject>-<scope>.sh` with the stable `smoke-` prefix | `smoke-project-call-graph.sh` |
| Validators | `validate-<subject>.py` | `validate-manifests.py` |
| Engineering scripts | fixed verbs from `build`, `package`, `benchmark`, `regression`, `sbom`, `update-manifests` | `package.sh` |
| Markdown documentation | `UPPER_SNAKE_CASE.md`; README is the sole conventional exception | `TEST_STRATEGY.md` |
| JSON metadata | `manifest.json` in each managed directory; versioned schema | `avntsd-directory-manifest/1` |
| CLI commands/options | lowercase kebab-case; stable, documented nouns | `project-call-graph`, `--format` |

Existing names are grandfathered until a dedicated migration can update every reference atomically. New files must follow this table. Never rename a public CLI command or serialized field merely to make it look tidier; that requires a compatibility and migration plan.

## 3. Directory manifests and ownership

Every managed source, test, documentation, script, fixture, example, benchmark, and repository-automation directory owns a `manifest.json`. Generated output and VCS metadata directories are excluded. Each manifest records:

- stable directory ID, path, and architectural kind;
- exact immediate file and child-directory inventory;
- owned contracts, documentation, CLI surfaces, and dependencies;
- explicit change policy.

The root manifest is the product-level registry. Subsystem manifests are the local ownership records. A file belongs to exactly one directory manifest. A structural change is incomplete until all affected manifests are updated. The validator rejects stale and unlisted inventory entries. The manifests are not a substitute for source code, API schemas, or dependency lockfiles.

As subsystem metadata is populated, references must be repository-relative paths or stable IDs, never machine-specific absolute paths. Cross-subsystem references must point to an existing manifest ID or an existing file. Cycles in declared subsystem dependencies are forbidden unless an architecture decision explicitly justifies them.

## 4. Test architecture

Tests are evidence, not decoration. Every test must have a clear owner, stable identifier, scope, fixture provenance, expected result, and a failure message that identifies the violated contract.

The required evidence layers are:

1. **Unit tests:** deterministic behavior of a small class or function.
2. **Domain contracts:** algebraic laws and invariants of abstract domains, transfer functions, and state joins.
3. **Frontend tests:** source-language constructs, diagnostics, source locations, and AST-to-IR lowering.
4. **IR contract tests:** schema validity, referential integrity, type constraints, and CFG consistency.
5. **Subsystem integration:** interactions between analysis components, including conservative behavior at unsupported boundaries.
6. **Project integration:** multiple translation units, project manifests, symbol identity, and project-wide orchestration.
7. **CLI/report integration:** argument parsing, exit semantics, stable output schemas, SARIF, and deterministic serialization.
8. **Differential tests:** comparison with an independent compiler, solver, or reference implementation where the comparison is valid.
9. **Property/metamorphic tests:** generated inputs and transformations with stated invariants.
10. **Regression tests:** fixed previously observed defects and preserved counterexamples.
11. **Performance tests:** named workloads, environment metadata, resource limits, and reproducible measurements.
12. **Negative tests:** unsupported, malformed, ambiguous, or unsafe cases must produce diagnostics or `INCONCLUSIVE`, never an unjustified safe result.

A smoke script is an orchestration convenience, not a substitute for test taxonomy. Test names must describe the subsystem or contract, not claim broad coverage. Test output belongs in execution logs or generated validation artifacts. Architecture and design documents must not be used as rolling PASS/FAIL dashboards.

A generated execution report must distinguish `PASS`, `FAIL`, `SKIP`, `TIMEOUT`, and `NOT_RUN`, include command and environment, and list assertions or test cases covered. A missing report is not evidence of success.

## 5. Documentation architecture

Documentation has separate purposes:

- `README.md`: product overview, supported workflow, installation, quick start, explicit capability boundaries.
- `docs/architecture/OVERVIEW.md`: component model, data flow, ownership, trust boundaries, lifecycle, and extension points.
- `docs/reference/CLI.md`: normative CLI syntax and output contracts.
- domain documents: mathematical definitions, transfer semantics, assumptions, invariants, soundness limits, and counterexamples.
- `docs/project/TEST_STRATEGY.md`: test taxonomy, evidence policy, fixture provenance, and release gates.
- `docs/project/ENGINEERING_STANDARDS.md`: repository-wide engineering rules.
- `docs/project/DESIGN_HISTORY.md`: summary of past engineering stages; never a statement of current capability.
- `docs/architecture/LAYERING.md` and `docs/architecture/EXTENSION_POINTS.md`: package layer model and extension interfaces, enforced by `scripts/test-architecture.sh`.
- generated validation reports: execution-specific results, never manually maintained design prose.

Every algorithm document should state its input abstraction, transfer relation, join/widening behavior where applicable, termination conditions, soundness assumptions, unsupported cases, and the evidence that exercises it. Equations must define symbols and domains. Claims such as *complete*, *sound*, *verified*, *supported*, or *production-ready* require an explicit scope and evidence.

Do not paste a list of test outcomes into a design document. Link the owning test contract and describe what it establishes. Test outcomes are not recorded in release notes either; they belong to generated execution reports.

## 6. Source comments and API contracts

A comment must add information that cannot be recovered cheaply from the code. Prefer explaining *why*, invariants, ownership, units, preconditions, postconditions, concurrency assumptions, and conservative fallbacks. Do not narrate obvious syntax.

Comments must never describe code that does not exist. A reference to a method, class, field, CLI option, diagnostic, schema field, or algorithm must resolve to a real symbol or documented contract. Remove stale TODOs and placeholder promises; track unfinished work in a versioned issue/decision record with an owner and acceptance criteria.

Public and cross-subsystem APIs require contracts describing accepted inputs, outputs, failure modes, side effects, determinism, and compatibility. Unsupported behavior must be explicit and fail closed where required.

## 7. Architecture integration rule

The target is one product pipeline, not a collection of disconnected analyzers. The canonical direction is:

`CLI -> Project Model -> Frontend/IR -> Symbol & Dependency Graph -> Analysis Scheduler -> Shared Evidence Model -> Reporters`

Subsystems may retain specialized algorithms, but they must consume and produce declared contracts. The project model owns translation-unit configuration and provenance. The evidence model owns status, source locations, assumptions, diagnostics, and reproducibility metadata. Reporters serialize evidence; they do not reinterpret analysis semantics.

No subsystem may silently invent fallback semantics when an upstream contract is missing. It must emit a diagnostic, preserve uncertainty, or stop the affected proof path.

## 8. Change and release gates

A change is not complete until:

- implementation and its owning tests are present;
- positive and negative cases are covered at the appropriate layer;
- public contracts and manifests are updated;
- documentation describes actual behavior and limits;
- repository validators pass;
- the relevant regression suite has completed, with skipped or timed-out checks disclosed;
- release artifacts and checksums are regenerated when a release is produced.

A version increment is reserved for a coherent, tested product change. A documentation-only governance correction does not justify pretending that analysis capability increased.
