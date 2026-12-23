# Third-party notices

## Purpose

Lists the external tools and libraries that avntSD builds with or invokes.

## Scope

Covers build, test and runtime integrations. No third-party source is vendored.

This document records known build/test/runtime integrations. It is not a
substitute for the authoritative license texts distributed by each upstream
project. Recheck versions and notices whenever dependencies are added or
updated.

| Component | Role in avntSD | Distribution status | License handling |
|---|---|---|---|
| Java 21+ | Runtime and compiler platform | External prerequisite; not vendored | Follow the selected JDK distribution's terms |
| Clang / LLVM | Optional C/C++ frontend executable | External tool; not vendored | Follow the installed LLVM/Clang distribution's license and notices |
| Z3 | External SMT-LIB2 solver executable | External tool; not vendored | Follow the installed Z3 distribution's license and notices |
| JUnit Jupiter 5.10.2 | Maven test dependency only | Not part of the runtime source distribution | Upstream JUnit license and Maven dependency metadata apply |
| C++17 compiler, CMake (optional) | Builds the optional native hashing library | External build tools; not vendored | Follow the installed toolchain's terms |
| OpenSSL via Python `hashlib` (optional) | Independent oracle in `native/tests/test_against_hashlib.py` | External; used only when running tests | Follow the Python/OpenSSL distribution's terms |

avntSD itself is MIT-licensed (see [Licensing](LICENSING.md)). The native library contains no third-party source code. The project source distribution does not grant rights to third-party tools,
models, datasets, or compiler artifacts. The generated `avntsd.cdx.json` is the
machine-readable component inventory for the packaged project; it should be
regenerated and reviewed when dependencies change.
