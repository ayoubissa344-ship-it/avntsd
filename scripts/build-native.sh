#!/bin/sh
# Build the optional native hashing library (libavntsd_native) without CMake.
# Usage: scripts/build-native.sh [output-dir]
# Environment: CXX (compiler), AVNTSD_NATIVE_NO_JNI=1, AVNTSD_EXTRA_CXXFLAGS (e.g. "-fsanitize=address,undefined -g")
# Produces <output-dir>/libavntsd_native.{so,dylib}, test_sha256 and bench_sha256 (default: build/native).
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
OUT="${1:-$ROOT/build/native}"
SRC="$ROOT/native/src"
mkdir -p "$OUT/obj"
CXX="${CXX:-c++}"
OS="$(uname -s)"
ARCH="$(uname -m)"
case "$OS" in
  Darwin) SHARED="dylib"; SHARED_FLAGS="-dynamiclib" ;;
  *)      SHARED="so";    SHARED_FLAGS="-shared -Wl,-z,relro,-z,now,-z,noexecstack -Wl,--version-script=$ROOT/native/avntsd_native.map" ;;
esac
COMMON="-std=c++17 -O3 -fPIC -fno-exceptions -fno-rtti -fvisibility=hidden -fno-plt -Wall -Wextra -Wno-unknown-pragmas -I$ROOT/native/include -I$SRC -DAVNTSD_BUILDING_SHARED"
case "$OS" in Linux) COMMON="$COMMON -fstack-protector-strong -D_FORTIFY_SOURCE=2" ;; esac
EXTRA="${AVNTSD_EXTRA_CXXFLAGS:-}"
COMMON="$COMMON $EXTRA"

# Probe whether the compiler accepts a flag set for a snippet.
supports() { printf '%s\n' "$2" | "$CXX" -std=c++17 $1 -x c++ -fsyntax-only - >/dev/null 2>&1; }

DEFS=""; OBJS=""
compile() { # name flags defs
  "$CXX" $COMMON $2 $3 -c "$SRC/$1.cpp" -o "$OUT/obj/$1.o"; OBJS="$OBJS $OUT/obj/$1.o"
}
compile sha256_portable "" ""
compile cpu "" ""
compile batch "" ""
case "$ARCH" in
  x86_64|amd64)
    if supports "-msha -mssse3 -msse4.1" '#include <immintrin.h>
__m128i f(__m128i a,__m128i b,__m128i c){return _mm_sha256rnds2_epu32(a,b,c);}'; then
      compile sha256_x86_shani "-msha -mssse3 -msse4.1" "-DAVNTSD_HAVE_SHANI"; DEFS="$DEFS -DAVNTSD_HAVE_SHANI"; fi
    if supports "-mavx2" '#include <immintrin.h>
__m256i f(__m256i a,__m256i b){return _mm256_add_epi32(a,b);}'; then
      compile sha256_x86_avx2 "-mavx2" "-DAVNTSD_HAVE_AVX2"; DEFS="$DEFS -DAVNTSD_HAVE_AVX2"; fi
    if supports "-mavx2 -mavx512f -mavx512bw" '#include <immintrin.h>
__m512i f(__m512i a,__m512i b){return _mm512_shuffle_epi8(a,b);}'; then
      compile sha256_x86_avx512 "-mavx2 -mavx512f -mavx512bw" "-DAVNTSD_HAVE_AVX512"; DEFS="$DEFS -DAVNTSD_HAVE_AVX512"; fi ;;
  aarch64|arm64)
    if supports "-march=armv8-a+crypto" '#include <arm_neon.h>
uint32x4_t f(uint32x4_t a,uint32x4_t b,uint32x4_t c){return vsha256hq_u32(a,b,c);}'; then
      compile sha256_arm_sha2 "-march=armv8-a+crypto" "-DAVNTSD_HAVE_ARM_SHA2"; DEFS="$DEFS -DAVNTSD_HAVE_ARM_SHA2"; fi ;;
esac
compile api "" "$DEFS"

LIBNAME="libavntsd_native.$SHARED"
LINK_STD="-static-libstdc++ -static-libgcc"
# Android/Termux Clang uses libc++; the static-libstdc++ request makes it look for a missing libc++_shared.
case "$("$CXX" -dumpmachine 2>/dev/null)" in *android*) LINK_STD="" ;; esac
[ "$OS" = "Darwin" ] && LINK_STD=""

JNI_SRC=""
if [ "${AVNTSD_NATIVE_NO_JNI:-0}" != "1" ]; then
  JH="${JAVA_HOME:-}"
  if [ -z "$JH" ] && command -v javac >/dev/null 2>&1; then JH="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"; fi
  if [ -n "$JH" ] && [ -f "$JH/include/jni.h" ]; then
    JNI_PLAT="linux"; [ "$OS" = "Darwin" ] && JNI_PLAT="darwin"
    "$CXX" $COMMON -I"$JH/include" -I"$JH/include/$JNI_PLAT" -c "$SRC/jni_shim.cpp" -o "$OUT/obj/jni_shim.o"
    JNI_SRC="$OUT/obj/jni_shim.o"
  else
    echo "note: jni.h not found; building the C ABI library without the JNI entry points" >&2
  fi
fi
# shellcheck disable=SC2086
"$CXX" $EXTRA $SHARED_FLAGS -o "$OUT/$LIBNAME" $OBJS $JNI_SRC $LINK_STD
"$CXX" -std=c++17 -O2 $EXTRA -Wall -Wextra -I"$ROOT/native/include" -o "$OUT/test_sha256" "$ROOT/native/tests/test_sha256.cpp" "$OUT/$LIBNAME" -Wl,-rpath,"$OUT"
"$CXX" -std=c++17 -O2 $EXTRA -Wall -Wextra -I"$ROOT/native/include" -o "$OUT/bench_sha256" "$ROOT/native/bench/bench_sha256.cpp" "$OUT/$LIBNAME" -Wl,-rpath,"$OUT"
echo "built: $OUT/$LIBNAME (defs:${DEFS:- none})"
