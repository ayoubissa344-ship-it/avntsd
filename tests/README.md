# Test System Layout

The test tree separates executable test layers from test data and orchestration. A test belongs in one primary layer; helper code must not become a second, undocumented test framework.

```text
src/test/java/com/avntsd/
├── unit/
│   ├── analysis/       # deterministic analysis/data-flow unit tests
│   └── frontend/       # parser, expression, and local frontend contracts
├── integration/
│   ├── analysis/       # symbolic and typed semantic integration
│   ├── cli/            # command-line and serialized output contracts
│   ├── engine/         # end-to-end engine behavior and evidence
│   └── frontend/       # Clang-driven source-to-IR integration
├── contracts/
│   ├── analysis/       # loop, concurrency, control-effect and transfer contracts
│   └── semantic/       # abstract heap, alias, memory-path and lifetime contracts
└── unit/                # bounded source/analysis smoke tests alongside focused unit tests

src/test/resources/
├── cpp/                # source fixtures grouped by language feature/domain
└── rules/              # rule fixtures paired with source-level cases

tests/corpus/
├── internal-synthetic/ # internally authored regression cases; not real CVEs
└── real-world-candidates/ # advisory intake and provenance; not a detection benchmark

scripts/
├── smoke-*.sh          # bounded subsystem/CLI integration entry points
├── validate-*.py       # repository and corpus validators
├── update-manifests.py # explicit manifest inventory refresh
└── regression-suite.sh # ordered regression orchestration
```

## Ownership rules

- Unit tests validate one small behavior and should not require a native compiler or solver unless that dependency is the subject of the unit.
- Integration tests exercise boundaries between components and declare external prerequisites.
- Contract tests encode invariants and must name the domain or contract they protect.
- Smoke scripts orchestrate a bounded test scope. They do not replace JUnit tests or domain contracts.
- Fixtures are data, not executable assertions. Their expected outcomes and provenance belong in a corpus manifest or a paired test.
- Every managed directory has a `manifest.json` recording its immediate inventory and local ownership metadata.

## Adding or moving files

1. Choose the narrowest correct test layer and its matching package.
2. Follow the naming rules in `docs/project/ENGINEERING_STANDARDS.md`.
3. Add or update the fixture and expected-result contract.
4. Run `scripts/update-manifests.py` to refresh inventories while preserving ownership metadata.
5. Run `scripts/validate-manifests.py` and `scripts/validate-source-comments.py`.
6. Run the relevant test directly, then the regression suite appropriate to the change.

Never use a test count as a quality claim. Report exact coverage scope and distinguish unit, contract, integration, differential, property, regression, negative, and performance evidence.
