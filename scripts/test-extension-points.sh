#!/bin/sh
# Extension-point contract: pluggable solver backends, frontends and commands (no Z3 or Clang needed).
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh" >/dev/null; fi
OUT="$ROOT/build/extension-test-classes"
rm -rf "$OUT"; mkdir -p "$OUT"
if command -v javac >/dev/null 2>&1; then JAVAC=javac; else JAVAC="$ROOT/scripts/javac.sh"; fi
"$JAVAC" -encoding UTF-8 -cp "$ROOT/build/classes" -d "$OUT" \
  "$ROOT/src/test/java/com/avntsd/contracts/extension/ExtensionPointsContract.java"
java -ea -cp "$ROOT/build/classes:$OUT" com.avntsd.contracts.extension.ExtensionPointsContract
