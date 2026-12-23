// Self-contained C ABI test: NIST vectors, boundary lengths, streaming, batch, backend equivalence.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "avntsd/hash.h"

static int g_failures = 0;
#define CHECK(cond)                                                              \
    do {                                                                         \
        if (!(cond)) {                                                           \
            std::fprintf(stderr, "FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
            ++g_failures;                                                        \
        }                                                                        \
    } while (0)

static std::string hex_of(const void *data, size_t len) {
    char out[AVNTSD_SHA256_HEX_SIZE];
    CHECK(avntsd_sha256_hex(data, len, out) == AVNTSD_OK);
    return out;
}

// xorshift64*: deterministic, dependency-free.
static uint64_t g_state = 0x9E3779B97F4A7C15ull;
static uint64_t next_random() {
    g_state ^= g_state >> 12; g_state ^= g_state << 25; g_state ^= g_state >> 27;
    return g_state * 0x2545F4914F6CDD1Dull;
}

static std::string portable_hex(const std::vector<uint8_t> &m) {
    CHECK(avntsd_set_backend("portable") == AVNTSD_OK);
    std::string h = hex_of(m.data(), m.size());
    return h;
}

static void known_answers() {
    CHECK(avntsd_set_backend("portable") == AVNTSD_OK);
    CHECK(hex_of("", 0) == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
    CHECK(hex_of("abc", 3) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    const char *two_block = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq";
    CHECK(hex_of(two_block, std::strlen(two_block)) == "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1");
    const char *long_msg = "abcdefghbcdefghicdefghijdefghijkefghijklfghijklmghijklmnhijklmnoijklmnopjklmnopqklmnopqrlmnopqrsmnopqrstnopqrstu";
    CHECK(hex_of(long_msg, std::strlen(long_msg)) == "cf5b16a778af8380036ce59e7b0492370b249b11e8f07a51afac45037afee9d1");
    std::vector<uint8_t> million(1000000, 'a');
    CHECK(hex_of(million.data(), million.size()) == "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0");
}

static void boundaries(const std::vector<std::string> &backends) {
    std::vector<uint8_t> data(5000);
    for (auto &b : data) b = uint8_t(next_random());
    std::vector<size_t> lens;
    for (size_t n = 0; n <= 300; ++n) lens.push_back(n);
    for (size_t n : {511u, 512u, 513u, 1023u, 1024u, 1025u, 4096u, 4999u}) lens.push_back(n);
    std::vector<std::string> reference;
    CHECK(avntsd_set_backend("portable") == AVNTSD_OK);
    for (size_t n : lens) reference.push_back(hex_of(data.data(), n));
    for (const auto &name : backends) {
        if (avntsd_set_backend(name.c_str()) != AVNTSD_OK) continue;
        for (size_t i = 0; i < lens.size(); ++i) CHECK(hex_of(data.data(), lens[i]) == reference[i]);
    }
}

static void streaming(const std::vector<std::string> &backends) {
    std::vector<uint8_t> data(20000);
    for (auto &b : data) b = uint8_t(next_random());
    for (const auto &name : backends) {
        if (avntsd_set_backend(name.c_str()) != AVNTSD_OK) continue;
        for (int round = 0; round < 200; ++round) {
            const size_t len = next_random() % data.size();
            const std::string want = portable_hex(std::vector<uint8_t>(data.begin(), data.begin() + long(len)));
            CHECK(avntsd_set_backend(name.c_str()) == AVNTSD_OK);
            avntsd_sha256_ctx ctx;
            CHECK(avntsd_sha256_init(&ctx) == AVNTSD_OK);
            size_t pos = 0;
            while (pos < len) {
                size_t step = next_random() % 200;  // many sub-block, block-straddling and zero-length updates
                if (step > len - pos) step = len - pos;
                CHECK(avntsd_sha256_update(&ctx, data.data() + pos, step) == AVNTSD_OK);
                pos += step;
            }
            uint8_t digest[32];
            CHECK(avntsd_sha256_final(&ctx, digest) == AVNTSD_OK);
            char hex[65];
            avntsd_hex_encode(digest, 32, hex);
            CHECK(want == hex);
        }
    }
}

static void batches(const std::vector<std::string> &backends) {
    std::vector<uint8_t> pool(300000);
    for (auto &b : pool) b = uint8_t(next_random());
    for (int round = 0; round < 60; ++round) {
        const size_t count = round == 0 ? 0 : 1 + next_random() % 70;
        std::vector<const void *> msgs(count);
        std::vector<size_t> lens(count);
        for (size_t i = 0; i < count; ++i) {
            const uint64_t r = next_random();
            // Mix of tiny, medium and a few large messages, including empty ones and misaligned starts.
            size_t len = (r % 11 == 0) ? 0 : (r % 7 == 0) ? size_t(r >> 8) % 100000 : size_t(r >> 8) % 600;
            const size_t offset = size_t(r >> 40) % 64;
            msgs[i] = pool.data() + offset;
            lens[i] = len;
            if (offset + lens[i] > pool.size()) lens[i] = pool.size() - offset;
        }
        std::vector<uint8_t> want(count * 32 + 1, 0xEE), got(count * 32 + 1, 0xEE);
        CHECK(avntsd_set_backend("portable") == AVNTSD_OK);
        for (size_t i = 0; i < count; ++i) CHECK(avntsd_sha256(msgs[i], lens[i], &want[32 * i]) == AVNTSD_OK);
        for (const auto &name : backends) {
            if (avntsd_set_backend(name.c_str()) != AVNTSD_OK) continue;
            std::fill(got.begin(), got.end(), 0xEE);
            CHECK(avntsd_sha256_batch(msgs.data(), lens.data(), count, got.data()) == AVNTSD_OK);
            CHECK(std::memcmp(want.data(), got.data(), count * 32) == 0);
            CHECK(got[count * 32] == 0xEE);  // no write past the output
        }
    }
}

static void argument_validation() {
    uint8_t out[32];
    char hex[65];
    CHECK(avntsd_sha256(nullptr, 0, out) == AVNTSD_OK);
    CHECK(avntsd_sha256(nullptr, 1, out) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_sha256("x", 1, nullptr) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_sha256_hex("x", 1, nullptr) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_sha256_init(nullptr) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_sha256_update(nullptr, "x", 1) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_sha256_final(nullptr, out) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_sha256_batch(nullptr, nullptr, 0, nullptr) == AVNTSD_OK);
    CHECK(avntsd_sha256_batch(nullptr, nullptr, 1, out) == AVNTSD_ERR_INVALID_ARGUMENT);
    const void *bad[1] = {nullptr};
    size_t one[1] = {1};
    CHECK(avntsd_sha256_batch(bad, one, 1, out) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_set_backend(nullptr) == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_set_backend("no-such-backend") == AVNTSD_ERR_INVALID_ARGUMENT);
    CHECK(avntsd_set_backend("auto") == AVNTSD_OK);
    CHECK(avntsd_abi_version() == AVNTSD_HASH_ABI_VERSION);
    CHECK(avntsd_selftest() == AVNTSD_OK);
    CHECK(avntsd_hex_encode(nullptr, 0, hex) == AVNTSD_OK && hex[0] == '\0');
    // Final wipes the context.
    avntsd_sha256_ctx ctx;
    avntsd_sha256_init(&ctx);
    avntsd_sha256_update(&ctx, "secret", 6);
    avntsd_sha256_final(&ctx, out);
    unsigned char zeros[sizeof ctx] = {0};
    CHECK(std::memcmp(&ctx, zeros, sizeof ctx) == 0);
}

int main() {
    std::printf("avntsd native %s  abi=0x%06x  backend=%s  flags=0x%x  batch_lanes=%u\n", avntsd_version_string(),
                avntsd_abi_version(), avntsd_backend_name(), avntsd_backend_flags(), avntsd_batch_lanes());
    const std::vector<std::string> backends = {"portable", "sha-ni", "avx2", "avx512", "arm-sha2", "auto"};
    known_answers();
    for (const auto &b : backends) {
        const int status = avntsd_set_backend(b.c_str());
        std::printf("  backend %-9s %s\n", b.c_str(), status == AVNTSD_OK ? "available" : "unavailable on this CPU/build");
    }
    // Known answers on every available backend, not just the portable one.
    for (const auto &b : backends) {
        if (avntsd_set_backend(b.c_str()) != AVNTSD_OK) continue;
        CHECK(hex_of("abc", 3) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        std::vector<uint8_t> million(1000000, 'a');
        CHECK(hex_of(million.data(), million.size()) == "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0");
    }
    boundaries(backends);
    streaming(backends);
    batches(backends);
    argument_validation();
    if (g_failures) {
        std::fprintf(stderr, "NATIVE TESTS FAILED: %d check(s)\n", g_failures);
        return 1;
    }
    std::puts("NATIVE TESTS PASS");
    return 0;
}
