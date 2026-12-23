# JSON Catalog and Machine-Readable Contracts

## Purpose

Documents the project catalog that links directory manifests, contracts, corpora, the benchmark baseline and the SBOM.

## Scope

Covers the `catalog` command, its schema and the Control Room endpoint.

`avntsd catalog [repository-root] [--format text|json]` loads the product's machine-readable project records into one read-only catalog. The JSON output uses `avntsd-project-catalog/1` and is also exposed to the local Control Room at `GET /api/catalog`.

## Inputs

| Artifact | Role | What the runtime reports |
|---|---|---|
| `manifest.json` in each managed directory | Directory ownership and inventory | Module identity, file/directory inventory, contract references, documentation references, CLI commands, architecture pipeline |
| `contracts/registry.json` | Canonical contract definitions | Stable contract IDs, owners, test/validator links, and all consuming modules |
| `tests/corpus/real-world-candidates/manifest.json` | CVE intake and provenance ledger | Intake stage, fixing/vulnerable revision pins, fixtures, reviews, evaluation and benchmark admission |
| `tests/corpus/internal-synthetic/manifest.json` | Self-authored regression scenarios | Expected outcome distribution, fixture existence, scenario identifiers and purposes |
| `benchmarks/baseline.json` | Curated deterministic regression baseline | Baseline identity, project/rule paths and expected outcome distribution |
| `avntsd.cdx.json` | CycloneDX software bill of materials | SBOM format/version and component counts by type |

## Trust and admission rules

The real-world candidate corpus is an intake/provenance index, not a set of vulnerabilities detected by avntSD. Its current records are not analyzer evaluations. A fixing commit does not establish a vulnerable source revision. A record is not benchmark-eligible until the vulnerable revision, a source fixture, an analyzer artifact, and independent review gates have all been satisfied.

The internal synthetic corpus is self-authored. It is not independent evidence and does not establish detection of real-world vulnerabilities. Its `VERIFIED`, `INCONCLUSIVE`, and `DIAGNOSTIC` expectations are regression contracts for the named functions and fixtures only.

The curated benchmark is a deterministic regression baseline, not an independent accuracy or recall benchmark. The SBOM describes declared product and tool components; it is not a security attestation.

## Runtime validation

The catalog loader checks:

- JSON parseability and supported directory-manifest schema.
- Unique manifest IDs and directory identity.
- Resolution of every module contract reference against the canonical contract registry, including consumer links and orphan-definition detection.
- Exact directory file/subdirectory inventories.
- Existence and filesystem type of documented contract references.
- Root containment, including symlink resolution, for referenced files.
- Corpus schema identifiers, duplicate CVE IDs, immutable commit-pin shape, fixture presence, and conservative review/eligibility counts.
- Baseline and SBOM presence and structural fields.

A catalog with any integrity error is returned with `integrity.status = INVALID`; the CLI exits with code `3`. The loader does not silently repair manifests. Use `scripts/update-manifests.py` only after reviewing intended structural changes.

## JSON Schema documents

The `schemas/` directory contains JSON Schema Draft 2020-12 descriptions for directory manifests, both corpus types, the curated benchmark, and the runtime catalog. The dependency-free Java runtime enforces the product-specific invariants directly; it does not claim to execute a general JSON Schema validator.
