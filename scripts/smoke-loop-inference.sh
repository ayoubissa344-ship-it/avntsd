#!/bin/sh
set -eu
D="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$D/scripts/build.sh"; fi
mkdir -p "$D/build/test-classes"
JAVAC="$(command -v javac || printf '%s' "$D/scripts/javac.sh")"
"$JAVAC" --release 21 -encoding UTF-8 -cp "$D/build/classes" -d "$D/build/test-classes" \
  "$D/src/test/java/com/avntsd/contracts/analysis/LoopInvariantInferenceContract.java"
java -cp "$D/build/classes:$D/build/test-classes" com.avntsd.contracts.analysis.LoopInvariantInferenceContract
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
cat > "$TMP/loop.cpp" <<'CPP'
int count_to_limit() {
    int i = 0;
    while (i < 10) { i = i + 1; }
    return i;
}
CPP
"$D/bin/avntsd" semantic "$TMP" --format json --output "$TMP/semantic.json"
python3 - "$TMP/semantic.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
fn = next(f for m in report['modules'] for f in m['functions'] if f['name'] == 'count_to_limit')
candidates = fn['loopInvariantCandidates']
assert len(candidates) == 1, candidates
assert candidates[0]['candidate'] == 'i >= (0) && (0 >= (10) || i <= (10))'
assert candidates[0]['status'] == 'CANDIDATE_NOT_PROVED'
print('LOOP INVARIANT CLANG INTEGRATION PASS: candidate surfaced in semantic JSON')
PY
