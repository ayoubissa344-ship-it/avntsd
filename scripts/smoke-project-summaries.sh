#!/bin/sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
mkdir -p "$ROOT/build/contracts"
"$ROOT/scripts/javac.sh" --release 21 -encoding UTF-8 -cp "$ROOT/build/classes" -d "$ROOT/build/contracts" "$ROOT/src/test/java/com/avntsd/contracts/analysis/ProjectSummaryContract.java"
java -cp "$ROOT/build/classes:$ROOT/build/contracts" com.avntsd.contracts.analysis.ProjectSummaryContract
TMP="$(mktemp -d "${TMPDIR:-/tmp}/avntsd-project-summary.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/project"
cat > "$TMP/project/a.cpp" <<'SRC'
int transform(int value);
int caller(int input) { int intermediate = transform(input); return intermediate + 3; }
SRC
cat > "$TMP/project/b.cpp" <<'SRC'
int transform(int value) { return value + 5; }
SRC
clang++ -std=c++17 -c "$TMP/project/a.cpp" -o "$TMP/a.o"
clang++ -std=c++17 -c "$TMP/project/b.cpp" -o "$TMP/b.o"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main interprocedural "$TMP/project" --format json > "$TMP/scalar.json"
python3 - "$TMP/scalar.json" <<'PY'
import json,sys
root=json.load(open(sys.argv[1]))
assert root['schema']=='avntsd-interprocedural/6'
rows=[f for module in root['modules'] for f in module['functions'].values()]
caller=next(f for f in rows if f['name']=='caller')
assert caller['summary']['status']=='AVAILABLE', caller['summary']
assert caller['summary']['scope']=='PROJECT', caller['summary']
assert caller['summary']['returnExpression'], caller['summary']
print('PASS: scalar summaries substitute a unique callee defined in another translation unit')
PY
rm -rf "$TMP/project/.avntsd"
cat > "$TMP/project/memory_a.cpp" <<'SRC'
int touch(int *pointer);
int memory_caller(int *p) { int result = touch(p); return result; }
SRC
cat > "$TMP/project/memory_b.cpp" <<'SRC'
int touch(int *pointer) { *pointer = 7; return 0; }
SRC
clang++ -std=c++17 -c "$TMP/project/memory_a.cpp" -o "$TMP/ma.o"
clang++ -std=c++17 -c "$TMP/project/memory_b.cpp" -o "$TMP/mb.o"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main interprocedural "$TMP/project" --format json > "$TMP/memory.json"
python3 - "$TMP/memory.json" <<'PY'
import json,sys
root=json.load(open(sys.argv[1]))
rows=[f for module in root['modules'] for f in module['functions'].values()]
caller=next(f for f in rows if f['name']=='memory_caller')
assert caller['memoryEffects']['scope'] in ('PROJECT','COMPLETE_MAY_EFFECTS'), caller['memoryEffects']
assert any(x.startswith('p:WRITE') for x in caller['memoryEffects']['effects']), caller['memoryEffects']
print('PASS: pointer write effects propagate across translation units')
PY
