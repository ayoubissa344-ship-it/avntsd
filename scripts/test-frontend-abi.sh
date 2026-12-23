#!/bin/sh
# ABI gate contract with a scripted fake compiler (no Clang needed).
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then sh "$ROOT/scripts/build.sh" >/dev/null; fi
OUT="$ROOT/build/abi-test-classes"
rm -rf "$OUT"; mkdir -p "$OUT"
sh "$ROOT/scripts/javac.sh" -encoding UTF-8 -cp "$ROOT/build/classes" -d "$OUT" \
  "$ROOT/src/test/java/com/avntsd/contracts/frontend/AbiNormalizationContract.java"
java -ea -cp "$ROOT/build/classes:$OUT" com.avntsd.contracts.frontend.AbiNormalizationContract
