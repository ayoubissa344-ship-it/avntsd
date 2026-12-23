// x86-64 AVX-512 16-lane multi-buffer SHA-256 kernel. Compiled with -mavx512f -mavx512bw (+ -mavx2).
// Sixteen independent messages are hashed at once: lane i of every ZMM register belongs to message i.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include "internal.hpp"

#if defined(AVNTSD_HAVE_AVX512)
#include <immintrin.h>

namespace avntsd::detail {
namespace {

constexpr int kLanes = 16;

inline __m512i big_sigma0(__m512i x) {
    return _mm512_ternarylogic_epi32(_mm512_ror_epi32(x, 2), _mm512_ror_epi32(x, 13), _mm512_ror_epi32(x, 22), 0x96);
}
inline __m512i big_sigma1(__m512i x) {
    return _mm512_ternarylogic_epi32(_mm512_ror_epi32(x, 6), _mm512_ror_epi32(x, 11), _mm512_ror_epi32(x, 25), 0x96);
}
inline __m512i small_sigma0(__m512i x) {
    return _mm512_ternarylogic_epi32(_mm512_ror_epi32(x, 7), _mm512_ror_epi32(x, 18), _mm512_srli_epi32(x, 3), 0x96);
}
inline __m512i small_sigma1(__m512i x) {
    return _mm512_ternarylogic_epi32(_mm512_ror_epi32(x, 17), _mm512_ror_epi32(x, 19), _mm512_srli_epi32(x, 10), 0x96);
}

// In-place transpose of a 16x16 matrix of 32-bit words held in sixteen ZMM registers.
inline void transpose16x16(__m512i r[16]) {
    __m512i t[16], u[16];
    for (int i = 0; i < 16; i += 2) {
        t[i] = _mm512_unpacklo_epi32(r[i], r[i + 1]);
        t[i + 1] = _mm512_unpackhi_epi32(r[i], r[i + 1]);
    }
    for (int g = 0; g < 16; g += 4) {
        u[g] = _mm512_unpacklo_epi64(t[g], t[g + 2]);
        u[g + 1] = _mm512_unpackhi_epi64(t[g], t[g + 2]);
        u[g + 2] = _mm512_unpacklo_epi64(t[g + 1], t[g + 3]);
        u[g + 3] = _mm512_unpackhi_epi64(t[g + 1], t[g + 3]);
    }
    for (int c = 0; c < 4; ++c) {
        const __m512i a = _mm512_shuffle_i32x4(u[c], u[4 + c], 0x88);
        const __m512i b = _mm512_shuffle_i32x4(u[c], u[4 + c], 0xDD);
        const __m512i cc = _mm512_shuffle_i32x4(u[8 + c], u[12 + c], 0x88);
        const __m512i dd = _mm512_shuffle_i32x4(u[8 + c], u[12 + c], 0xDD);
        r[c] = _mm512_shuffle_i32x4(a, cc, 0x88);
        r[4 + c] = _mm512_shuffle_i32x4(b, dd, 0x88);
        r[8 + c] = _mm512_shuffle_i32x4(a, cc, 0xDD);
        r[12 + c] = _mm512_shuffle_i32x4(b, dd, 0xDD);
    }
}

}  // namespace

void mb_kernel_avx512(uint32_t *state_t, const uint8_t *const *ptrs, size_t nblocks, uint32_t mask) noexcept {
    const __m512i bswap = _mm512_broadcast_i32x4(_mm_setr_epi8(3, 2, 1, 0, 7, 6, 5, 4, 11, 10, 9, 8, 15, 14, 13, 12));
    const __mmask16 active = static_cast<__mmask16>(mask);

    __m512i st[8];
    for (int i = 0; i < 8; ++i) st[i] = _mm512_loadu_si512(state_t + i * kLanes);

    for (size_t blk = 0; blk < nblocks; ++blk) {
        __m512i w[16];
        for (int l = 0; l < kLanes; ++l) w[l] = _mm512_loadu_si512(ptrs[l] + 64 * blk);
        transpose16x16(w);
        for (int i = 0; i < 16; ++i) w[i] = _mm512_shuffle_epi8(w[i], bswap);

        __m512i a = st[0], b = st[1], c = st[2], d = st[3], e = st[4], f = st[5], g = st[6], h = st[7];
#pragma GCC unroll 64
        for (int t = 0; t < 64; ++t) {
            if (t >= 16) {
                w[t & 15] = _mm512_add_epi32(_mm512_add_epi32(w[t & 15], small_sigma0(w[(t + 1) & 15])),
                                             _mm512_add_epi32(w[(t + 9) & 15], small_sigma1(w[(t + 14) & 15])));
            }
            const __m512i k = _mm512_set1_epi32(int(kRoundConstants[t]));
            const __m512i chv = _mm512_ternarylogic_epi32(e, f, g, 0xCA);   // e ? f : g
            const __m512i t1 = _mm512_add_epi32(_mm512_add_epi32(h, big_sigma1(e)),
                                                _mm512_add_epi32(_mm512_add_epi32(chv, k), w[t & 15]));
            const __m512i t2 = _mm512_add_epi32(big_sigma0(a), _mm512_ternarylogic_epi32(a, b, c, 0xE8));
            h = g; g = f; f = e; e = _mm512_add_epi32(d, t1);
            d = c; c = b; b = a; a = _mm512_add_epi32(t1, t2);
        }
        st[0] = _mm512_mask_add_epi32(st[0], active, st[0], a);
        st[1] = _mm512_mask_add_epi32(st[1], active, st[1], b);
        st[2] = _mm512_mask_add_epi32(st[2], active, st[2], c);
        st[3] = _mm512_mask_add_epi32(st[3], active, st[3], d);
        st[4] = _mm512_mask_add_epi32(st[4], active, st[4], e);
        st[5] = _mm512_mask_add_epi32(st[5], active, st[5], f);
        st[6] = _mm512_mask_add_epi32(st[6], active, st[6], g);
        st[7] = _mm512_mask_add_epi32(st[7], active, st[7], h);
    }
    for (int i = 0; i < 8; ++i) _mm512_storeu_si512(state_t + i * kLanes, st[i]);
    _mm256_zeroupper();
}

}  // namespace avntsd::detail
#endif
