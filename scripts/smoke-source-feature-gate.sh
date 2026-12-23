#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
mkdir -p "$ROOT/build/test-classes"
"$ROOT/scripts/javac.sh" --release 21 -encoding UTF-8 -cp "$ROOT/build/classes" -d "$ROOT/build/test-classes" "$ROOT/src/test/java/com/avntsd/unit/frontend/SourceFeatureGateSmoke.java"
java -ea -cp "$ROOT/build/classes:$ROOT/build/test-classes" com.avntsd.unit.frontend.SourceFeatureGateSmoke "${CLANGXX:-clang++}"

# User-facing scan/inspect paths must preserve frontend diagnostics when nothing can be lowered.
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
cat > "$TMP/unsupported.cpp" <<'CPP'
int only_unsupported(int value) {
    try { if (value) throw value; return 0; }
    catch (int) { return -1; }
}
CPP
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main scan "$TMP" --rules "$ROOT/examples/symbolic-baseline/rules" --format sarif > "$TMP/scan.sarif"
SCAN_RC=$?
java -cp "$ROOT/build/classes" com.avntsd.cli.Main inspect "$TMP" --format json > "$TMP/inspect.json"
INSPECT_RC=$?
set -e
[ "$SCAN_RC" -eq 3 ]
[ "$INSPECT_RC" -eq 3 ]
python3 - "$TMP/scan.sarif" "$TMP/inspect.json" <<'PYREPORT'
import json,sys
sarif=json.load(open(sys.argv[1],encoding='utf-8'))
inv=sarif['runs'][0]['invocations'][0]
assert inv['executionSuccessful'] is True, inv
assert any(n['descriptor']['id']=='C013' for n in inv['toolExecutionNotifications']), inv
r=json.load(open(sys.argv[2],encoding='utf-8'))
assert r['status']=='NO_ANALYZABLE_IR', r
assert any(d['code']=='C013' for d in r['diagnostics']), r
assert any(d['code']=='C011' for d in r['diagnostics']), r
print('PASS scan SARIF and inspect JSON preserve diagnostics when zero IR modules are available')
PYREPORT
