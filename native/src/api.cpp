// C ABI implementation and backend dispatch.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include <atomic>
#include <cstdlib>
#include <cstring>

#include "avntsd/hash.h"
#include "internal.hpp"

using namespace avntsd::detail;

namespace {

constexpr uint64_t kMaxMessageBytes = (uint64_t(1) << 61) - 1;  // keeps the bit counter inside 64 bits

// --- Backend table -------------------------------------------------------------------------------------

const Backend kPortable = {"portable", compress_portable, nullptr, 1, false};

#if defined(AVNTSD_HAVE_SHANI)
const Backend kShaNi = {"x86-sha-ni", compress_shani, nullptr, 1, true};
#endif
#if defined(AVNTSD_HAVE_AVX2)
const Backend kAvx2 = {"x86-avx2", compress_portable, mb_kernel_avx2, 8, false};
#endif
#if defined(AVNTSD_HAVE_AVX512)
const Backend kAvx512 = {"x86-avx512", compress_portable, mb_kernel_avx512, 16, false};
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
const Backend kArm = {"arm-sha2", compress_arm_sha2, nullptr, 1, true};
#endif

// The active configuration: a single-stream backend plus an optional multi-buffer kernel.
struct Config {
    const Backend *single;
    const Backend *multi;  // nullptr when there is no multi-buffer kernel
};

bool compress_matches_reference(CompressFn fn) noexcept {
    // Known-answer tests: SHA-256("abc") and ramps whose lengths straddle every padding boundary.
    alignas(16) uint8_t in[256];
    for (size_t i = 0; i < sizeof in; ++i) in[i] = uint8_t(i * 7 + 3);
    static const size_t lens[] = {0, 3, 55, 56, 64, 119, 200, 256};
    for (size_t len : lens) {
        uint8_t want[32], got[32];
        sha256_oneshot(compress_portable, in, len, want);
        sha256_oneshot(fn, in, len, got);
        if (std::memcmp(want, got, 32) != 0) return false;
    }
    static const uint8_t abc_digest[32] = {0xba, 0x78, 0x16, 0xbf, 0x8f, 0x01, 0xcf, 0xea, 0x41, 0x41, 0x40,
                                           0xde, 0x5d, 0xae, 0x22, 0x23, 0xb0, 0x03, 0x61, 0xa3, 0x96, 0x17,
                                           0x7a, 0x9c, 0xb4, 0x10, 0xff, 0x61, 0xf2, 0x00, 0x15, 0xad};
    const uint8_t abc[3] = {'a', 'b', 'c'};
    uint8_t d[32];
    sha256_oneshot(fn, abc, 3, d);
    return std::memcmp(d, abc_digest, 32) == 0;
}

bool mb_matches_reference(const Backend &single, MbKernelFn mb, uint32_t lanes) noexcept {
    // Ragged batch (3 * lanes messages) whose lengths cover the padding boundaries and multi-block lanes.
    constexpr size_t kMaxMsgs = 48;
    uint8_t buf[1100];
    for (size_t i = 0; i < sizeof buf; ++i) buf[i] = uint8_t((i * 31 + 17) ^ (i >> 3));
    static const size_t pattern[] = {0, 1, 55, 56, 63, 64, 65, 119, 120, 128, 300, 511, 512, 777, 1000, 1024};
    const size_t count = size_t(lanes) * 3 > kMaxMsgs ? kMaxMsgs : size_t(lanes) * 3;
    const void *msgs[kMaxMsgs];
    size_t lens[kMaxMsgs];
    uint8_t got[kMaxMsgs * 32], want[32];
    for (size_t i = 0; i < count; ++i) {
        lens[i] = pattern[i % (sizeof pattern / sizeof pattern[0])];
        msgs[i] = buf + (i % 5);  // deliberately misaligned starts
    }
    sha256_batch_mb(single, mb, lanes, msgs, lens, count, got);
    for (size_t i = 0; i < count; ++i) {
        sha256_oneshot(compress_portable, static_cast<const uint8_t *>(msgs[i]), lens[i], want);
        if (std::memcmp(want, got + 32 * i, 32) != 0) return false;
    }
    return true;
}

// Which accelerated paths are usable. A path that fails its known-answer test is disabled for the
// process, so a miscompiled or mis-detected kernel can never produce a wrong digest.
struct Availability {
    CpuFeatures cpu;
    bool shani = false, avx2 = false, avx512 = false, arm = false;
};

Availability probe() noexcept {
    Availability a;
    a.cpu = detect_cpu();
#if defined(AVNTSD_HAVE_SHANI)
    a.shani = a.cpu.sha_ni && compress_matches_reference(compress_shani);
#endif
#if defined(AVNTSD_HAVE_AVX2)
    a.avx2 = a.cpu.avx2 && mb_matches_reference(kPortable, mb_kernel_avx2, 8);
#endif
#if defined(AVNTSD_HAVE_AVX512)
    a.avx512 = a.cpu.avx512 && mb_matches_reference(kPortable, mb_kernel_avx512, 16);
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
    a.arm = a.cpu.arm_sha2 && compress_matches_reference(compress_arm_sha2);
#endif
    return a;
}

const Availability &availability() noexcept {
    static const Availability value = probe();  // thread-safe one-time initialisation
    return value;
}

// Every selectable configuration is an immutable object, so switching backends only swaps a pointer.
const Config kCfgPortable = {&kPortable, nullptr};
#if defined(AVNTSD_HAVE_SHANI)
const Config kCfgShaNi = {&kShaNi, nullptr};
#endif
#if defined(AVNTSD_HAVE_AVX2)
const Config kCfgAvx2 = {&kPortable, &kAvx2};
#endif
#if defined(AVNTSD_HAVE_AVX512)
const Config kCfgAvx512 = {&kPortable, &kAvx512};
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
const Config kCfgArm = {&kArm, nullptr};
#endif

const Config *automatic() noexcept {
    static const Config chosen = [] {
        const Availability &a = availability();
        Config c{&kPortable, nullptr};
#if defined(AVNTSD_HAVE_SHANI)
        if (a.shani) c.single = &kShaNi;
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
        if (a.arm) c.single = &kArm;
#endif
        // Batch policy, from measurements in docs/architecture/NATIVE_ACCELERATION.md: 16-lane AVX-512 beats dedicated
        // SHA-256 instructions by about 2x, whereas 8-lane AVX2 is slightly slower than them, so AVX2 lanes
        // are used only when no hardware SHA-256 path exists. AVNTSD_NATIVE_BACKEND overrides this.
#if defined(AVNTSD_HAVE_AVX512)
        if (a.avx512) c.multi = &kAvx512;
#endif
#if defined(AVNTSD_HAVE_AVX2)
        if (!c.multi && a.avx2 && !c.single->hardware) c.multi = &kAvx2;
#endif
        (void)a;
        return c;
    }();
    return &chosen;
}

std::atomic<const Config *> g_config{nullptr};

int select_backend(const char *name) noexcept {
    if (!name) return AVNTSD_ERR_INVALID_ARGUMENT;
    const Availability &a = availability();
    (void)a;
    const Config *next = nullptr;
    const bool known_accelerator = std::strcmp(name, "sha-ni") == 0 || std::strcmp(name, "avx2") == 0 ||
                                   std::strcmp(name, "avx512") == 0 || std::strcmp(name, "arm-sha2") == 0;
    if (std::strcmp(name, "auto") == 0) next = automatic();
    else if (std::strcmp(name, "portable") == 0) next = &kCfgPortable;
#if defined(AVNTSD_HAVE_SHANI)
    else if (std::strcmp(name, "sha-ni") == 0 && a.shani) next = &kCfgShaNi;
#endif
#if defined(AVNTSD_HAVE_AVX2)
    else if (std::strcmp(name, "avx2") == 0 && a.avx2) next = &kCfgAvx2;
#endif
#if defined(AVNTSD_HAVE_AVX512)
    else if (std::strcmp(name, "avx512") == 0 && a.avx512) next = &kCfgAvx512;
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
    else if (std::strcmp(name, "arm-sha2") == 0 && a.arm) next = &kCfgArm;
#endif
    if (!next) return known_accelerator ? AVNTSD_ERR_UNSUPPORTED : AVNTSD_ERR_INVALID_ARGUMENT;
    g_config.store(next, std::memory_order_release);
    return AVNTSD_OK;
}

const Config &active() noexcept {
    const Config *c = g_config.load(std::memory_order_acquire);
    if (c) return *c;
    static const bool initialised = [] {
        const Config *expected = nullptr;
        g_config.compare_exchange_strong(expected, automatic(), std::memory_order_acq_rel);
        // AVNTSD_NATIVE_BACKEND selects a backend at start-up. Invalid or unsupported values are ignored:
        // the environment must never make hashing fail.
        if (const char *forced = std::getenv("AVNTSD_NATIVE_BACKEND")) (void)select_backend(forced);
        return true;
    }();
    (void)initialised;
    return *g_config.load(std::memory_order_acquire);
}

// --- Streaming context ---------------------------------------------------------------------------------

}  // namespace

