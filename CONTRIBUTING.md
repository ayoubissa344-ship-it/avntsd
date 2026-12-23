# Contributing to avntSD

Thank you for helping improve avntSD. This guide explains how to build, test and submit changes.

## Principles

avntSD reports `VERIFIED` only for properties it has actually proven under stated assumptions. Contributions MUST preserve that rule: unsupported constructs, solver failures and incomplete exploration stay visible and never become clean results. Claims in code, documentation and pull requests need evidence; negative or null measurements are recorded rather than omitted.

## Development setup

- JDK 21+, Python 3, Clang (for source analysis tests), Z3 (for verification tests).
- A C++17 compiler (GCC or Clang) for the optional native library.
- Maven is optional; `scripts/build.sh` builds with `javac` alone.

```sh
scripts/build.sh                 # Java build into build/classes
scripts/build-native.sh          # optional native library and its tests
python3 scripts/run-regression.py
```

## Required checks before a pull request

```sh
python3 scripts/update-manifests.py       # after adding, removing or renaming files
python3 scripts/validate-manifests.py
python3 scripts/validate-documentation.py
python3 scripts/validate-source-comments.py
python3 scripts/run-regression.py
```

`scripts/run-all-checks.sh` runs all of the above plus the native sanitizer stages in one command.

Checks that need Z3 fail closed to `INCONCLUSIVE` when it is missing; say so in the pull request if you could not run them.

## Conventions

- Every managed directory has a `manifest.json`; keep it accurate.
- Documents follow [`docs/project/DOCUMENTATION_STANDARD.md`](docs/project/DOCUMENTATION_STANDARD.md) (one H1, `Purpose` and `Scope`, LF line endings).
- Native code follows the ISA rule in [`native/README.md`](native/README.md): files compiled with ISA flags contain only kernels and internal-linkage helpers, and no STL.
- Performance changes MUST include a before/after measurement on a stated machine and a differential test showing identical output.
- Security-relevant changes need a regression test (see `scripts/smoke-security-hardening.sh`).
- Do not add dependencies without a documented reason and a licence check ([`docs/project/THIRD_PARTY_NOTICES.md`](docs/project/THIRD_PARTY_NOTICES.md)).

## Pull requests

Keep changes focused, describe the motivation and the evidence, update [`CHANGELOG.md`](CHANGELOG.md), and fill in the pull-request template. By contributing you agree that your contribution is licensed under the [MIT License](LICENSE).
