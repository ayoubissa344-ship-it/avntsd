#!/bin/sh
# Runs the dependency-free hashing / text / JSON contract tests.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
OUT="$ROOT/build/util-test-classes"
mkdir -p "$OUT"
"$ROOT/scripts/javac.sh" --release 21 -encoding UTF-8 -cp "$ROOT/build/classes" -d "$OUT" "$ROOT/src/test/java/com/avntsd/unit/util/UtilContractTest.java"
java -ea -cp "$ROOT/build/classes:$OUT" com.avntsd.unit.util.UtilContractTest
