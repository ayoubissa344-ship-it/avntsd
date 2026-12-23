// x86-64 AVX2 8-lane multi-buffer SHA-256 kernel. Compiled with -mavx2.
// Eight independent messages are hashed at once: lane i of every YMM register belongs to message i.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include "internal.hpp"

#if defined(AVNTSD_HAVE_AVX2)
#include <immintrin.h>

namespace avntsd::detail {
namespace {

constexpr int kLanes = 8;

inline __m256i rotr(__m256i x, int n) {
    return _mm256_or_si256(_mm256_srli_epi32(x, n), _mm256_slli_epi32(x, 32 - n));
}
inline __m256i big_sigma0(__m256i x) { return _mm256_xor_si256(_mm256_xor_si256(rotr(x, 2), rotr(x, 13)), rotr(x, 22)); }
inline __m256i big_sigma1(__m256i x) { return _mm256_xor_si256(_mm256_xor_si256(rotr(x, 6), rotr(x, 11)), rotr(x, 25)); }
inline __m256i small_sigma0(__m256i x) {
    return _mm256_xor_si256(_mm256_xor_si256(rotr(x, 7), rotr(x, 18)), _mm256_srli_epi32(x, 3));
}
inline __m256i small_sigma1(__m256i x) {
    return _mm256_xor_si256(_mm256_xor_si256(rotr(x, 17), rotr(x, 19)), _mm256_srli_epi32(x, 10));
}
inline __m256i ch(__m256i e, __m256i f, __m256i g) {
    return _mm256_xor_si256(_mm256_and_si256(e, f), _mm256_andnot_si256(e, g));
}
inline __m256i maj(__m256i a, __m256i b, __m256i c) {
    return _mm256_xor_si256(_mm256_xor_si256(_mm256_and_si256(a, b), _mm256_and_si256(a, c)), _mm256_and_si256(b, c));
}

// In-place transpose of an 8x8 matrix of 32-bit words held in eight YMM registers.
inline void transpose8x8(__m256i r[8]) {
    const __m256i t0 = _mm256_unpacklo_epi32(r[0], r[1]), t1 = _mm256_unpackhi_epi32(r[0], r[1]);
    const __m256i t2 = _mm256_unpacklo_epi32(r[2], r[3]), t3 = _mm256_unpackhi_epi32(r[2], r[3]);
    const __m256i t4 = _mm256_unpacklo_epi32(r[4], r[5]), t5 = _mm256_unpackhi_epi32(r[4], r[5]);
    const __m256i t6 = _mm256_unpacklo_epi32(r[6], r[7]), t7 = _mm256_unpackhi_epi32(r[6], r[7]);
    const __m256i u0 = _mm256_unpacklo_epi64(t0, t2), u1 = _mm256_unpackhi_epi64(t0, t2);
    const __m256i u2 = _mm256_unpacklo_epi64(t1, t3), u3 = _mm256_unpackhi_epi64(t1, t3);
    const __m256i u4 = _mm256_unpacklo_epi64(t4, t6), u5 = _mm256_unpackhi_epi64(t4, t6);
    const __m256i u6 = _mm256_unpacklo_epi64(t5, t7), u7 = _mm256_unpackhi_epi64(t5, t7);
    r[0] = _mm256_permute2x128_si256(u0, u4, 0x20);
    r[1] = _mm256_permute2x128_si256(u1, u5, 0x20);
    r[2] = _mm256_permute2x128_si256(u2, u6, 0x20);
    r[3] = _mm256_permute2x128_si256(u3, u7, 0x20);
    r[4] = _mm256_permute2x128_si256(u0, u4, 0x31);
    r[5] = _mm256_permute2x128_si256(u1, u5, 0x31);
    r[6] = _mm256_permute2x128_si256(u2, u6, 0x31);
    r[7] = _mm256_permute2x128_si256(u3, u7, 0x31);
}

}  // namespace

void mb_kernel_avx2(uint32_t *state_t, const uint8_t *const *ptrs, size_t nblocks, uint32_t mask) noexcept {
    const __m256i bswap = _mm256_setr_epi8(3, 2, 1, 0, 7, 6, 5, 4, 11, 10, 9, 8, 15, 14, 13, 12,
                                           3, 2, 1, 0, 7, 6, 5, 4, 11, 10, 9, 8, 15, 14, 13, 12);
    const __m256i lane_bits = _mm256_setr_epi32(1, 2, 4, 8, 16, 32, 64, 128);
    const __m256i active = _mm256_cmpeq_epi32(_mm256_and_si256(_mm256_set1_epi32(int(mask)), lane_bits), lane_bits);

    __m256i st[8];
    for (int i = 0; i < 8; ++i) st[i] = _mm256_loadu_si256(reinterpret_cast<const __m256i *>(state_t + i * kLanes));

    for (size_t blk = 0; blk < nblocks; ++blk) {
        __m256i w[16];
        {
            __m256i lo[8], hi[8];
            for (int l = 0; l < kLanes; ++l) {
                const uint8_t *p = ptrs[l] + 64 * blk;
                lo[l] = _mm256_loadu_si256(reinterpret_cast<const __m256i *>(p));
                hi[l] = _mm256_loadu_si256(reinterpret_cast<const __m256i *>(p + 32));
            }
            transpose8x8(lo);
            transpose8x8(hi);
            for (int i = 0; i < 8; ++i) {
                w[i] = _mm256_shuffle_epi8(lo[i], bswap);
                w[8 + i] = _mm256_shuffle_epi8(hi[i], bswap);
            }
        }
        __m256i a = st[0], b = st[1], c = st[2], d = st[3], e = st[4], f = st[5], g = st[6], h = st[7];
#pragma GCC unroll 64
        for (int t = 0; t < 64; ++t) {
            if (t >= 16) {
                const __m256i s0 = small_sigma0(w[(t + 1) & 15]);
                const __m256i s1 = small_sigma1(w[(t + 14) & 15]);
                w[t & 15] = _mm256_add_epi32(_mm256_add_epi32(w[t & 15], s0),
                                             _mm256_add_epi32(w[(t + 9) & 15], s1));
            }
            const __m256i k = _mm256_set1_epi32(int(kRoundConstants[t]));
            const __m256i t1 = _mm256_add_epi32(_mm256_add_epi32(h, big_sigma1(e)),
                                                _mm256_add_epi32(_mm256_add_epi32(ch(e, f, g), k), w[t & 15]));
            const __m256i t2 = _mm256_add_epi32(big_sigma0(a), maj(a, b, c));
            h = g; g = f; f = e; e = _mm256_add_epi32(d, t1);
            d = c; c = b; b = a; a = _mm256_add_epi32(t1, t2);
        }
        st[0] = _mm256_blendv_epi8(st[0], _mm256_add_epi32(st[0], a), active);
        st[1] = _mm256_blendv_epi8(st[1], _mm256_add_epi32(st[1], b), active);
        st[2] = _mm256_blendv_epi8(st[2], _mm256_add_epi32(st[2], c), active);
        st[3] = _mm256_blendv_epi8(st[3], _mm256_add_epi32(st[3], d), active);
        st[4] = _mm256_blendv_epi8(st[4], _mm256_add_epi32(st[4], e), active);
        st[5] = _mm256_blendv_epi8(st[5], _mm256_add_epi32(st[5], f), active);
        st[6] = _mm256_blendv_epi8(st[6], _mm256_add_epi32(st[6], g), active);
        st[7] = _mm256_blendv_epi8(st[7], _mm256_add_epi32(st[7], h), active);
    }
    for (int i = 0; i < 8; ++i) _mm256_storeu_si256(reinterpret_cast<__m256i *>(state_t + i * kLanes), st[i]);
    _mm256_zeroupper();
}

}  // namespace avntsd::detail
#endif
