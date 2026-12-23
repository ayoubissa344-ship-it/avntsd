#!/bin/sh
# Dependency-free Java 21 core build.
set -eu
D="$(cd "$(dirname "$0")/.." && pwd)"
rm -rf "$D/build/classes"
mkdir -p "$D/build/classes"
if command -v javac >/dev/null 2>&1; then
  JAVAC="$(command -v javac)"
else
  JAVAC="$D/scripts/javac.sh"
fi
# Source paths in this repository contain no spaces.
# --release needs the JDK's ct.sym; JRE-style installs that lack it fall back to -source/-target.
if "$JAVAC" --release 21 -version >/dev/null 2>&1 && "$JAVAC" --release 21 -encoding UTF-8 -d "$D/build/classes" $(find "$D/src/main/java" -name '*.java' -print) 2>/dev/null; then :
else
  "$JAVAC" -source 21 -target 21 -encoding UTF-8 -d "$D/build/classes" $(find "$D/src/main/java" -name '*.java' -print)
fi
if [ -d "$D/src/main/resources" ]; then
  cp -R "$D/src/main/resources/." "$D/build/classes/"
fi
echo "built: $D/build/classes"
