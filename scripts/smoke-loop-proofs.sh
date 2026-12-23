#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SOLVER="$ROOT/bin/z3-native"
command -v timeout >/dev/null 2>&1 || { echo "ERROR: timeout utility required for bounded solver tests" >&2; exit 2; }
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi

run_check() {
  label="$1"; expected_rc="$2"; expected_text="$3"; shift 3
  output_file="$(mktemp)"
  set +e
  timeout -k 2 20 "$ROOT/bin/avntsd" loop-check "$@" --solver "$SOLVER" --timeout-ms 5000 >"$output_file" 2>&1
  rc=$?
  set -e
  if [ "$rc" -eq 124 ] || [ "$rc" -eq 137 ]; then cat "$output_file" >&2; rm -f "$output_file"; echo "FAIL: $label exceeded 20-second host guard" >&2; exit 1; fi
  if [ "$rc" -ne "$expected_rc" ]; then cat "$output_file" >&2; rm -f "$output_file"; echo "FAIL: $label returned $rc, expected $expected_rc" >&2; exit 1; fi
  grep -q "$expected_text" "$output_file" || { cat "$output_file" >&2; rm -f "$output_file"; echo "FAIL: $label missing expected verdict" >&2; exit 1; }
  rm -f "$output_file"
  echo "PASS: $label"
}

run_check invariant-proved 0 'LOOP INVARIANT: PROVED' \
  --pre 'x == 0' --condition 'x < 10' --invariant 'x >= 0 && x <= 10' \
  --transition 'x=x+1' --exit 'x >= 10' --straight-line
run_check invariant-counterexample 1 'LOOP INVARIANT: COUNTEREXAMPLE' \
  --pre 'x >= 0' --condition 'x < 10' --invariant 'x >= 0 && x <= 10' \
  --transition 'x=x+1' --exit 'x >= 10' --straight-line
run_check vacuous-precondition-rejected 1 'LOOP INVARIANT: INCONCLUSIVE' \
  --pre 'x < 0 && x > 0' --condition 'x < 10' --invariant 'x >= 0' \
  --transition 'x=x+1' --exit 'x >= 10' --straight-line

echo "LOOP PROOF PASS"
