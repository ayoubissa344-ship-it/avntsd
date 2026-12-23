#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM

if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then sh "$ROOT/scripts/build.sh"; fi
"$ROOT/bin/avntsd" doctor --format json > "$TMP/doctor.json"
python3 - "$TMP/doctor.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding="utf-8"))
assert report["schema"] == "avntsd-doctor/1"
assert report["tool"] == "avntSD"
assert report["checks"]["java"]["ok"]
assert report["checks"]["clang"]["ok"]
print("DOCTOR JSON PASS")
PY

set +e
"$ROOT/bin/avntsd" scan "$ROOT/examples/demo" --format sarif --output "$TMP/scan.sarif"
SCAN_RC=$?
set -e
[ "$SCAN_RC" -eq 1 ]
python3 - "$TMP/scan.sarif" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding="utf-8"))
assert report["version"] == "2.1.0"
run = report["runs"][0]
assert run["tool"]["driver"]["name"] == "avntSD"
assert run["tool"]["driver"]["semanticVersion"] == "3.2.3"
summary = run["properties"]["avntsdSummary"]
assert summary == {"VIOLATION": 3, "POTENTIAL": 1, "VERIFIED": 4, "INCONCLUSIVE": 1}, summary
results = run["results"]
assert len(results) == 5, len(results)
assert {r["level"] for r in results} == {"error", "warning", "note"}
assert all(r.get("locations") for r in results)
rule = next(x for x in run["tool"]["driver"]["rules"] if x["id"] == "BuggyAbsNonNegative")
assert rule["properties"]["avntsdSeverity"] == "HIGH"
assert rule["properties"]["cwe"] == "CWE-682"
assert rule["helpUri"].endswith("/682.html")
assert all(r.get("properties", {}).get("avntsdStatus") != "VERIFIED" for r in results)
print("SCAN SARIF: 3.2.3, locations, severity and explicit uncertainty")
PY

# Invalid severity must be rejected, not silently normalized to a default.
python3 - "$ROOT/examples/demo/rules/demo.rule" "$TMP/invalid-severity.rule" <<'PY'
from pathlib import Path
import sys
text = Path(sys.argv[1]).read_text(encoding="utf-8")
text = text.replace("SEVERITY: HIGH", "SEVERITY: ROCKET")
Path(sys.argv[2]).write_text(text, encoding="utf-8")
PY
set +e
"$ROOT/bin/avntsd" validate-rule "$TMP/invalid-severity.rule" > "$TMP/invalid-severity.txt"
INVALID_RULE_RC=$?
set -e
[ "$INVALID_RULE_RC" -eq 3 ]
grep -q 'R011' "$TMP/invalid-severity.txt"

# IDs are unique across a rule set, including separate files.
mkdir -p "$TMP/duplicate-rules"
cp "$ROOT/examples/demo/rules/demo.rule" "$TMP/duplicate-rules/first.rule"
cp "$ROOT/examples/demo/rules/demo.rule" "$TMP/duplicate-rules/second.rule"
set +e
"$ROOT/bin/avntsd" scan "$ROOT/examples/demo" --rules "$TMP/duplicate-rules" --format json --output "$TMP/duplicate-rules.json"
DUPLICATE_RULE_RC=$?
set -e
[ "$DUPLICATE_RULE_RC" -eq 3 ]
python3 - "$TMP/duplicate-rules.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding="utf-8"))
assert report["status"] == "invalid_input"
assert any(d["code"] == "R015" for d in report["diagnostics"])
print("RULE VALIDATION PASS: severity validation and cross-file ID uniqueness")
PY

mkdir -p "$TMP/project" "$TMP/rules"
cp "$ROOT/examples/analysis/interprocedural-replay.cpp" "$TMP/project/replay.cpp"
cp "$ROOT/examples/analysis/rules/interprocedural.rule" "$TMP/rules/interprocedural.rule"
set +e
python3 - "$ROOT/bin/avntsd" "$TMP/project" "$TMP/rules" "$ROOT/bin/z3-native" "$TMP/verify.sarif" "$TMP/verify-output.txt" <<'PYRUN'
import os, signal, subprocess, sys
exe, project, rules, solver, report, output = sys.argv[1:]
cmd = [exe, 'verify', project, '--rules', rules, '--solver', solver, '--format', 'sarif',
       '--output', report, '--timeout-ms', '3000']
with open(output, 'w', encoding='utf-8') as log:
    p = subprocess.Popen(cmd, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)
    try:
        rc = p.wait(timeout=25)
    except subprocess.TimeoutExpired:
        os.killpg(p.pid, signal.SIGKILL)
        p.wait()
        rc = 124
print(open(output, encoding='utf-8').read(), end='')
raise SystemExit(rc)
PYRUN
VERIFY_RC=$?
set -e
[ "$VERIFY_RC" -eq 1 ]
python3 - "$TMP/verify.sarif" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding="utf-8"))
run = report["runs"][0]
summary = run["properties"]["avntsdSummary"]
assert summary["VIOLATION"] == 1, summary
assert summary["VERIFIED"] == 1, summary
assert len(run["results"]) == 1, run["results"]
result = run["results"][0]
assert result["properties"]["avntsdStatus"] == "VIOLATION"
assert "solverQueries" in result["properties"]
assert "counterexampleModel" in result["properties"]
assert result["properties"]["interproceduralSummary"] == "AVAILABLE"
assert result["properties"]["classification"] == "CPP_UNDEFINED_BEHAVIOR"
assert "#x80000000" in result["properties"]["counterexampleModel"]
assert any(q["phase"] == "SIGNED_OVERFLOW" for q in result["properties"]["solverQueries"])
print("VERIFY SARIF: typed interprocedural overflow evidence retained")
PY

echo "PRODUCT CLI PASS"
