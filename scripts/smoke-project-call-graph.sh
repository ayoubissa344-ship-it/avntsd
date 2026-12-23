#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CLANG_BIN="${CLANGXX:-clang++}"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
TMP="$(mktemp -d "${TMPDIR:-/tmp}/avntsd project graph.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/project"
cat > "$TMP/project/a.cpp" <<'SRC'
int helper(int x);
int caller(int x) { return helper(x); }
SRC
cat > "$TMP/project/b.cpp" <<'SRC'
int helper(int x) { return x + 1; }
SRC
"$CLANG_BIN" -std=c++17 -c "$TMP/project/a.cpp" -o "$TMP/a.o"
"$CLANG_BIN" -std=c++17 -c "$TMP/project/b.cpp" -o "$TMP/b.o"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main interprocedural "$TMP/project" --format json > "$TMP/report.json"
python3 - "$TMP/report.json" <<'PY'
import json,sys
root=json.load(open(sys.argv[1])); graph=root['projectCallGraph']
assert root['schema']=='avntsd-interprocedural/6'
assert graph['translationUnits']==2
caller=next(k for k in graph['edges'] if '::caller@' in k)
assert any('::helper@' in v for v in graph['edges'][caller]), graph['edges'][caller]
assert graph['unresolved'][caller]==[], graph['unresolved'][caller]
assert graph['ambiguous'][caller]==[], graph['ambiguous'][caller]
print('PASS: cross-translation-unit direct call resolves to unique definition')
PY
# Duplicate external symbol definitions must not be guessed; they remain ambiguous.
cat > "$TMP/project/c.cpp" <<'SRC'
int helper(int x) { return x - 1; }
SRC
"$CLANG_BIN" -std=c++17 -c "$TMP/project/c.cpp" -o "$TMP/c.o"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main interprocedural "$TMP/project" --format json > "$TMP/ambiguous.json"
python3 - "$TMP/ambiguous.json" <<'PY'
import json,sys
x=json.load(open(sys.argv[1]))['projectCallGraph']
caller=next(k for k in x['edges'] if '::caller@' in k)
assert any(value.startswith('helper candidates=') for value in x['ambiguous'][caller]), x['ambiguous'][caller]
assert not x['edges'][caller], x['edges'][caller]
print('PASS: duplicate function definitions are reported ambiguous, never guessed')
PY

# C++ overloads are retained and resolved by exact Clang-derived symbols through summaries.
rm -f "$TMP/project"/*.cpp
cat > "$TMP/project/overloads.cpp" <<'SRC'
namespace sample {
int pick(int x) { return x + 1; }
int pick(unsigned int x) { return static_cast<int>(x) + 2; }
int caller_int() { return pick(1); }
int caller_unsigned() { return pick(1u); }
}
SRC
"$CLANG_BIN" -std=c++17 -c "$TMP/project/overloads.cpp" -o "$TMP/overloads.o"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main interprocedural "$TMP/project" --format json > "$TMP/overloads.json"
python3 - "$TMP/overloads.json" <<'PY2'
import json,sys
root=json.load(open(sys.argv[1])); g=root['projectCallGraph']
assert len(g['definitions']['pick']) == 2, g['definitions']
callers=[k for k in g['edges'] if '::caller_int@' in k or '::caller_unsigned@' in k]
assert len(callers) == 2, g['edges']
int_targets=[]; unsigned_targets=[]
for caller in callers:
    edges=g['edges'][caller]
    assert len(edges)==1, (caller,edges)
    assert not g['ambiguous'][caller], g['ambiguous'][caller]
    assert not g['unresolved'][caller], g['unresolved'][caller]
    (int_targets if 'caller_int@' in caller else unsigned_targets).extend(edges)
assert int_targets != unsigned_targets, (int_targets,unsigned_targets)
module_functions=root['modules'][0]['functions']
for target in int_targets+unsigned_targets:
    symbol=target.rsplit('@',1)[1]
    assert module_functions[symbol]['summary']['status']=='AVAILABLE', module_functions[symbol]
print('PASS: overload-specific canonical symbols resolve calls and feed symbol-keyed scalar summaries')
PY2

# Same-named internal-linkage functions in separate TUs remain distinct.
cat > "$TMP/project/a.cpp" <<'SRC'
static int local_value(int x) { return x + 1; }
int call_a() { return local_value(1); }
SRC
cat > "$TMP/project/b.cpp" <<'SRC'
static int local_value(int x) { return x + 2; }
int call_b() { return local_value(2); }
SRC
java -cp "$ROOT/build/classes" com.avntsd.cli.Main interprocedural "$TMP/project" --format json > "$TMP/internal.json"
python3 - "$TMP/internal.json" <<'PY3'
import json,sys
g=json.load(open(sys.argv[1]))['projectCallGraph']
for caller in (k for k in g['edges'] if '::call_a@' in k or '::call_b@' in k):
    assert len(g['edges'][caller]) == 1, (caller,g['edges'][caller])
    assert not g['ambiguous'][caller], (caller,g['ambiguous'][caller])
    assert not g['unresolved'][caller], (caller,g['unresolved'][caller])
assert len([k for k in g['definitions'] if k == 'local_value']) == 1
assert len(g['definitions']['local_value']) == 2
print('PASS: same-named internal-linkage functions remain translation-unit local')
PY3