namespace {
struct Ctx {
    uint32_t state[8];
    uint64_t total;
    uint32_t fill;
    uint8_t buf[64];
};
static_assert(sizeof(Ctx) <= sizeof(avntsd_sha256_ctx), "avntsd_sha256_ctx is too small");
static_assert(alignof(Ctx) <= alignof(avntsd_sha256_ctx), "avntsd_sha256_ctx alignment is too small");

Ctx *as_ctx(avntsd_sha256_ctx *c) noexcept { return reinterpret_cast<Ctx *>(c); }

void secure_zero(void *p, size_t n) noexcept {
    volatile uint8_t *v = static_cast<volatile uint8_t *>(p);
    while (n--) *v++ = 0;
}
}  // namespace

extern "C" {

AVNTSD_API uint32_t avntsd_abi_version(void) { return AVNTSD_HASH_ABI_VERSION; }
AVNTSD_API const char *avntsd_version_string(void) { return "1.0.0"; }

AVNTSD_API const char *avntsd_backend_name(void) {
    const Config &c = active();
    if (c.single->hardware) return c.single->name;
    return c.multi ? c.multi->name : c.single->name;
}

AVNTSD_API uint32_t avntsd_backend_flags(void) {
    const Config &c = active();
    return (c.single->hardware ? AVNTSD_FLAG_HARDWARE_SHA256 : 0u) | (c.multi ? AVNTSD_FLAG_MULTI_BUFFER : 0u);
}

AVNTSD_API uint32_t avntsd_batch_lanes(void) {
    const Config &c = active();
    return c.multi ? c.multi->lanes : 1u;
}

AVNTSD_API int avntsd_set_backend(const char *name) { (void)active(); return select_backend(name); }

AVNTSD_API int avntsd_selftest(void) {
    const Availability &a = availability();
    bool ok = true;
#if defined(AVNTSD_HAVE_SHANI)
    if (a.cpu.sha_ni && !a.shani) ok = false;
#endif
#if defined(AVNTSD_HAVE_AVX2)
    if (a.cpu.avx2 && !a.avx2) ok = false;
#endif
#if defined(AVNTSD_HAVE_AVX512)
    if (a.cpu.avx512 && !a.avx512) ok = false;
#endif
#if defined(AVNTSD_HAVE_ARM_SHA2)
    if (a.cpu.arm_sha2 && !a.arm) ok = false;
#endif
    (void)a;
    return ok ? AVNTSD_OK : AVNTSD_ERR_INTERNAL;
}

AVNTSD_API int avntsd_sha256(const void *data, size_t len, uint8_t out[32]) {
    if (!out || (!data && len)) return AVNTSD_ERR_INVALID_ARGUMENT;
    if (uint64_t(len) > kMaxMessageBytes) return AVNTSD_ERR_OVERFLOW;
    sha256_oneshot(active().single->compress, static_cast<const uint8_t *>(data), len, out);
    return AVNTSD_OK;
}

AVNTSD_API int avntsd_hex_encode(const uint8_t *in, size_t len, char *out) {
    if (!out || (!in && len)) return AVNTSD_ERR_INVALID_ARGUMENT;
    static const char hex[] = "0123456789abcdef";
    for (size_t i = 0; i < len; ++i) {
        out[2 * i] = hex[in[i] >> 4];
        out[2 * i + 1] = hex[in[i] & 0x0f];
    }
    out[2 * len] = '\0';
    return AVNTSD_OK;
}

AVNTSD_API int avntsd_sha256_hex(const void *data, size_t len, char out[65]) {
    if (!out) return AVNTSD_ERR_INVALID_ARGUMENT;
    uint8_t digest[32];
    const int status = avntsd_sha256(data, len, digest);
    if (status != AVNTSD_OK) return status;
    return avntsd_hex_encode(digest, 32, out);
}

AVNTSD_API int avntsd_sha256_init(avntsd_sha256_ctx *ctx) {
    if (!ctx) return AVNTSD_ERR_INVALID_ARGUMENT;
    Ctx *c = as_ctx(ctx);
    std::memcpy(c->state, kInitialState, sizeof c->state);
    c->total = 0;
    c->fill = 0;
    return AVNTSD_OK;
}

AVNTSD_API int avntsd_sha256_update(avntsd_sha256_ctx *ctx, const void *data, size_t len) {
    if (!ctx || (!data && len)) return AVNTSD_ERR_INVALID_ARGUMENT;
    Ctx *c = as_ctx(ctx);
    if (uint64_t(len) > kMaxMessageBytes || c->total > kMaxMessageBytes - uint64_t(len)) return AVNTSD_ERR_OVERFLOW;
    const CompressFn compress = active().single->compress;
    const uint8_t *p = static_cast<const uint8_t *>(data);
    c->total += len;
    if (c->fill) {
        const size_t take = 64 - c->fill < len ? 64 - c->fill : len;
        std::memcpy(c->buf + c->fill, p, take);
        c->fill += uint32_t(take);
        p += take;
        len -= take;
        if (c->fill < 64) return AVNTSD_OK;
        compress(c->state, c->buf, 1);
        c->fill = 0;
    }
    if (len >= 64) {
        const size_t blocks = len / 64;
        compress(c->state, p, blocks);
        p += blocks * 64;
        len -= blocks * 64;
    }
    if (len) {
        std::memcpy(c->buf, p, len);
        c->fill = uint32_t(len);
    }
    return AVNTSD_OK;
}

AVNTSD_API int avntsd_sha256_final(avntsd_sha256_ctx *ctx, uint8_t out[32]) {
    if (!ctx || !out) return AVNTSD_ERR_INVALID_ARGUMENT;
    Ctx *c = as_ctx(ctx);
    const CompressFn compress = active().single->compress;
    uint8_t tail[128];
    const uint64_t bits = c->total << 3;
    const size_t blocks = c->fill < 56 ? 1 : 2;
    std::memset(tail, 0, blocks * 64);
    std::memcpy(tail, c->buf, c->fill);
    tail[c->fill] = 0x80;
    for (int i = 0; i < 8; ++i) tail[blocks * 64 - 1 - i] = uint8_t(bits >> (8 * i));
    compress(c->state, tail, blocks);
    store_digest_be(c->state, out);
    secure_zero(ctx, sizeof *ctx);
    secure_zero(tail, sizeof tail);
    return AVNTSD_OK;
}

AVNTSD_API int avntsd_sha256_batch(const void *const *msgs, const size_t *lens, size_t count, uint8_t *out) {
    if (count == 0) return AVNTSD_OK;
    if (!msgs || !lens || !out) return AVNTSD_ERR_INVALID_ARGUMENT;
    for (size_t i = 0; i < count; ++i) {
        if (!msgs[i] && lens[i]) return AVNTSD_ERR_INVALID_ARGUMENT;
        if (uint64_t(lens[i]) > kMaxMessageBytes) return AVNTSD_ERR_OVERFLOW;
    }
    const Config &c = active();
    if (c.multi) sha256_batch_mb(*c.single, c.multi->mb, c.multi->lanes, msgs, lens, count, out);
    else sha256_batch_mb(*c.single, nullptr, 1, msgs, lens, count, out);
    return AVNTSD_OK;
}

}  // extern "C"
