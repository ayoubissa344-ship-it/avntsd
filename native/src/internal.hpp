// avntSD native hashing library - internal declarations.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
//
// ISA rule: translation units that are compiled with -mavx2 / -mavx512* / -msha contain ONLY
// kernel entry points declared here plus internal-linkage helpers. They must not instantiate
// STL templates or inline functions that other translation units also use, otherwise the linker
// could keep an ISA-specific copy and execute it on a CPU that lacks the feature.
#ifndef AVNTSD_INTERNAL_HPP
#define AVNTSD_INTERNAL_HPP

#include <cstddef>
#include <cstdint>

#if defined(__x86_64__) || defined(_M_X64)
#  define AVNTSD_ARCH_X86_64 1
#else
#  define AVNTSD_ARCH_X86_64 0
#endif
#if defined(__aarch64__) || defined(_M_ARM64)
#  define AVNTSD_ARCH_ARM64 1
#else
#  define AVNTSD_ARCH_ARM64 0
#endif

namespace avntsd::detail {

extern const uint32_t kRoundConstants[64];
extern const uint32_t kInitialState[8];

// Compresses `nblocks` consecutive 64-byte blocks into `state` (single message stream).
using CompressFn = void (*)(uint32_t state[8], const uint8_t *data, size_t nblocks) noexcept;

// Multi-buffer kernel. `state_t` is transposed: state_t[word * lanes + lane]. `ptrs[lane]` points at
// `nblocks` consecutive blocks of that lane; every lane advances 64 bytes per block. Lanes whose bit in
// `active_mask` is clear keep their state unchanged (their pointer is still read, so it must be valid).
using MbKernelFn = void (*)(uint32_t *state_t, const uint8_t *const *ptrs, size_t nblocks,
                            uint32_t active_mask) noexcept;

void compress_portable(uint32_t state[8], const uint8_t *data, size_t nblocks) noexcept;

#if defined(AVNTSD_HAVE_SHANI)
void compress_shani(uint32_t state[8], const uint8_t *data, size_t nblocks) noexcept;
#endif
#if defined(AVNTSD_HAVE_AVX2)
void mb_kernel_avx2(uint32_t *state_t, const uint8_t *const *ptrs, size_t nblocks, uint32_t mask) noexcept;
#endif
#if defined(AVNTSD_HAVE_AVX512)
void mb_kernel_avx512(uint32_t *state_t, const uint8_t *const *ptrs, size_t nblocks, uint32_t mask) noexcept;
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
void compress_arm_sha2(uint32_t state[8], const uint8_t *data, size_t nblocks) noexcept;
#endif

struct CpuFeatures {
    bool ssse3 = false, sse41 = false, avx2 = false, avx512 = false, sha_ni = false, arm_sha2 = false;
};
CpuFeatures detect_cpu() noexcept;

// A single-stream compressor plus an optional multi-buffer kernel.
struct Backend {
    const char *name;
    CompressFn compress;
    MbKernelFn mb;     // nullptr when absent
    uint32_t lanes;    // 1 when `mb` is nullptr
    bool hardware;     // compress uses dedicated SHA-256 instructions
};

// Hashes `count` messages with `mb` using `lanes` parallel lanes; falls back to `single` for
// messages that would waste lanes. Arguments must already be validated.
void sha256_batch_mb(const Backend &single, const MbKernelFn mb, uint32_t lanes, const void *const *msgs,
                     const size_t *lens, size_t count, uint8_t *out) noexcept;

// Single-message helpers shared by the C ABI and the batch scheduler.
void sha256_oneshot(CompressFn compress, const uint8_t *data, size_t len, uint8_t out[32]) noexcept;
void store_digest_be(const uint32_t state[8], uint8_t out[32]) noexcept;

}  // namespace avntsd::detail

#endif
