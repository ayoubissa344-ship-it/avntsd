/*
 * avntSD native hashing library - public C ABI.
 *
 * Copyright (c) 2026 Ayoub Issa
 * SPDX-License-Identifier: MIT
 *
 * The ABI is plain C: no exceptions cross the boundary, no function allocates
 * memory that the caller must free, and every function is thread-safe unless
 * stated otherwise. All digests are bit-for-bit identical on every backend;
 * backends differ only in speed.
 */
#ifndef AVNTSD_HASH_H
#define AVNTSD_HASH_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32) || defined(__CYGWIN__)
#  if defined(AVNTSD_BUILDING_SHARED)
#    define AVNTSD_API __declspec(dllexport)
#  elif defined(AVNTSD_USING_SHARED)
#    define AVNTSD_API __declspec(dllimport)
#  else
#    define AVNTSD_API
#  endif
#elif defined(__GNUC__) || defined(__clang__)
#  define AVNTSD_API __attribute__((visibility("default")))
#else
#  define AVNTSD_API
#endif

/* Semantic version of the C ABI. MAJOR changes on any incompatible change. */
#define AVNTSD_HASH_ABI_MAJOR 1
#define AVNTSD_HASH_ABI_MINOR 0
#define AVNTSD_HASH_ABI_PATCH 0
#define AVNTSD_HASH_ABI_VERSION \
    ((AVNTSD_HASH_ABI_MAJOR << 16) | (AVNTSD_HASH_ABI_MINOR << 8) | AVNTSD_HASH_ABI_PATCH)

#define AVNTSD_SHA256_DIGEST_SIZE 32u
#define AVNTSD_SHA256_BLOCK_SIZE 64u
#define AVNTSD_SHA256_HEX_SIZE 65u /* 64 hexadecimal characters + NUL */

/* Status codes. Zero is success; every failure is negative. */
typedef enum avntsd_status {
    AVNTSD_OK = 0,
    AVNTSD_ERR_INVALID_ARGUMENT = -1, /* NULL pointer with non-zero length, bad name, ... */
    AVNTSD_ERR_OVERFLOW = -2,         /* total message length would exceed 2^61 - 1 bytes */
    AVNTSD_ERR_INTERNAL = -3,         /* backend self-test failure; should be unreachable */
    AVNTSD_ERR_UNSUPPORTED = -4       /* requested backend is not available on this CPU */
} avntsd_status;

/* Streaming context. Opaque; initialise with avntsd_sha256_init(). */
typedef struct avntsd_sha256_ctx {
    uint64_t opaque[16];
} avntsd_sha256_ctx;

/* Backend capability flags returned by avntsd_backend_flags(). */
#define AVNTSD_FLAG_HARDWARE_SHA256 0x1u /* single-stream path uses SHA-NI / ARMv8 SHA2 */
#define AVNTSD_FLAG_MULTI_BUFFER 0x2u    /* batch path hashes several messages per SIMD register */

/* Version of the C ABI as AVNTSD_HASH_ABI_VERSION; use to detect header/library skew. */
AVNTSD_API uint32_t avntsd_abi_version(void);

/* Human-readable library version, e.g. "1.0.0". Static storage. */
AVNTSD_API const char *avntsd_version_string(void);

/* Name of the active backend: "portable", "x86-sha-ni", "x86-avx2", "x86-avx512", "arm-sha2".
 * Static storage. The name describes the single-stream path; see avntsd_batch_lanes(). */
AVNTSD_API const char *avntsd_backend_name(void);

/* Bitwise OR of AVNTSD_FLAG_* for the active configuration. */
AVNTSD_API uint32_t avntsd_backend_flags(void);

/* Number of messages the batch path hashes in parallel (1 when there is no multi-buffer kernel). */
AVNTSD_API uint32_t avntsd_batch_lanes(void);

/* Select a backend by name for diagnostics and benchmarks. Accepted names: "auto", "portable",
 * "sha-ni", "avx2", "avx512", "arm-sha2". Returns AVNTSD_ERR_UNSUPPORTED if the CPU lacks the
 * feature. The environment variable AVNTSD_NATIVE_BACKEND applies the same selection at start-up.
 * Safe to call concurrently with hashing; in-flight calls finish with the backend they started with. */
AVNTSD_API int avntsd_set_backend(const char *name);

/* Known-answer self-test of every backend usable on this CPU against the portable reference.
 * Returns AVNTSD_OK, or AVNTSD_ERR_INTERNAL naming nothing (the failing backend is disabled). */
AVNTSD_API int avntsd_selftest(void);

/* One-shot SHA-256. `data` may be NULL only when `len` is 0. Writes 32 bytes to `out`. */
AVNTSD_API int avntsd_sha256(const void *data, size_t len, uint8_t out[AVNTSD_SHA256_DIGEST_SIZE]);

/* One-shot SHA-256 with lowercase hexadecimal output (64 characters + NUL). */
AVNTSD_API int avntsd_sha256_hex(const void *data, size_t len, char out[AVNTSD_SHA256_HEX_SIZE]);

AVNTSD_API int avntsd_sha256_init(avntsd_sha256_ctx *ctx);
AVNTSD_API int avntsd_sha256_update(avntsd_sha256_ctx *ctx, const void *data, size_t len);
/* Finishes the hash, writes 32 bytes and wipes `ctx`. */
AVNTSD_API int avntsd_sha256_final(avntsd_sha256_ctx *ctx, uint8_t out[AVNTSD_SHA256_DIGEST_SIZE]);

/* Hashes `count` independent messages. `msgs[i]` / `lens[i]` describe message i; digest i is written
 * to out + 32*i. Arguments are validated before any work is done, so an error leaves `out` untouched.
 * Equivalent to `count` calls of avntsd_sha256(), but uses SIMD lanes when profitable. */
AVNTSD_API int avntsd_sha256_batch(const void *const *msgs, const size_t *lens, size_t count, uint8_t *out);

/* Lowercase hexadecimal encoding of `len` bytes; writes 2*len characters plus NUL. */
AVNTSD_API int avntsd_hex_encode(const uint8_t *in, size_t len, char *out);

#ifdef __cplusplus
} /* extern "C" */
#endif
#endif /* AVNTSD_HASH_H */
