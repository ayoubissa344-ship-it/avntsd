// Throughput benchmark for every backend usable on this CPU. Prints a table (or JSON with --json).
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
// Reports the best of several repetitions; results are specific to the machine that ran them.
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "avntsd/hash.h"

using Clock = std::chrono::steady_clock;

template <typename Fn>
static double best_seconds(Fn &&fn, int reps, double min_seconds) {
    // Calibrate the inner loop so that one measurement lasts at least `min_seconds`.
    size_t iterations = 1;
    for (;;) {
        const auto t0 = Clock::now();
        for (size_t i = 0; i < iterations; ++i) fn();
        const double dt = std::chrono::duration<double>(Clock::now() - t0).count();
        if (dt >= min_seconds || iterations > (1u << 28)) break;
        iterations *= dt < min_seconds / 16 ? 8 : 2;
    }
    double best = 1e300;
    for (int r = 0; r < reps; ++r) {
        const auto t0 = Clock::now();
        for (size_t i = 0; i < iterations; ++i) fn();
        best = std::min(best, std::chrono::duration<double>(Clock::now() - t0).count() / double(iterations));
    }
    return best;
}

int main(int argc, char **argv) {
    const bool json = argc > 1 && std::strcmp(argv[1], "--json") == 0;
    const bool quick = argc > 1 && std::strcmp(argv[1], "--quick") == 0;
    const double window = quick ? 0.03 : 0.12;
    const int reps = quick ? 3 : 7;
    const char *names[] = {"portable", "sha-ni", "avx2", "avx512", "arm-sha2"};

    struct Scenario { const char *label; size_t count; size_t size; };
    const Scenario scenarios[] = {
        {"single 64 B", 1, 64},        {"single 4 KiB", 1, 4096},        {"single 1 MiB", 1, 1 << 20},
        {"batch 4096 x 64 B", 4096, 64}, {"batch 1024 x 1 KiB", 1024, 1024}, {"batch 256 x 16 KiB", 256, 16384},
        {"batch 64 x 256 KiB", 64, 262144},
    };
    std::vector<uint8_t> pool(64 << 20);
    uint64_t x = 88172645463325252ull;
    for (auto &b : pool) { x ^= x << 13; x ^= x >> 7; x ^= x << 17; b = uint8_t(x); }

    if (json) std::printf("{\"abi\":\"%s\",\"results\":[", avntsd_version_string());
    else {
        std::printf("avntsd native %s | CPU backends compared on identical inputs (MB/s, higher is better)\n", avntsd_version_string());
        std::printf("%-22s", "scenario");
        for (const char *n : names) if (avntsd_set_backend(n) == AVNTSD_OK) std::printf("%12s", n);
        std::printf("\n");
    }
    bool first = true;
    for (const Scenario &s : scenarios) {
        std::vector<const void *> msgs(s.count);
        std::vector<size_t> lens(s.count, s.size);
        for (size_t i = 0; i < s.count; ++i) msgs[i] = pool.data() + (i * s.size) % (pool.size() - s.size);
        std::vector<uint8_t> out(s.count * 32);
        if (!json) std::printf("%-22s", s.label);
        for (const char *n : names) {
            if (avntsd_set_backend(n) != AVNTSD_OK) continue;
            const double sec = best_seconds([&] {
                if (s.count == 1) avntsd_sha256(msgs[0], s.size, out.data());
                else avntsd_sha256_batch(msgs.data(), lens.data(), s.count, out.data());
            }, reps, window);
            const double mbps = double(s.count) * double(s.size) / sec / 1e6;
            if (json) {
                std::printf("%s{\"scenario\":\"%s\",\"backend\":\"%s\",\"mb_per_s\":%.1f}", first ? "" : ",", s.label, n, mbps);
                first = false;
            } else std::printf("%12.0f", mbps);
        }
        if (!json) std::printf("\n");
    }
    avntsd_set_backend("auto");
    if (json) std::printf("]}\n");
    else std::printf("auto selects: %s, batch lanes %u\n", avntsd_backend_name(), avntsd_batch_lanes());
    return 0;
}
