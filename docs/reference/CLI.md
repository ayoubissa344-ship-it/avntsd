# avntsd command-line interface

## Purpose

Documents the command-line interface: commands, options, output formats and exit codes.

## Scope

Covers the `avntsd` executable. Machine-readable report schemas are kept in the `schemas` directory.

The CLI is the stable automation surface of avntSD. It is designed for local analysis and CI orchestration; it does not hide uncertainty to make pipelines appear green.

## Command map

| Command | Purpose | Typical output |
|---|---|---|
| `doctor` | Inspect the local toolchain | Text or JSON environment inventory |
| `ui` | Start the local Control Room | Loopback-only HTML UI connected to the CLI |
| `scan` | Run rule-based static and abstract analyses | Text, JSON, SARIF |
| `scan-git` | Analyze selected files from a partial Git clone | Text, JSON, SARIF |
| `pipeline` | Plan or execute the shared project-analysis pipeline | Text or JSON |
| `catalog` | Validate and inspect product manifests and evidence registries | Text or JSON |
| `verify` | Run bounded symbolic property checks | Text, JSON, SARIF with solver evidence |
| `semantic` | Inspect the shared semantic model | Text or JSON types, memory, alias, CFG |
| `inspect` | Inspect normalized functions and blocks | Text or JSON IR structure |
| `dataflow` | Show data-flow facts | Text or JSON data-flow facts |
| `interprocedural` | Inspect supported call graph and summaries | Text or JSON call graph and summaries |
| `validate-rule` | Validate a rule file | Diagnostics and process status |
| `loop-check` | Check supplied loop induction obligations | Solver-backed obligation report |
| `integer-check` | Inspect supported LP64 integer arithmetic | Constant arithmetic classification |
| `replay` | Run a native replay harness | Replay outcome and compiler output |
| `capabilities` | Print coverage boundaries and stable release scope | Text or JSON capability matrix |
| `completion` | Emit shell completion definitions | Bash, Zsh, or Fish source |
| `version`, `help` | Identify the tool and its interface | Text |

## Local Control Room

Start the browser interface against one fixed project directory:

```sh
bin/avntsd ui ./project --host 127.0.0.1 --port 8765
```

Open the printed local URL. The server binds only to a loopback address, exposes a fixed command allowlist, serves bundled HTML/SVG resources, and reads source files only beneath the selected project root. The UI does not execute shell commands or run pattern-only scans; its analysis actions call the same CLI entrypoints and display their actual JSON/SARIF outputs. Stop the server with Ctrl+C.

## Recommended workflow

Inspect the environment and the semantic model before asking the verifier for a proof:

```sh
bin/avntsd doctor --format json
bin/avntsd capabilities --format json
bin/avntsd semantic ./project --format json --output reports/semantic.json
bin/avntsd inspect ./project --format json --output reports/ir.json
bin/avntsd dataflow ./project --format json --output reports/dataflow.json
bin/avntsd interprocedural ./project --format json --output reports/calls.json
bin/avntsd scan ./project --rules ./rules --format sarif --output reports/scan.sarif
bin/avntsd verify ./project --rules ./rules --solver z3 --timeout-ms 10000 \
  --format sarif --output reports/verify.sarif --strict
```

`--strict` returns a nonzero status when findings are `POTENTIAL` or `INCONCLUSIVE`, as well as for established violations. Without `--strict`, uncertainty remains visible in the report and may not produce a nonzero exit code. CI policy should decide explicitly how to handle each status.

## Compilation database input

The source-analysis commands `scan`, `verify`, `semantic`, `inspect`, `dataflow`, and `interprocedural` accept `--compile-commands <file>`. The file must be a standard `compile_commands.json`; each translation unit uses its own `directory` and flags. `arguments[]` is preferred, while `command` supports simple quoted command lines without shell expansion. The selected `--clang` executable is used instead of executing the compiler token recorded in the database. Multiple configurations for the same source file are rejected. See [CLANG_FRONTEND.md](../architecture/CLANG_FRONTEND.md) for path resolution, flag filtering, and language/ABI constraints.

Example:

```sh
bin/avntsd inspect ./project --compile-commands ./build/compile_commands.json --format json
```

## Help and shell integration

```sh
bin/avntsd help
bin/avntsd help verify
bin/avntsd scan --help
bin/avntsd completion bash > ~/.avntsd-completion
bin/avntsd completion zsh > ~/.avntsd-completion
bin/avntsd completion fish > ~/.config/fish/completions/avntsd.fish
```

