#!/bin/sh
# Architecture contract: layer direction, package cycles, implementation encapsulation, size limits.
# Needs only a JDK 21 (or the jdk.compiler module); no Maven and no JUnit.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/build/architecture"
rm -rf "$OUT"; mkdir -p "$OUT"
if command -v javac >/dev/null 2>&1; then JAVAC=javac; else JAVAC="$ROOT/scripts/javac.sh"; fi
"$JAVAC" -encoding UTF-8 -d "$OUT" \
  "$ROOT/src/test/java/com/avntsd/architecture/ArchitectureRules.java" \
  "$ROOT/src/test/java/com/avntsd/architecture/ArchitectureContract.java" \
  "$ROOT/src/test/java/com/avntsd/architecture/ArchitectureRulesSelfCheck.java"
java -cp "$OUT" com.avntsd.architecture.ArchitectureRulesSelfCheck
java -cp "$OUT" com.avntsd.architecture.ArchitectureContract "$ROOT/src/main/java"
