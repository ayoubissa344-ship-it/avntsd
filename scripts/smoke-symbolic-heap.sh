#!/bin/sh
# End-to-end check that the shared AbstractHeap participates in source-level symbolic memory.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then scripts/build.sh; fi
set +e
bin/avntsd verify examples/semantic --rules examples/semantic/pointer.rule \
  --solver ./bin/z3-native --timeout-ms 3000 --format json --output "$TMP/pointer.json"
RC=$?
set -e
[ "$RC" -eq 0 ]
python3 - "$TMP/pointer.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
findings = {f['ruleId']: f for f in report.get('findings', [])}
assert findings['LocalPointerStoreIsVisible']['status'] == 'VERIFIED'
assert findings['DirectLocalWriteUpdatesAliasedMemory']['status'] == 'VERIFIED'
assert findings['ExternalPointerIsUnmodeled']['status'] == 'INCONCLUSIVE'
print('SYMBOLIC HEAP INTEGRATION PASS: strong local updates and unknown-pointer conservatism')
PY
