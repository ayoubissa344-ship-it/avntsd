#!/bin/sh
set -eu
D="$(cd "$(dirname "$0")/.." && pwd)"
"$D/scripts/build.sh" >/dev/null
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/project/src"
printf 'int f(void) { return 1; }\n' > "$TMP/project/src/a.c"
printf '[{"directory":"%s","file":"%s","arguments":["clang","-c","%s"]}]\n' "$TMP/project" "$TMP/project/src/a.c" "$TMP/project/src/a.c" > "$TMP/project/compile_commands.json"
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$TMP/project" --repository-root "$D" --format json > "$TMP/report.json"
python3 - "$TMP/report.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['schema']=='avntsd-project-pipeline/1'
assert r['mode']=='PLAN_ONLY'
assert r['catalogIntegrity']=='VALID'
assert r['scheduler']['componentCount'] > 0
assert r['coverage']['sourceFilesDiscovered']==1
assert r['coverage']['c17Candidates']==1
assert r['coverage']['filesAnalyzed']==0
assert r['cveEvaluation']['state']=='INTAKE_ONLY'
assert r['crossTuMemorySsa']['state']=='NOT_RUN_PLAN_ONLY'
assert r['crossTuMemorySsa']['scanStateApplied'] is False
assert r['crossTuMemorySsa']['memorySsaIntegrated'] is False
assert r['engineExecution']['state']=='NOT_INTEGRATED'
assert len(r['evidenceGraph']['nodes']) >= r['scheduler']['componentCount']
print('PASS project pipeline plan, scheduler, model, evidence, coverage and CVE admission boundary')
PY

# Execute the existing analyzer through the same project pipeline and verify finding-level evidence.
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$D/examples/demo" --repository-root "$D" --execute --rules "$D/examples/demo/rules" --format json > "$TMP/execution.json"
python3 - "$TMP/execution.json" <<'PYEXEC'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['schema']=='avntsd-project-pipeline/1'
assert r['mode']=='EXECUTE'
assert r['engineExecution']['state']=='ANALYZED'
assert r['coverage']['irModulesAnalyzed'] == 1
assert r['coverage']['findingsProduced'] == 9
assert len(r['findings']) == 9
assert any(n.get('type')=='finding' for n in r['evidenceGraph']['nodes'])
assert any(e.get('relation')=='DERIVED_FROM' for e in r['evidenceGraph']['edges'])
assert any(e.get('relation')=='LOCATED_IN_SOURCE' for e in r['evidenceGraph']['edges'])
assert r['engineExecution']['crossTuTransfer']=='CROSS_TU_MEMORY_EFFECTS_INTEGRATED_WITH_FAIL_CLOSED_GATES'
assert r['crossTuIdentity']['state']=='IDENTITY_FOUNDATION_INTEGRATED'
assert len(r['crossTuIdentity']['translationUnits']) == 1
assert all(not x['crossTuMergeEligible'] for x in r['crossTuIdentity']['translationUnits'])
assert r['crossTuMemorySummaries']['state']=='BLOCKED_BY_MISSING_BUILD_METADATA'
assert r['crossTuMemorySummaries']['scanStateApplied'] is True
print('PASS pipeline analyzer execution, findings, evidence graph, identity inventory and bounded coverage')
PYEXEC

# Exercise source-to-IR generation and analysis, not only authored IR.
mkdir -p "$TMP/source-project/src" "$TMP/source-project/rules"
printf 'int safe_abs(int x) { if (x < 0) return -x; return x; }\n' > "$TMP/source-project/src/a.cpp"
printf 'RULE SAFE_ABS\nFUNCTION: safe_abs\nREQUIRE: result >= 0\nVIOLATION: V\n' > "$TMP/source-project/rules/a.rule"
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$TMP/source-project" --repository-root "$D" --execute --rules "$TMP/source-project/rules" --format json > "$TMP/source-execution.json"
python3 - "$TMP/source-execution.json" <<'PYSOURCE'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['mode']=='EXECUTE'
assert r['engineExecution']['state']=='ANALYZED'
assert r['coverage']['irModulesAnalyzed']==1
assert r['coverage']['findingsProduced']==1
assert r['scheduler']['dispatchState']=='PARTIAL_INTEGRATION'
assert r['engineExecution']['crossTuTransfer']=='CROSS_TU_MEMORY_EFFECTS_INTEGRATED_WITH_FAIL_CLOSED_GATES'
assert r['crossTuIdentity']['state']=='BUILD_METADATA_INTEGRATED'
assert len(r['crossTuIdentity']['translationUnits']) == 1
assert r['crossTuIdentity']['translationUnits'][0]['crossTuMergeEligible'] is True
assert r['crossTuMemorySummaries']['state']=='BUILD_COMPATIBILITY_READY_NO_CROSS_TU_CALLS'
assert r['crossTuMemorySummaries']['scanStateApplied'] is True
print('PASS pipeline Clang source-to-IR execution, identity inventory and bounded coverage')
PYSOURCE

