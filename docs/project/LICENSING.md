# Licensing

## Purpose

This document states the license under which avntSD is distributed and what that license does and does not cover.

## Scope

It covers the repository contents: Java sources, the native hashing library, scripts, documentation, tests, fixtures and examples. It excludes external executables and libraries that avntSD invokes or builds against.

## License

avntSD is licensed under the **MIT License**. The operative text is the root-level [`LICENSE`](../../LICENSE) file. Each native source file carries an `SPDX-License-Identifier: MIT` header.

## Third-party components

Clang/LLVM, Z3, a JDK, Python and JUnit are external prerequisites or test-only dependencies; none is vendored. Their licenses do not become the avntSD license. No third-party source code is copied into the repository: the SHA-256 implementations in `native/` are written from FIPS 180-4 and the published instruction-set references. See [Third-party notices](THIRD_PARTY_NOTICES.md) and the CycloneDX inventory `avntsd.cdx.json`.

## Decision record

| Field | Value |
|---|---|
| Decision | License the project under the standard MIT License |
| Decided by | The project owner (Ayoub Issa) |
| Operative text | [`LICENSE`](../../LICENSE), the unmodified standard MIT text |
| Copyright line | `Copyright (c) 2026 Ayoub Issa` |

### Release constraints

1. The `LICENSE` file MUST remain the unmodified standard MIT text; a change requires a new decision recorded here.
2. Source copied from external repositories MUST NOT be added without separate provenance and license review, because it could be incompatible with MIT.
3. New native source files SHOULD carry `SPDX-License-Identifier: MIT`.
4. Any change of license or copyright holder MUST be recorded here and in the release notes.

## Limitations

This document is not legal advice. The copyright holder named in `LICENSE` is the owner's stated name; change it there if a different legal name or organization applies.

## References

- [License status](../../LICENSE_STATUS.md)
- [Third-party notices](THIRD_PARTY_NOTICES.md)
