#!/bin/sh
# Verify local-memory facts are part of the standard abstract-interpretation state.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then scripts/build.sh; fi
mkdir -p build/test-classes
scripts/javac.sh --release 21 -encoding UTF-8 -cp build/classes -d build/test-classes \
  src/test/java/com/avntsd/contracts/analysis/AbstractInterpretationMemoryContract.java
java -ea -cp build/classes:build/test-classes com.avntsd.contracts.analysis.AbstractInterpretationMemoryContract
