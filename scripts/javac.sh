#!/bin/sh
# Portable javac: uses the real compiler when installed, otherwise the jdk.compiler module of a
# JRE-style install. When the JDK lacks the ct.sym needed by --release, it is replaced by the
# equivalent -source/-target pair so the same command line works everywhere.
if command -v javac >/dev/null 2>&1; then JAVAC="javac"; else JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"; fi
if $JAVAC --release 21 -version >/dev/null 2>&1; then exec $JAVAC "$@"; fi
args=""
skip=0
for a in "$@"; do
  if [ "$skip" = 1 ]; then skip=0; args="$args -source $a -target $a"; continue; fi
  if [ "$a" = "--release" ]; then skip=1; continue; fi
  args="$args $a"
done
# shellcheck disable=SC2086
exec $JAVAC $args
