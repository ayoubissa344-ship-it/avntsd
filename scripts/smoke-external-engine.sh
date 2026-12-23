#!/bin/sh
# Contract tests for the optional CBMC process adapter using deterministic fixtures.
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
[ "${AVNTSD_SKIP_BUILD:-0}" = 1 ] || scripts/build.sh
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
SOURCE="$TMP/sample.cpp"
SOURCE2="$TMP/other.cpp"
printf '%s\n' 'int main() { int x = 1; return x; }' > "$SOURCE"
printf '%s\n' 'int helper() { return 1; }' > "$SOURCE2"
mkdir -p "$TMP/include"

cat > "$TMP/cbmc-safe" <<'MOCK'
#!/bin/sh
printf '%s\n' '[{"program":"cbmc"},{"cProverStatus":"success"},{"result":[{"property":"main.assertion.1","description":"bounded property","status":"SUCCESS","sourceLocation":{"file":"sample.cpp","line":"1"}}]}]'
printf '%s\n' "$*" > "$CBMC_ARGS_LOG"
MOCK
cat > "$TMP/cbmc-unsafe" <<'MOCK'
#!/bin/sh
printf '%s\n' '[{"program":"cbmc"},{"cProverStatus":"failure"},{"result":[{"property":"main.pointer_dereference.1","description":"invalid pointer dereference","status":"FAILURE","trace":[{"step":1}]}]}]'
exit 10
MOCK
cat > "$TMP/cbmc-unknown" <<'MOCK'
#!/bin/sh
printf '%s\n' '[{"program":"cbmc"},{"cProverStatus":"inconclusive"},{"result":[{"property":"main.unwind.1","description":"unwinding assertion","status":"UNKNOWN"}]}]'
MOCK
cat > "$TMP/cbmc-timeout" <<'MOCK'
#!/bin/sh
sleep 3
printf '%s\n' '[{"cProverStatus":"success"},{"result":[{"property":"p","description":"p","status":"SUCCESS"}]}]'
MOCK
chmod +x "$TMP"/cbmc-*

CBMC_ARGS_LOG="$TMP/args.log" "$ROOT/bin/avntsd" verify-cbmc "$SOURCE" "$SOURCE2" --cbmc "$TMP/cbmc-safe" --include "$TMP/include" --define FEATURE=1 --function main --unwind 6 --unwindset main.0:3 --format json > "$TMP/safe.json"
grep -q -- "--memory-leak-check" "$TMP/args.log"
grep -q -- "--unwindset main.0:3" "$TMP/args.log"
grep -q -- "-DFEATURE=1" "$TMP/args.log"
python3 - "$TMP/safe.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['verdict']=='VERIFIED'
assert r['engine']=='CBMC' and r['properties'][0]['status']=='SUCCESS'
assert len(r['sourceSha256'])==2 and all(len(v)==64 for v in r['sourceSha256'].values())
PY

set +e
"$ROOT/bin/avntsd" verify-cbmc "$SOURCE" --cbmc "$TMP/cbmc-unsafe" --format json > "$TMP/unsafe.json"
rc=$?
set -e
[ "$rc" -eq 1 ]
python3 - "$TMP/unsafe.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['verdict']=='VIOLATION'
assert r['properties'][0]['status']=='FAILURE'
assert 'trace' in r['properties'][0]
PY

set +e
"$ROOT/bin/avntsd" verify-cbmc "$SOURCE" --cbmc "$TMP/cbmc-unknown" --format json > "$TMP/unknown.json"
rc=$?
set -e
[ "$rc" -eq 1 ]
python3 - "$TMP/unknown.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['verdict']=='INCONCLUSIVE'
PY

set +e
"$ROOT/bin/avntsd" verify-cbmc "$SOURCE" --cbmc "$TMP/cbmc-timeout" --timeout-ms 100 --format json > "$TMP/timeout.json"
rc=$?
set -e
[ "$rc" -eq 1 ]
python3 - "$TMP/timeout.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['verdict']=='INCONCLUSIVE' and r['exitCode']==-1
PY

"$ROOT/bin/avntsd" engines --format json > "$TMP/engines.json"
python3 - "$TMP/engines.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1]))
assert r['schema']=='avntsd-engines/1' and 'cbmc' in r['engines']
PY