# Mixed authored-IR/source projects must analyze both inputs, and repeated runs
# must regenerate Clang IR when source content changes.
mkdir -p "$TMP/mixed-project/rules"
cp "$D/examples/demo/demo.avir.json" "$TMP/mixed-project/existing.avir.json"
printf 'int safe_abs(int x) { if (x < 0) return -x; return x; }\n' > "$TMP/mixed-project/mixed.cpp"
printf 'RULE MIXED_CPP_SOURCE\nFUNCTION: safe_abs\nREQUIRE: result >= 0\nVIOLATION: V\n' > "$TMP/mixed-project/rules/mixed.rule"
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$TMP/mixed-project" --repository-root "$D" --execute --rules "$TMP/mixed-project/rules" --format json > "$TMP/mixed-first.json"
python3 - "$TMP/mixed-first.json" <<'PYMIXED'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['engineExecution']['state']=='ANALYZED'
assert r['coverage']['irModulesAnalyzed']==2, r['coverage']
assert any(f.get('ruleId')=='MIXED_CPP_SOURCE' for f in r['findings']), r['findings']
print('PASS mixed authored-IR and C/C++ source inputs are both analyzed')
PYMIXED
find "$TMP/mixed-project/.avntsd/ir" -name '*.avir.json' -type f -exec sha256sum {} \; | awk '{print $1}' | sort > "$TMP/mixed-ir-before.sha256"
printf 'int safe_abs(int x) { if (x < 0) return -x - 1; return x; }\n' > "$TMP/mixed-project/mixed.cpp"
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$TMP/mixed-project" --repository-root "$D" --execute --rules "$TMP/mixed-project/rules" --format json > "$TMP/mixed-second.json"
find "$TMP/mixed-project/.avntsd/ir" -name '*.avir.json' -type f -exec sha256sum {} \; | awk '{print $1}' | sort > "$TMP/mixed-ir-after.sha256"
if cmp -s "$TMP/mixed-ir-before.sha256" "$TMP/mixed-ir-after.sha256"; then
  echo 'FAIL source change did not regenerate Clang IR' >&2
  exit 1
fi
python3 - "$TMP/mixed-second.json" <<'PYMIXED2'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['engineExecution']['state']=='ANALYZED'
assert r['coverage']['irModulesAnalyzed']==2, r['coverage']
assert any(f.get('ruleId')=='MIXED_CPP_SOURCE' for f in r['findings']), r['findings']
print('PASS repeated mixed-project execution regenerates IR after source changes')
PYMIXED2


# Unsupported functions must downgrade project coverage from clean to partial.
mkdir -p "$TMP/warn-project/rules"
printf 'int safe_value(void) { return 7; }\nint guarded(void) { try { return safe_value(); } catch (...) { return 0; } }\n' > "$TMP/warn-project/mixed.cpp"
printf 'RULE SAFE_VALUE\nFUNCTION: safe_value\nREQUIRE: result == 7\nVIOLATION: V\n' > "$TMP/warn-project/rules/safe.rule"
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$TMP/warn-project" --repository-root "$D" --execute --rules "$TMP/warn-project/rules" --format json > "$TMP/warn.json"
python3 - "$TMP/warn.json" <<'PYWARN'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['engineExecution']['state']=='PARTIAL_WITH_WARNINGS', r['engineExecution']
assert r['coverage']['coverageStatus']=='PARTIAL_WITH_WARNINGS', r['coverage']
assert r['coverage']['diagnosticWarnings'] >= 1, r['coverage']
assert any(d['code']=='C013' for d in r['diagnostics']), r['diagnostics']
assert r['coverage']['irModulesAnalyzed']==1, r['coverage']
print('PASS unsupported C++ exception function is visible and marks project coverage partial')
PYWARN

# A failed translation unit must not be hidden by another successfully analyzed unit.
mkdir -p "$TMP/error-project/rules"
printf 'int safe_unit(void) { return 9; }\n' > "$TMP/error-project/good.cpp"
printf 'int malformed( {\n' > "$TMP/error-project/bad.cpp"
printf 'RULE SAFE_UNIT\nFUNCTION: safe_unit\nREQUIRE: result == 9\nVIOLATION: V\n' > "$TMP/error-project/rules/safe.rule"
java -cp "$D/build/classes" com.avntsd.cli.Main pipeline "$TMP/error-project" --repository-root "$D" --execute --rules "$TMP/error-project/rules" --format json > "$TMP/error.json"
python3 - "$TMP/error.json" <<'PYERROR'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['engineExecution']['state']=='PARTIAL_WITH_ERRORS', r['engineExecution']
assert r['coverage']['coverageStatus']=='PARTIAL_WITH_ERRORS', r['coverage']
assert r['coverage']['diagnosticErrors'] >= 1, r['coverage']
assert any(d['severity']=='ERROR' and d['code']=='C003' for d in r['diagnostics']), r['diagnostics']
assert r['coverage']['irModulesAnalyzed']==1, r['coverage']
print('PASS failed C++ translation unit remains visible beside successful analysis')
PYERROR
