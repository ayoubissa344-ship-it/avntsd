// Runtime CPU feature detection. Conservative: a feature is reported only when both the CPU and the
// operating system (register-state saving) support it.
// Copyright (c) 2026 Ayoub Issa. SPDX-License-Identifier: MIT
#include "internal.hpp"

#if AVNTSD_ARCH_X86_64
#  if defined(_MSC_VER)
#    include <intrin.h>
#  else
#    include <cpuid.h>
#  endif
#elif AVNTSD_ARCH_ARM64
#  if defined(__linux__) || defined(__ANDROID__)
#    include <sys/auxv.h>
#    ifndef HWCAP_SHA2
#      define HWCAP_SHA2 (1 << 6)
#    endif
#  elif defined(__APPLE__)
#    include <sys/sysctl.h>
#  elif defined(_WIN32)
#    include <windows.h>
#  endif
#endif

namespace avntsd::detail {

#if AVNTSD_ARCH_X86_64
namespace {
void cpuid(uint32_t leaf, uint32_t sub, uint32_t &a, uint32_t &b, uint32_t &c, uint32_t &d) noexcept {
#  if defined(_MSC_VER)
    int r[4];
    __cpuidex(r, static_cast<int>(leaf), static_cast<int>(sub));
    a = uint32_t(r[0]); b = uint32_t(r[1]); c = uint32_t(r[2]); d = uint32_t(r[3]);
#  else
    __cpuid_count(leaf, sub, a, b, c, d);
#  endif
}
uint64_t xgetbv0() noexcept {
#  if defined(_MSC_VER)
    return _xgetbv(0);
#  else
    uint32_t lo, hi;
    __asm__ volatile("xgetbv" : "=a"(lo), "=d"(hi) : "c"(0));
    return (uint64_t(hi) << 32) | lo;
#  endif
}
}  // namespace

CpuFeatures detect_cpu() noexcept {
    CpuFeatures f;
    uint32_t a, b, c, d;
    cpuid(0, 0, a, b, c, d);
    const uint32_t max_leaf = a;
    if (max_leaf < 1) return f;
    cpuid(1, 0, a, b, c, d);
    f.ssse3 = (c >> 9) & 1u;
    f.sse41 = (c >> 19) & 1u;
    const bool osxsave = (c >> 27) & 1u;
    const bool avx = (c >> 28) & 1u;
    uint64_t xcr0 = osxsave ? xgetbv0() : 0;
    const bool ymm_ok = avx && (xcr0 & 0x6) == 0x6;               // XMM + YMM state enabled by the OS
    const bool zmm_ok = ymm_ok && (xcr0 & 0xE0) == 0xE0;          // opmask + ZMM_Hi256 + Hi16_ZMM
    if (max_leaf >= 7) {
        uint32_t a7, b7, c7, d7;
        cpuid(7, 0, a7, b7, c7, d7);
        f.avx2 = ymm_ok && ((b7 >> 5) & 1u);
        f.sha_ni = f.ssse3 && f.sse41 && ((b7 >> 29) & 1u);
        const bool avx512f = (b7 >> 16) & 1u, avx512bw = (b7 >> 30) & 1u;
        f.avx512 = zmm_ok && f.avx2 && avx512f && avx512bw;
    }
    return f;
}

#elif AVNTSD_ARCH_ARM64

CpuFeatures detect_cpu() noexcept {
    CpuFeatures f;
#  if defined(__linux__) || defined(__ANDROID__)
    f.arm_sha2 = (getauxval(AT_HWCAP) & HWCAP_SHA2) != 0;
#  elif defined(__APPLE__)
    int value = 0;
    size_t size = sizeof(value);
    f.arm_sha2 = sysctlbyname("hw.optional.arm.FEAT_SHA256", &value, &size, nullptr, 0) == 0 && value == 1;
#  elif defined(_WIN32)
    f.arm_sha2 = IsProcessorFeaturePresent(PF_ARM_V8_CRYPTO_INSTRUCTIONS_AVAILABLE) != 0;
#  endif
    return f;
}

#else

CpuFeatures detect_cpu() noexcept { return CpuFeatures{}; }

#endif

}  // namespace avntsd::detail
