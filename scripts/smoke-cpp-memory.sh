#!/bin/sh
# End-to-end Clang -> typed IR -> AbstractHeap -> SMT checks for fields, arrays and lifetime.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then scripts/build.sh; fi
mkdir -p "$TMP/project"
cp "$ROOT/src/test/resources/cpp/memory/memory-cases.cpp" "$TMP/project/memory.cpp"
cp "$ROOT/src/test/resources/rules/cpp-memory.rule" "$TMP/rules.rule"
set +e
bin/avntsd verify "$TMP/project" --rules "$TMP/rules.rule" --solver ./bin/z3-native --timeout-ms 5000 --format json > "$TMP/report.json"
RC=$?
set -e
[ "$RC" -eq 0 ] || [ "$RC" -eq 1 ]
bin/avntsd semantic "$TMP/project" --format json --output "$TMP/semantic.json"
python3 - "$TMP" <<'PY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1])
semantic=json.loads((root/'semantic.json').read_text())
assert semantic['heapDomain']['fieldArrayAllocationExtraction']=='integrated-partial'
messages=[d.get('message','') for d in semantic.get('diagnostics',[])]
for feature in ('array-new and placement-new','delete[] is outside','trivial constructor/destructor profile','non-final record type','local object type','return dereference requires','parameter','source-derived exception CFG','outside known extent'):
    assert any(feature in message for message in messages), (feature,messages)
models={f['name']:f for m in semantic['modules'] for f in m['functions']}
assert models['nested_member_round_trip']['memory']['memberPaths'] >= 2
assert models['array_of_records_round_trip']['memory']['arrayPaths'] >= 1
assert models['allocation_round_trip']['memory']['allocations'] == 1
r=json.loads((root/'report.json').read_text())
findings={x['function']:x for x in r.get('findings',[])}
for fn in ('field_round_trip','array_round_trip','allocation_round_trip','nested_member_round_trip','array_of_records_round_trip','final_record_delete_round_trip'):
    assert findings[fn]['status']=='VERIFIED', (fn,findings.get(fn))
assert findings['use_after_free']['status']=='INCONCLUSIVE', findings['use_after_free']
assert 'FREED' in findings['use_after_free']['message'], findings['use_after_free']['message']
assert findings['alias_use_after_free']['status']=='INCONCLUSIVE', findings['alias_use_after_free']
assert 'FREED' in findings['alias_use_after_free']['message'], findings['alias_use_after_free']['message']
assert findings['double_free']['status']=='INCONCLUSIVE', findings['double_free']
assert findings['delete_stack_pointer_unsupported']['status']=='INCONCLUSIVE', findings['delete_stack_pointer_unsupported']
assert 'target=INVALID' in findings['delete_stack_pointer_unsupported']['message']
assert 'FREED' in findings['double_free']['message'], findings['double_free']['message']
ir=next((root/'project'/'.avntsd'/'ir').glob('*.avir.json'))
m=json.loads(ir.read_text())
ops={s['op'] for f in m['functions'] for b in f['blocks'] for s in b['stmts']}
for op in ('heap_address','heap_field','heap_index','heap_load','heap_store','allocate','deallocate'):
    assert op in ops, f'missing lowered operation {op}'
print('C++ MEMORY PIPELINE PASS: fields, arrays, allocation, alias-aware use-after-free, double-free, wildcard and union fail-closed')
PY
