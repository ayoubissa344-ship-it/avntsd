#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
cp "$ROOT/examples/cpp-demo/loop-increment.cpp" "$TMP/loop.cpp"
cd "$ROOT"
bin/avntsd analyze "$TMP" --rules examples/cpp-demo/rules/demo.rule --format json > "$TMP/report.json"
python3 - "$TMP" <<'PY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1])
irs=list((root/'.avntsd'/'ir').glob('*.avir.json'))
assert len(irs)==1, f'expected one IR module, got {irs}'
m=json.loads(irs[0].read_text())
f=m['functions'][0]
blocks={b['id']:b for b in f['blocks']}
assert f['name']=='increment_to_limit'
# Require a real back-edge in the generated CFG.
seen=set(); active=set(); cycle=False
def walk(bid):
 global cycle
 if bid in active:
  cycle=True; return
 if bid in seen:return
 seen.add(bid); active.add(bid)
 t=blocks[bid]['term']
 targets=[t['target']] if t['kind']=='goto' else ([t['then'],t['else']] if t['kind']=='branch' else [])
 for x in targets: walk(x)
 active.remove(bid)
walk(f['entry'])
assert cycle, 'while loop was not lowered as a CFG cycle'
print('LOOP FRONTEND PASS: while lowered to a cyclic CFG')
PY
# Also require a for-loop to lower into a real cyclic CFG and preserve its update.
cat > "$TMP/for-loop.cpp" <<'CPP'
int sum_to_n(int n) { int s = 0; for (int i = 0; i < n; i++) { s = s + i; } return s; }
CPP
mkdir -p "$TMP/for-project"
cp "$TMP/for-loop.cpp" "$TMP/for-project/for-loop.cpp"
bin/avntsd analyze "$TMP/for-project" --rules examples/cpp-demo/rules/demo.rule --format json > "$TMP/for-report.json" || rc=$?
python3 - "$TMP/for-project" <<'PY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1])
irs=list((root/'.avntsd'/'ir').glob('*.avir.json'))
assert len(irs)==1, f'expected one for-loop IR module, got {irs}'
m=json.loads(irs[0].read_text()); f=next(x for x in m['functions'] if x['name']=='sum_to_n')
blocks={b['id']:b for b in f['blocks']}
seen=set(); active=set(); cycle=False
def walk(bid):
 global cycle
 if bid in active: cycle=True; return
 if bid in seen:return
 seen.add(bid); active.add(bid)
 t=blocks[bid]['term']; targets=[t['target']] if t['kind']=='goto' else ([t['then'],t['else']] if t['kind']=='branch' else [])
 for x in targets: walk(x)
 active.remove(bid)
walk(f['entry'])
assert cycle, 'for loop was not lowered to a cyclic CFG'
updates=[s for b in blocks.values() for s in b['stmts'] if s.get('var')=='i']
assert any(s.get('expr')=='i + 1' for s in updates), 'for-loop increment was not preserved'
print('FOR FRONTEND PASS: init, condition, increment and back-edge lowered')
PY