The generated completion scripts provide command and option-name completion. They do not currently inspect project context or dynamically enumerate rule files.

## Unified project pipeline

`pipeline <project-root> --execute --rules <file-or-directory>` invokes Clang (unless authored AVIR is present), constructs the project memory model, and delegates findings to the shared analyzer. `scanStateApplied` is true because complete compatible cross-TU pointer-parameter effects participate in abstract-heap call transfer. The restricted Memory SSA evidence graph includes memory uses, definitions, conservative invalidations and CFG phi versions for represented call-effect locations. Global-memory SSA, arbitrary aliases, indirect targets and complete C++ ABI semantics are not implemented. Missing or mismatched compile identity blocks aggregation. See [Unified Pipeline](../architecture/PROJECT_PIPELINE.md) and [Cross-TU Memory SSA Mathematics](../specification/CROSS_TU_MEMORY_SSA.md).

## Semantic JSON contract

`semantic --format json` emits schema `avntsd-semantic/3`. The top-level `heapDomain` object describes the abstract heap kernel and reports the integrated source operation set: local object addresses, member paths, constant/wildcard array indices, supported allocation/deallocation, scalar heap loads/stores, and lifetime checks. This is partial source-level heap support, not complete C++ memory semantics. Function records include `loopInvariantCandidates`, whose entries are structural candidates marked `CANDIDATE_NOT_PROVED`, never proof results. Type values are structured objects containing `spelling`, `kind`, `bits`, and `signed`, with `pointeeType` for pointer types. Alias entries are objects with `left`, `right`, and `relation`; points-to values are arrays of target names. Function records include parameter names, source location, return type, local types, CFG cycle identifiers, memory-operation counts (object addresses, member paths, array paths, allocations, deallocations, heap loads/stores), and limitations. Points-to and alias facts include the field/index paths that the normalized IR can represent. Consumers should validate the schema field before reading the report.

The other structural commands have independent versioned schemas:

- `inspect --format json` emits `avntsd-ir-inspect/1`. Each module contains its source and IR identity; each function contains parameters, return and variable types, source location, and ordered basic blocks. A statement has a stable `kind` plus typed fields; terminators are `goto`, `branch`, or `return` objects.
- `dataflow --format json` emits `avntsd-dataflow/1`. It records definitions and, for each block, reaching-definition input/output sets, constant input/output maps, use-def links, iteration count, and convergence state.
- `interprocedural --format json` emits `avntsd-interprocedural/6`. It records module-local call information and the project-wide direct-call graph. Project nodes include `source-file::function@canonical-symbol` identities. Clang-derived mangled names provide canonical identities, and internal-linkage functions are scoped to their translation unit. Function and call summaries are keyed by canonical symbols; supported overloaded definitions remain in AVIR and overload-specific direct calls can be resolved. Legacy calls without symbol metadata use unique-name fallback only; ambiguous names remain unresolved/ambiguous. Legacy IR without symbol metadata uses conservative exact-name fallback. Unresolved calls remain unresolved, and multiple definitions remain ambiguous. Project-wide recursive strongly connected components are included. Scalar return summaries and supported pointer may-effect summaries are also computed project-wide when a canonical symbol resolves to one unique definition. These summaries are keyed by `source-file::function@canonical-symbol`; duplicate definitions remain ambiguous. The shared `scan` abstract-interpretation transfer path consumes supported build-compatible cross-TU pointer-parameter effects through `ProjectMemorySsa`; this is limited to unique direct external targets and represented pointer paths. The report does not claim full C++ linker/ODR resolution, global-memory SSA, arbitrary alias analysis, indirect-call resolution, or complete virtual/function-pointer dispatch.

All three commands accept `--output <path>`. Report files are written through a temporary sibling file and then renamed into place where the filesystem supports atomic moves. Standard output remains free for piping when a report path is selected.

## Output and process behavior

- `--format text|json|sarif` selects report serialization where supported.
- `--output <path>` writes a report to a file and keeps standard output suitable for scripts.
- Diagnostics go to standard error when a report is written to a file.
- Exit `0` means no established violation under the selected exit policy; it does not mean the project is secure.
- Exit `1` means an established violation, or uncertainty under `--strict`.
- Exit `2` means usage or configuration error.
- Exit `3` means invalid rules or IR.
- Exit `4` means internal or I/O failure.

