#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then scripts/build.sh; fi
bin/avntsd version
bin/avntsd validate-rule examples/symbolic-baseline/rules/sample.rule
bin/avntsd dataflow examples/symbolic-baseline > build/dataflow.txt

# Preserve the legacy concrete/abstract analysis and its real violation evidence.
set +e
bin/avntsd analyze examples/cpp-demo --format json > build/legacy-analysis.json
legacy_rc=$?
set -e
[ "$legacy_rc" -eq 1 ]

# A missing solver must produce INCONCLUSIVE rather than a fabricated proof.
bin/avntsd verify examples/symbolic-baseline --solver avntsd-z3-not-installed --format json > build/symbolic-report.json
set +e
bin/avntsd verify examples/symbolic-baseline --solver avntsd-z3-not-installed --format json --strict > /dev/null
strict_rc=$?
set -e
[ "$strict_rc" -eq 1 ]
python3 - <<'PY'
import json
with open('build/symbolic-report.json', encoding='utf-8') as f:
    report = json.load(f)
assert report['schema'] == 'avntsd-symbolic-report/1'
assert report['findings']
assert all(x['status'] == 'INCONCLUSIVE' for x in report['findings'])
assert all(x['solverStatus'] in ('UNAVAILABLE', 'PARTIAL_OR_UNKNOWN') for x in report['findings'])
assert all(x.get('solverQueries') or x['solverStatus'] == 'UNAVAILABLE' for x in report['findings'])
assert all(x['solverStatus'] == 'UNAVAILABLE' or any(q.get('status') == 'UNAVAILABLE' for q in x['solverQueries']) for x in report['findings'])
with open('build/legacy-analysis.json', encoding='utf-8') as f:
    legacy = json.load(f)
assert any(x.get('status') == 'VIOLATION' for x in legacy.get('findings', []))
print('SMOKE PASS: legacy violation reproduced; missing Z3 stayed INCONCLUSIVE; SMT queries exported')
PY
