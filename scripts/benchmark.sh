#!/bin/sh
# Run the bundled labelled smoke benchmark and report exact status agreement.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
OUT="${1:-$ROOT/build/benchmark-report.json}"
mkdir -p "$(dirname -- "$OUT")"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
set +e
"$ROOT/bin/avntsd" scan "$ROOT/examples/demo" --rules "$ROOT/examples/demo/rules/demo.rule" --format json --output "$OUT"
RC=$?
set -e
[ "$RC" -eq 1 ] || { echo "benchmark scan returned unexpected exit code $RC" >&2; exit 1; }
python3 - "$ROOT/benchmarks/baseline.json" "$OUT" <<'PY'
import json, sys
manifest = json.load(open(sys.argv[1], encoding='utf-8'))
report = json.load(open(sys.argv[2], encoding='utf-8'))
expected = manifest['expected']
actual = {x['ruleId']: x['status'] for x in report.get('findings', [])}
missing = sorted(set(expected) - set(actual))
extra = sorted(set(actual) - set(expected))
mismatches = {k: {'expected': expected[k], 'actual': actual.get(k)} for k in expected if actual.get(k) != expected[k]}
print('BENCHMARK:', manifest['name'])
print('CASES:', len(expected), 'MATCHED:', len(expected) - len(mismatches), 'MISMATCHED:', len(mismatches))
for status in ('VIOLATION', 'VERIFIED', 'POTENTIAL', 'INCONCLUSIVE'):
    print(f'{status}:', sum(v == status for v in actual.values()))
if missing or extra or mismatches:
    print('MISSING:', missing)
    print('EXTRA:', extra)
    print('MISMATCHES:', json.dumps(mismatches, sort_keys=True))
    raise SystemExit(1)
print('BENCHMARK PASS: exact status agreement')
PY
