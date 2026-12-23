// AArch64 SHA-256 compression using the ARMv8 Cryptography Extension. Compiled with -march=armv8-a+crypto.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include "internal.hpp"

#if defined(AVNTSD_HAVE_ARM_SHA2)
#include <arm_neon.h>

namespace avntsd::detail {

void compress_arm_sha2(uint32_t state[8], const uint8_t *data, size_t nblocks) noexcept {
    uint32x4_t state0 = vld1q_u32(&state[0]);  // A B C D
    uint32x4_t state1 = vld1q_u32(&state[4]);  // E F G H
    while (nblocks--) {
        const uint32x4_t abcd_save = state0, efgh_save = state1;
        uint32x4_t w[4];
        for (int i = 0; i < 4; ++i) w[i] = vreinterpretq_u32_u8(vrev32q_u8(vld1q_u8(data + 16 * i)));
#pragma GCC unroll 16
        for (int i = 0; i < 16; ++i) {
            if (i >= 4)
                w[i & 3] = vsha256su1q_u32(vsha256su0q_u32(w[i & 3], w[(i + 1) & 3]), w[(i + 2) & 3], w[(i + 3) & 3]);
            const uint32x4_t wk = vaddq_u32(w[i & 3], vld1q_u32(&kRoundConstants[4 * i]));
            const uint32x4_t previous_abcd = state0;
            state0 = vsha256hq_u32(state0, state1, wk);
            state1 = vsha256h2q_u32(state1, previous_abcd, wk);
        }
        state0 = vaddq_u32(state0, abcd_save);
        state1 = vaddq_u32(state1, efgh_save);
        data += 64;
    }
    vst1q_u32(&state[0], state0);
    vst1q_u32(&state[4], state1);
}

}  // namespace avntsd::detail
#endif
