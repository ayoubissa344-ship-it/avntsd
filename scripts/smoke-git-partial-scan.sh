#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
SRC="$TMP/source"
BARE="$TMP/remote.git"
mkdir -p "$SRC/src" "$TMP/rules"
cat > "$SRC/src/api.h" <<'H'
#ifndef AVNTSD_API_H
#define AVNTSD_API_H
void writer(int *p);
#endif
H
cat > "$SRC/src/writer.cpp" <<'CPP'
#include "api.h"
void writer(int *p) { *p = 41; }
CPP
cat > "$SRC/src/caller.cpp" <<'CPP'
#include "api.h"
int git_target() { int value = 0; int *p = &value; writer(p); return *p; }
CPP
cat > "$SRC/src/exceptional.cpp" <<'CPP'
int unsupported_exception_path(int value) {
    try { if (value) throw value; return 0; }
    catch (int) { return -1; }
}
CPP
cat > "$TMP/rules/git.rule" <<'RULE'
RULE GIT_CROSS_TU_WRITER
FUNCTION: git_target
REQUIRE: result == 41
VIOLATION: GIT_CROSS_TU_WRITER_FAILED
RULE

git -C "$SRC" init -q -b main
git -C "$SRC" config user.name "avntSD Test"
git -C "$SRC" config user.email "avntsd-test@example.invalid"
git -C "$SRC" add src
git -C "$SRC" commit -q -m "partial scan fixture"
git clone -q --bare "$SRC" "$BARE"
git -C "$BARE" config uploadpack.allowFilter true
git -C "$BARE" config uploadpack.allowAnySHA1InWant true

java -cp "$ROOT/build/classes" com.avntsd.cli.Main scan-git "$BARE" --rules "$TMP/rules" --format json > "$TMP/report.json"
python3 - "$TMP/report.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
g=r['gitScan']
assert g['cloneMode']=='PARTIAL_CLONE_BLOB_NONE_NO_CHECKOUT', g
assert g['filter']=='blob:none'
assert g['sourceCandidates']==3 and g['sourceFilesSelected']==3
assert g['headersMaterialized']==1, g
assert g['worktreeRetained'] is False
assert g['unscannedSourceFiles']==0
assert g['analysisState']=='PARTIAL_WITH_WARNINGS', g
assert g['frontendDiagnosticWarnings'] >= 1, g
assert any(d['code']=='C013' for d in r['diagnostics']), r['diagnostics']
s=r['crossTuMemorySsa']
assert s['state']=='INTEGRATED_CROSS_TU_POINTER_EFFECTS', s
f=next(item for item in r['findings'] if item['function']=='git_target')
assert f['status']=='VERIFIED', f
print('PASS Git blob:none intake, shared Cross-TU analysis and explicit partial-coverage diagnostics')
PY

# Retained mode is an explicit debugging option and exposes the exact checkout path.
java -cp "$ROOT/build/classes" com.avntsd.cli.Main scan-git "$BARE" --rules "$TMP/rules" --keep-worktree --format json > "$TMP/retained.json"
WORKTREE="$(python3 - "$TMP/retained.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))['gitScan']
assert r['worktreeRetained'] is True
print(r['worktree'])
PY
)"
test -d "$WORKTREE/src"
rm -rf "$(dirname "$WORKTREE")"
echo "PASS explicit Git worktree retention and cleanup"

# Strict mode must fail on incomplete frontend coverage rather than treating a warning as a clean scan.
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main scan-git "$BARE" --rules "$TMP/rules" --strict --format json > "$TMP/strict.json"
STRICT_RC=$?
set -e
[ "$STRICT_RC" -eq 1 ]
python3 - "$TMP/strict.json" <<'PYSTRICT'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
assert r['gitScan']['analysisState']=='PARTIAL_WITH_WARNINGS'
assert any(d['code']=='C013' for d in r['diagnostics'])
print('PASS strict Git scan rejects unsupported frontend paths while preserving JSON evidence')
PYSTRICT

# SARIF must preserve frontend and analyzer diagnostics even when analyzer input is invalid.
printf 'not a valid avntSD rule\n' > "$TMP/rules/invalid.rule"
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main scan-git "$BARE" --rules "$TMP/rules/invalid.rule" --format sarif > "$TMP/invalid.sarif"
INVALID_RC=$?
set -e
[ "$INVALID_RC" -eq 3 ]
python3 - "$TMP/invalid.sarif" <<'PYSARIF'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
inv=r['runs'][0]['invocations'][0]
assert inv['executionSuccessful'] is False, inv
notes=inv.get('toolExecutionNotifications',[])
assert any(x['level']=='error' for x in notes), notes
assert any(x['level']=='warning' for x in notes), notes
print('PASS SARIF preserves frontend warnings and analyzer errors on failed scans')
PYSARIF
