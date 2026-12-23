#!/bin/sh
# Exercise the LP64 integer conversion matrix and Clang AST cast preservation.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then scripts/build.sh; fi
mkdir -p build/test-classes
scripts/javac.sh --release 21 -encoding UTF-8 -cp build/classes -d build/test-classes \
  src/test/java/com/avntsd/contracts/analysis/ClangTypedConversionContract.java \
  src/test/java/com/avntsd/contracts/analysis/CppIntegerConversionMatrixContract.java
AVNTSD_CLANG_FLAGS="$(sh scripts/clang-abi-flags.sh)"
export AVNTSD_CLANG_FLAGS
java -ea -cp build/classes:build/test-classes com.avntsd.contracts.analysis.CppIntegerConversionMatrixContract
command -v "${CLANGXX:-clang++}" >/dev/null 2>&1 || { echo "SKIP: Clang AST cast integration unavailable"; exit 0; }
java -ea -cp build/classes:build/test-classes com.avntsd.contracts.analysis.ClangTypedConversionContract
