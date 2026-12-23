// Multi-buffer scheduler: groups independent messages into SIMD lanes.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
//
// Strategy
//   * Messages are sorted by length (descending) so lanes in one group finish at about the same time.
//   * A message that would keep most lanes idle (much longer than the rest of its group) is hashed on the
//     single-stream path instead.
//   * Each lane hashes its full 64-byte blocks directly from caller memory and its 1-2 padding blocks from
//     a private tail buffer, so no byte outside the message is ever read.
#include <algorithm>
#include <cstdlib>
#include <cstring>

#include "internal.hpp"

namespace avntsd::detail {

void store_digest_be(const uint32_t state[8], uint8_t out[32]) noexcept {
    for (int i = 0; i < 8; ++i) {
        out[4 * i + 0] = uint8_t(state[i] >> 24);
        out[4 * i + 1] = uint8_t(state[i] >> 16);
        out[4 * i + 2] = uint8_t(state[i] >> 8);
        out[4 * i + 3] = uint8_t(state[i]);
    }
}

// Writes the final padding for a message of `len` bytes whose last `len % 64` bytes start at `tail_src`.
// Returns the number of padding blocks (1 or 2).
static size_t build_tail(const uint8_t *tail_src, size_t len, uint8_t tail[128]) noexcept {
    const size_t rem = len % 64;
    const size_t blocks = rem < 56 ? 1 : 2;
    std::memset(tail, 0, blocks * 64);
    if (rem) std::memcpy(tail, tail_src, rem);
    tail[rem] = 0x80;
    const uint64_t bits = uint64_t(len) << 3;  // len < 2^61 is enforced by the C ABI
    for (int i = 0; i < 8; ++i) tail[blocks * 64 - 1 - i] = uint8_t(bits >> (8 * i));
    return blocks;
}

void sha256_oneshot(CompressFn compress, const uint8_t *data, size_t len, uint8_t out[32]) noexcept {
    uint32_t state[8];
    std::memcpy(state, kInitialState, sizeof state);
    const size_t full = len / 64;
    if (full) compress(state, data, full);
    alignas(16) uint8_t tail[128];
    const size_t blocks = build_tail(data + full * 64, len, tail);
    compress(state, tail, blocks);
    store_digest_be(state, out);
}

namespace {

constexpr uint32_t kMaxLanes = 16;
alignas(64) const uint8_t kZeroBlock[64] = {0};

struct Item {
    size_t index;
    size_t len;
};

size_t total_blocks(size_t len) noexcept { return len / 64 + (len % 64 < 56 ? 1 : 2); }

// Hashes items[0..count) (count <= lanes) in one multi-buffer pass.
void run_group(MbKernelFn mb, uint32_t lanes, const Item *items, size_t count, const void *const *msgs,
               uint8_t *out) noexcept {
    alignas(64) uint32_t state_t[8 * kMaxLanes];
    for (uint32_t w = 0; w < 8; ++w)
        for (uint32_t l = 0; l < lanes; ++l) state_t[w * lanes + l] = kInitialState[w];

    alignas(64) uint8_t tails[kMaxLanes][128];
    const uint8_t *base[kMaxLanes];
    size_t full[kMaxLanes], total[kMaxLanes];
    size_t common = ~size_t(0), longest = 0;
    for (size_t i = 0; i < count; ++i) {
        const uint8_t *msg = static_cast<const uint8_t *>(msgs[items[i].index]);
        const size_t len = items[i].len;
        base[i] = msg;
        full[i] = len / 64;
        total[i] = full[i] + build_tail(msg + full[i] * 64, len, tails[i]);
        common = std::min(common, full[i]);
        longest = std::max(longest, total[i]);
    }
    // Unused lanes mirror lane 0: valid memory for `common` blocks, result ignored.
    for (size_t i = count; i < lanes; ++i) { base[i] = base[0]; full[i] = full[0]; total[i] = 0; }

    const uint8_t *ptrs[kMaxLanes];
    const uint32_t all = lanes == 32 ? ~0u : ((1u << lanes) - 1u);
    // Phase 1: every lane still has full message blocks. Unused lanes are computed but never read.
    if (common) {
        for (uint32_t l = 0; l < lanes; ++l) ptrs[l] = base[l];
        mb(state_t, ptrs, common, all);
    }
    // Phase 2: ragged remainder (rest of the full blocks, then padding blocks), one block at a time.
    for (size_t b = common; b < longest; ++b) {
        uint32_t mask = 0;
        for (size_t l = 0; l < count; ++l) {
            if (b < full[l]) { ptrs[l] = base[l] + 64 * b; mask |= 1u << l; }
            else if (b < total[l]) { ptrs[l] = tails[l] + 64 * (b - full[l]); mask |= 1u << l; }
            else ptrs[l] = kZeroBlock;
        }
        for (uint32_t l = static_cast<uint32_t>(count); l < lanes; ++l) ptrs[l] = kZeroBlock;
        mb(state_t, ptrs, 1, mask);
    }
    for (size_t i = 0; i < count; ++i) {
        uint32_t lane_state[8];
        for (uint32_t w = 0; w < 8; ++w) lane_state[w] = state_t[w * lanes + i];
        store_digest_be(lane_state, out + 32 * items[i].index);
    }
}

}  // namespace

void sha256_batch_mb(const Backend &single, const MbKernelFn mb, uint32_t lanes, const void *const *msgs,
                     const size_t *lens, size_t count, uint8_t *out) noexcept {
    auto hash_single = [&](size_t i) noexcept {
        sha256_oneshot(single.compress, static_cast<const uint8_t *>(msgs[i]), lens[i], out + 32 * i);
    };
    // Fewer than two lanes' worth of work cannot amortise the transposes.
    if (!mb || lanes < 2 || lanes > kMaxLanes || count < 2) {
        for (size_t i = 0; i < count; ++i) hash_single(i);
        return;
    }
    Item *items = static_cast<Item *>(std::malloc(count * sizeof(Item)));
    if (!items) {  // Out of memory: correctness first, speed second.
        for (size_t i = 0; i < count; ++i) hash_single(i);
        return;
    }
    for (size_t i = 0; i < count; ++i) items[i] = Item{i, lens[i]};
    std::sort(items, items + count, [](const Item &a, const Item &b) noexcept {
        return a.len != b.len ? a.len > b.len : a.index < b.index;
    });

    const size_t min_group = lanes / 4 < 2 ? 2 : lanes / 4;
    size_t pos = 0;
    while (pos < count) {
        const size_t remaining = count - pos;
        const size_t group = remaining < lanes ? remaining : lanes;
        // Lanes idle once the shortest message ends; a long head item with a short tail wastes them.
        const bool lopsided = total_blocks(items[pos].len) > 4 * total_blocks(items[pos + group - 1].len) + 1;
        if (group < min_group || lopsided) {
            hash_single(items[pos].index);
            ++pos;
            continue;
        }
        run_group(mb, lanes, items + pos, group, msgs, out);
        pos += group;
    }
    std::free(items);
}

}  // namespace avntsd::detail