## Native replay and evidence

`verify --replay` and `replay` require `--unsafe-allow-native-execution`. The flag does not sandbox the program. Use native replay only for trusted source within a separately isolated environment. See `SECURITY_MODEL.md`.

For a typed Clang module, `verify --replay` uses the parameter `ValueType` metadata when decoding a QF_BV model and creating the native harness. The JSON `nativeReplay` object records:

- `status`, `message`, and `elapsedMs`;
- `executionMode: NATIVE_UNSANDBOXED` and the selected compiler;
- `parameterTypes`, including source spelling, bit width, and signedness;
- `harness`, the exact generated wrapper used for the run.

The top-level finding separately retains the source, IR, and rule hashes. Keep the report with the exact source revision and rule pack. The standalone `replay` command is a manual convenience path; without source-derived type metadata it must not be treated as a typed C++ counterexample reproduction. For fixed-width semantics, prefer `verify --replay` on source that avntSD can lower.

## Abstract heap metadata

The `semantic` JSON report includes a top-level `heapDomain` descriptor. It identifies the abstract location selectors, alias relation, lattice join, update policy, and widening strategy. Its `sourceExtraction` field identifies the Clang-derived local object/member/array/trivial-allocation subset. `fieldArrayAllocationExtraction` is `integrated-partial`; the descriptor also reports lifetime/deallocation policy, array-bound policy, and union active-member limitations. Global/escaped storage, pointer arithmetic, ownership, non-trivial object lifetimes, and allocator families remain outside the source profile. Loop candidate entries are structural suggestions and must not be interpreted as discharged invariants.


## `catalog`

`avntsd catalog [<repository-root>] [--format text|json]` loads the repository's directory manifests and domain JSON artifacts into a validated project catalog. It reports module inventory, contract ownership, CVE intake stages, synthetic regression scenarios, benchmark baseline metadata, and CycloneDX SBOM metadata. JSON output uses `avntsd-project-catalog/1`. Any manifest, inventory, or referenced-path integrity error causes exit code `3`. See [JSON Catalog](JSON_CATALOG.md) for trust boundaries and schema definitions.


## `pipeline`

`avntsd pipeline <project-root> [--repository-root <path>] [--format text|json]` builds a deterministic contract schedule and project inventory without executing analysis. Add `--execute --rules <file-or-directory>` to invoke the existing Clang frontend (when authored IR is absent) and the current rule analyzer through the pipeline. Optional frontend controls are `--clang <path>`, repeated `--clang-arg <arg>`, and `--compile-commands <file>`. Execution reports contain findings, finding-level evidence nodes, diagnostics, and counts derived from analyzer output. Cross-translation-unit memory-effect substitution remains unsupported and is explicitly reported. See [Unified Pipeline](../architecture/PROJECT_PIPELINE.md).


## `language-support`

`avntsd language-support [--profile C17|C23|CPP17|CPP20|CPP23] [--format text|json]` prints the canonical language-semantics registry. It distinguishes Clang parsing from AVIR lowering and analyzer transfer; it is a coverage ledger, not a declaration that all standard-language features are supported.

## `scan-git`

`avntsd scan-git <git-url> --rules <file-or-directory> [--ref <branch|tag|commit>] [--include <glob>] [--header-include <glob>] [--max-files <n>] [--format text|json|sarif]` uses a blobless partial clone and fetches selected translation-unit blobs plus bounded in-repository header dependencies. `--keep-worktree` retains the selected partial workspace. There is no automatic full-clone fallback. The nested `gitScan` object follows [git-scan.schema.json](../../schemas/git-scan.schema.json). Complex build-system reproduction, generated headers, macro-generated include paths, and complete V8-scale semantics remain unsupported; see [Git Partial Scanning](GIT_SCANNING.md).

## Mathematical specifications

The canonical index is [Mathematical Foundations](../specification/MATHEMATICAL_FOUNDATIONS.md). It links the abstract interpretation, heap, alias, Cross-TU Memory SSA, project-summary, integer, and symbolic-verification specifications. The HTML Control Room includes a Mathematical Model tab summarizing the same model boundaries.

## Stable release scope

`avntsd capabilities --format json` reports integrated, partial, and unsupported behavior. Release 3.0.1 retains the bounded 3.0.0 contracts in [Release Scope](../project/CAPABILITY_GATES.md); it does not claim complete C/C++ conformance or universal vulnerability discovery.
