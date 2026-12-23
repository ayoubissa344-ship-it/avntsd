#!/bin/sh
# End-to-end contract test for the integrated Clang -> typed IR -> memory -> SMT -> replay path.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then scripts/build.sh; fi

bin/avntsd semantic examples/semantic --format json --output "$TMP/semantic.json"
python3 - "$TMP/semantic.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
assert report['schema'] == 'avntsd-semantic/3'
assert report['heapDomain']['sourceExtraction'] == 'clang-local-object-member-array-trivial-allocation'
assert report['heapDomain']['fieldArrayAllocationExtraction'] == 'integrated-partial'
assert report['heapDomain']['updates']['singletonTarget'] == 'strong'
functions = {f['name']: f for m in report['modules'] for f in m['functions']}
store = functions['pointer_store']
assert store['returnType']['kind'] == 'integer' and store['returnType']['bits'] == 32 and store['returnType']['signed'] is True
assert store['pointsTo']['pointer'] == ['value']
assert any(fact['relation'] == 'MUST_ALIAS' for fact in store['aliases'])
assert store['memory']['stores'] == 1 and store['memory']['loads'] >= 1
external = functions['pointer_unknown']
assert external['pointsTo']['external'] == ['<unknown-location>']
assert functions['direct_local_write_alias']['memory']['loads'] >= 1
PY

set +e
bin/avntsd verify examples/semantic --rules examples/semantic/pointer.rule \
  --solver ./bin/z3-native --timeout-ms 3000 --format json --output "$TMP/pointer.json"
POINTER_RC=$?
set -e
[ "$POINTER_RC" -eq 0 ]
python3 - "$TMP/pointer.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
findings = {x['ruleId']: x for x in report.get('findings', [])}
assert findings['LocalPointerStoreIsVisible']['status'] == 'VERIFIED'
assert findings['DirectLocalWriteUpdatesAliasedMemory']['status'] == 'VERIFIED'
assert findings['ExternalPointerIsUnmodeled']['status'] == 'INCONCLUSIVE'
PY

set +e
bin/avntsd verify examples/semantic --rules examples/semantic/typed-calls.rule \
  --solver ./bin/z3-native --timeout-ms 3000 --format json --output "$TMP/calls.json"
CALLS_RC=$?
set -e
[ "$CALLS_RC" -eq 0 ]
python3 - "$TMP/calls.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
findings = {x['ruleId']: x for x in report.get('findings', [])}
assert findings['AcyclicTypedScalarCallIsSubstituted']['status'] == 'VERIFIED'
assert findings['BranchingTypedCalleeIsNotSummarized']['status'] == 'INCONCLUSIVE'
PY

set +e
bin/avntsd verify examples/integer-semantics --solver ./bin/z3-native --timeout-ms 1000 \
  --format json --output "$TMP/integer.json"
INTEGER_RC=$?
set -e
[ "$INTEGER_RC" -eq 1 ]
python3 - "$TMP/integer.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
findings = {x['ruleId']: x for x in report.get('findings', [])}
assert findings['SafeSignedIncrement']['status'] == 'VERIFIED'
assert findings['NarrowUnsignedConversion']['status'] == 'VERIFIED'
overflow = findings['SignedOverflowIsDetected']
assert overflow['classification'] == 'CPP_UNDEFINED_BEHAVIOR'
assert '#x7fffffff' in overflow['counterexampleModel']
negative = findings['NegativeModelReplaysWithSourceType']
assert negative['classification'] == 'SMT_COUNTEREXAMPLE'
assert '#xffffffff' in negative['counterexampleModel']
PY

cat > "$TMP/negative-model.rule" <<'RULE'
RULE NegativeModelReplayPreservesSourceType
FUNCTION: decrement
AT: return
WHEN: input == -1
REQUIRE: result >= input
VIOLATION: DecrementContract
SEVERITY: HIGH
CWE: CWE-682
DESCRIPTION: Replay must preserve the signed source parameter type.
RECOMMENDATION: Preserve source-width and signedness during replay.
RULE

set +e
bin/avntsd verify examples/integer-semantics --rules "$TMP/negative-model.rule" \
  --solver ./bin/z3-native --timeout-ms 1000 --format json --output "$TMP/negative-replay.json" \
  --replay --unsafe-allow-native-execution
NEGATIVE_REPLAY_RC=$?
set -e
[ "$NEGATIVE_REPLAY_RC" -eq 1 ]
python3 - "$TMP/negative-replay.json" <<'PY'
import json, sys
report = json.load(open(sys.argv[1], encoding='utf-8'))
replay = report['findings'][0]['nativeReplay']
assert replay['status'] == 'COUNTEREXAMPLE_REPRODUCED'
assert 'native execution violates' in replay['message']
assert replay['parameterTypes']['input']['spelling'] == 'int'
assert replay['parameterTypes']['input']['bits'] == 32
assert replay['parameterTypes']['input']['signed'] is True
assert 'int avntsd_arg_0' in replay['harness']
assert 'static_cast<int>(-1LL)' in replay['harness']
assert replay['executionMode'] == 'NATIVE_UNSANDBOXED'
PY

echo 'SEMANTIC CORE INTEGRATION: completed'
