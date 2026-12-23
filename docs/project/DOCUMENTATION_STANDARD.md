# Documentation Standard

## Purpose

This standard defines one structure, terminology policy, mathematical notation policy, and maintenance contract for every avntSD document.

## Scope

It applies to product documentation, architecture records, CLI references, algorithm specifications, release notes, and developer guides. The design history is a summary of past stages and MUST NOT be used as current capability documentation.

## Required document structure

Every maintained technical document must begin with a single H1 title and then provide these sections in order, adapting the section names only when the document type requires it:

1. `## Purpose` — one concise paragraph explaining why the document exists.
2. `## Scope` — what components, language profiles, versions, and workflows are covered and excluded.
3. `## Definitions` or `## Interface` — terminology, inputs, outputs, commands, or data structures needed to read the document.
4. `## Specification` or the main subject sections — normative behavior and implementation details.
5. `## Limitations` — unsupported cases, assumptions, and uncertainty boundaries.
6. `## Validation` — exact test entry points and what they establish; do not invent results or put rolling test dashboards in design documents.
7. `## References` — repository-local related documents and authoritative external specifications.

Short reference documents may omit sections that genuinely do not apply, but MUST still state Purpose and Scope. When a section is not applicable, state that explicitly rather than silently dropping the contract. Root-level project files (`README.md`, `CHANGELOG.md`, `CONTRIBUTING.md`, `SECURITY.md`, `CODE_OF_CONDUCT.md`, `LICENSE`, `LICENSE_STATUS.md`) and directory `README.md` files follow their community-standard formats and are exempt from the section ordering; `README.md` and directory READMEs must still state purpose and scope. The root `README.md` must also state the product purpose, scope and trust boundary.

## Writing and formatting

- Use UTF-8, LF line endings, exactly one H1, and hierarchical H2/H3 headings. Maintained documents MUST include Purpose and Scope as H2 sections.
- Use sentence case for headings; use `UPPER_SNAKE_CASE.md` filenames except `README.md`. A filename names the subject, never a version, date, round or status.
- Use `avntSD` for the product, `avntsd` for the executable, and `com.avntsd` for Java packages. Use descriptive `UPPER_SNAKE_CASE.md` names for maintained technical documents; reserve `README.md` for directory entry points.
- Use normative terms consistently: **MUST**, **MUST NOT**, **SHOULD**, and **MAY**.
- Use fenced code blocks with a language identifier; use tables only for compact comparisons.
- Define every symbol before or immediately after its first mathematical use. State domains, units, assumptions, and quantifiers.
- Distinguish source parsing, IR lowering, analyzer semantics, proof status, and benchmark status. Parsing is not semantic support; an indexed advisory is not a tested vulnerability.
- Every claim of `VERIFIED`, `SUPPORTED`, `COMPLETE`, or `SOUND` must state its exact model boundary and supporting validation contract.
- Do not use marketing adjectives, unexplained abbreviations, unsupported coverage percentages, or claims of universal vulnerability discovery.

## Mathematical document contract

A mathematical specification MUST identify: (1) concrete and abstract domains, (2) abstraction/concretization relation where applicable, (3) transfer functions, (4) join and widening operators, (5) fixed-point or solver termination conditions, (6) soundness assumptions, (7) unsupported semantics, and (8) executable tests that exercise the stated laws. Equations must use consistent notation and must not imply a stronger implementation than the code provides.

## Repository organization

- `README.md` is the public entry point and contains installation, quick start, capability boundaries, safety notes, and links to canonical references.
- `docs/README.md` is the documentation index. Documents are grouped by purpose: `docs/project/` (standards, policy, release information), `docs/architecture/` (structure and components), `docs/reference/` (interfaces, formats, profiles) and `docs/specification/` (semantics and mathematics).
- Documents MUST NOT record operational results: no pass or fail counts, timings, throughput figures, machine descriptions, or statements about what was or was not run in a particular environment. Verification is described by its entry points and the claim it supports (the `Validation` section); results belong in generated reports.
- `docs/project/RELEASE_NOTES.md` describes shipped behavior. `docs/architecture/OVERVIEW.md` describes component boundaries. `docs/reference/CLI.md` is authoritative for user-facing command syntax.
- A fact MUST have one canonical home. Other documents SHOULD link to that home rather than copy a second, potentially stale specification.
- Every new or renamed file MUST be reflected in its nearest directory manifest and relevant documentation index.

## Change control

A documentation change is complete only when local links, the documentation index, and directory manifests are updated. Public CLI syntax and JSON fields must agree with `docs/reference/CLI.md`, schemas, help output, and tests. Release notes describe shipped behavior; design documents describe stable contracts; validation records describe one concrete run.
