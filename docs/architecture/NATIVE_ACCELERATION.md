# Native acceleration

## Purpose

Specifies the optional native SHA-256 library, its routing policy, its loading and trust rules, and the policy that governs any further native or Assembly code.

## Scope

Covers `native/`, the Java loader `com.avntsd.util.NativeSha256`, and the routing in `com.avntsd.util.Hashing`. Analysis semantics are unaffected by this component. Build and ABI details are in [`native/README.md`](../../native/README.md).

## Definitions

- **Native provider:** a JDK cryptographic or runtime implementation that may use platform-specific instructions behind a stable Java API.
- **Hand-written Assembly:** architecture-specific `.S`/`.s` code maintained by this repository and invoked through a native boundary.
- **Measured hot path:** code shown by a repeatable profiler and a representative benchmark to consume material run time or allocation.

## Specification

### Architecture

```text
Hashing.digest / sha256Batch / sha256File
        |                          |
        | JDK MessageDigest        | NativeSha256 (JNI, optional)
        | (default, single message)| batch of large messages
        v                          v
  HotSpot SHA intrinsics     libavntsd_native (C ABI)
                             portable | SHA-NI | AVX2 x8 | AVX-512 x16 | ARMv8 SHA2
```

The library exposes one-shot, streaming and batch SHA-256 through a stable C ABI (`avntsd_*`). Backend selection uses CPUID and `xgetbv` on x86 and `HWCAP`, `sysctl` or the Windows API on ARM. A backend that fails its known-answer self-test is disabled. `AVNTSD_NATIVE_BACKEND` and `avntsd_set_backend()` override the selection.

### Routing policy

1. **Single message:** the JDK implementation, because HotSpot already uses hardware SHA instructions where present. The native single-stream path is available only with `-Davntsd.native.single=true`.
2. **Batch:** native when the average message size is at least 4 KiB and the native batch width is at least 16 lanes, or when the JDK has no hardware SHA and AVX2 lanes are available. Otherwise the JDK loop is used.
3. **Any failure** (library missing, refused, ABI mismatch, failed self-test) falls back to the JDK without changing results.

### Loading and trust

The library is loaded only from an explicit absolute path (`-Davntsd.native.lib` or `AVNTSD_NATIVE_LIB`; `bin/avntsd` supplies the build output path automatically). The loader refuses relative paths, missing files, and files or directories writable by group or others, checks the ABI major version, and runs a Java-side known-answer test. `-Davntsd.native=off` disables the library. `AVNTSD_NATIVE_DEBUG=1` prints why it was disabled.

### Build hardening

Translation units built with ISA flags contain only kernels and internal-linkage helpers, so no vector instruction can leak into code that runs on older CPUs. The library is built with hidden symbol visibility and a version script, without exceptions or RTTI, with a stack protector, `_FORTIFY_SOURCE`, full RELRO and a non-executable stack, and it checks message lengths against the 2^61-1 bound.

### Policy for further native code

Hand-written Assembly MAY be introduced only when all of the following hold:

1. A representative profiler identifies a stable hot path that remains material after ordinary Java and JDK optimization.
2. A reproducible benchmark shows a meaningful end-to-end improvement, not only a microbenchmark improvement.
3. The native implementation has a portable fallback and explicit architecture and feature dispatch.
4. Output equivalence, bounds checking, failure handling and concurrency behavior are covered by regression tests.
5. Packaging, ABI, licensing and supply-chain implications are documented.

A native boundary, data copying, CPU feature dispatch and distribution of several binaries can cost more than the operation being accelerated. SHA-256 remains the cache identity primitive; a faster non-cryptographic checksum MUST NOT replace it.

## Limitations

- The library accelerates hashing only. The dominant cost of analysis is Clang AST generation and JSON parsing, not hashing, so the library is not an end-to-end optimization.
- Benefit depends on the CPU: AVX-512 support, clock behavior under AVX-512 load, and the JDK's own intrinsics.
- The ARMv8 backend and the Windows and macOS builds are provided as source and require validation on their target platforms before use.

## Validation

- `scripts/smoke-native-hashing.sh`: native known-answer tests, comparison against Python `hashlib`, Java with and without the library, and loader refusal cases.
- `scripts/smoke-hashing.sh`: SHA-256 vectors and String/byte-array equivalence in the Java path.
- `scripts/run-all-checks.sh`: adds AddressSanitizer, UndefinedBehaviorSanitizer and Valgrind stages when the toolchain provides them.
- `native/bench`: reproducible throughput benchmark. Performance claims require a benchmark on representative workloads and are not made in this document.

## References

- [`native/README.md`](../../native/README.md)
- [AST cache](AST_CACHE.md)
- [Engineering standards](../project/ENGINEERING_STANDARDS.md)
