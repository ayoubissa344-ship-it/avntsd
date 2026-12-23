#!/bin/sh
# Bounded, auditable regression plan. Per-test logs and JSON results are written under build/validation/.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
exec python3 scripts/run-regression.py
