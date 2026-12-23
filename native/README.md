# avntSD native library

## Purpose

`libavntsd_native` is an optional C++17 library with a stable C ABI that provides SHA-256 with several CPU-specific backends. The Java tool works without it and produces identical results with or without it.

## Scope

The library implements SHA-256 only (one-shot, streaming, hex encoding and multi-message batches). It is not a general cryptographic library, performs no keyed operations and holds no secrets. Routing decisions made by the Java side are described in [`docs/architecture/NATIVE_ACCELERATION.md`](../docs/architecture/NATIVE_ACCELERATION.md).

## Backends

| Backend | Technique | Selected when |
|---|---|---|
| `portable` | Plain C++17 | Always available; reference implementation |
| `x86-sha-ni` | SHA extensions, single stream | CPU reports SHA-NI and the kernel matches the reference |
| `x86-avx2` | 8-lane multi-buffer | CPU and OS support AVX2 |
| `x86-avx512` | 16-lane multi-buffer | CPU and OS support AVX-512 F and BW (and ZMM state) |
| `arm-sha2` | ARMv8 SHA2 instructions | Reported by `HWCAP`, `sysctl` or the Windows feature API |

Each backend is verified against known-answer vectors the first time it is used; a backend that fails is disabled and the next one is selected. `AVNTSD_NATIVE_BACKEND=<portable|sha-ni|avx2|avx512|arm-sha2>` or `avntsd_set_backend()` forces a backend for testing and benchmarking.

## Build

```sh
scripts/build-native.sh [output-dir]         # shell build, no CMake needed; default build/native
cmake -S native -B build/cmake && cmake --build build/cmake && ctest --test-dir build/cmake
```

Both builds probe the compiler for each instruction set and compile only what it supports; the resulting library selects among the compiled backends at run time. Set `AVNTSD_NATIVE_NO_JNI=1` (or `-DAVNTSD_BUILD_JNI=OFF`) to build without the JNI entry points.

## Use from C

```c
#include <avntsd/hash.h>

uint8_t digest[32];
avntsd_sha256(data, length, digest);
printf("backend: %s, ABI %s\n", avntsd_backend_name(), avntsd_version_string());
```

The ABI is versioned (`avntsd_abi_version`); a major-version change signals an incompatible change. All functions return a status code instead of throwing, and the library is built with `-fno-exceptions -fno-rtti`.

## Design rules

- **ISA rule.** Translation units compiled with ISA-specific flags contain only kernels and internal-linkage helpers, with no standard-library templates, so no instruction-set-specific code can leak into a function that runs on an older CPU.
- **Hidden visibility.** A linker version script exports only `avntsd_*` and the JNI entry points.
- **Batch scheduling.** One work array per batch call is allocated; messages are sorted by length and equal-length groups are processed in lanes; tails and unbalanced groups fall back to a single-stream backend. Hashing itself does not allocate.
- **Hardening.** Stack protector, `_FORTIFY_SOURCE`, full RELRO, non-executable stack, and overflow checks on message lengths.

## Validation

`test_sha256` (known-answer, boundary lengths, streaming, batch against single-stream) and `tests/test_against_hashlib.py` (ctypes comparison with Python `hashlib`) are run by `scripts/smoke-native-hashing.sh`.

## Limitations

The ARMv8 backend has been compiled but never executed in this project's validation. AVX2 and AVX-512 paths were tested on one x86-64 machine with SHA-NI and AVX-512.
