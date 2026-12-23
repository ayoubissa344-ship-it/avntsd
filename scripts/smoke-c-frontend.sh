#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CLANG_BIN="${CLANG:-clang}"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
mkdir -p "$ROOT/build/test-classes"
"$ROOT/scripts/javac.sh" --release 21 -encoding UTF-8 -cp "$ROOT/build/classes" -d "$ROOT/build/test-classes" "$ROOT/src/test/java/com/avntsd/unit/frontend/CFrontendSmoke.java"
java -ea -cp "$ROOT/build/classes:$ROOT/build/test-classes" com.avntsd.unit.frontend.CFrontendSmoke "$CLANG_BIN"
