#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CLANG_BIN="${CLANGXX:-clang++}"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh"; fi
TMP="$(mktemp -d "${TMPDIR:-/tmp}/avntsd compile db.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/project/src" "$TMP/project/include" "$TMP/project/include dir" "$TMP/project/build"
printf '#define BUILD_VALUE 7\n' > "$TMP/project/include/config.h"
printf '#define BUILD_VALUE 9\n' > "$TMP/project/include dir/config.h"
cat > "$TMP/project/src/args.cpp" <<'SRC'
#include "config.h"
int from_arguments() { return BUILD_VALUE; }
SRC
cat > "$TMP/project/src/command.cpp" <<'SRC'
#include "config.h"
int from_command() { return BUILD_VALUE; }
SRC
python3 - "$TMP/project" "$CLANG_BIN" <<'PY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]).resolve(); clang=sys.argv[2]; build=root/'build'
entries=[
 {"directory":str(build),"file":"../src/args.cpp","arguments":[clang,"-std","c++17","-I../include","-c","../src/args.cpp","-o","args.o"]},
 {"directory":str(build),"file":"../src/command.cpp","command":f'{clang} -std=c++17 -I "../include dir" -c ../src/command.cpp -o command.o'},
]
(build/'compile_commands.json').write_text(json.dumps(entries),encoding='utf-8')
PY
java -cp "$ROOT/build/classes" com.avntsd.cli.Main inspect "$TMP/project" --compile-commands build/compile_commands.json --clang "$CLANG_BIN" --format json > "$TMP/report.json"
python3 - "$TMP/project" "$TMP/report.json" <<'PY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]); report=json.loads(pathlib.Path(sys.argv[2]).read_text())
irs=list((root/'.avntsd/ir').glob('*.avir.json'))
assert len(irs)==2, f'expected 2 IR modules, got {len(irs)}'
text='\n'.join(p.read_text() for p in irs)
assert 'from_arguments' in text and 'from_command' in text
assert str((root/'src/args.cpp').resolve()) in text
print('PASS: arguments[] and command entries, relative directory/file/include paths, quoted include path, two TUs')
PY
# Invalid database must fail closed and explain the schema error.
printf '{"not":"an array"}\n' > "$TMP/project/build/bad.json"
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main inspect "$TMP/project" --compile-commands build/bad.json --clang "$CLANG_BIN" > "$TMP/bad.out" 2> "$TMP/bad.err"
STATUS=$?
set -e
[ "$STATUS" -eq 4 ]
grep -q 'root must be a JSON array' "$TMP/bad.err"
echo 'PASS: malformed database rejected without fallback scanning'
# Empty argument arrays must be rejected as input errors, not crash with an internal exception.
python3 - "$TMP/project" <<'PYEMPTY'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]).resolve()
(root/'build'/'empty-arguments.json').write_text(json.dumps([{
  "directory":str(root/'build'), "file":"../src/args.cpp", "arguments":[]
}]),encoding='utf-8')
PYEMPTY
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main inspect "$TMP/project" --compile-commands build/empty-arguments.json --clang "$CLANG_BIN" > "$TMP/empty.out" 2> "$TMP/empty.err"
EMPTY_RC=$?
set -e
[ "$EMPTY_RC" -eq 4 ]
grep -q 'requires a non-empty compiler executable' "$TMP/empty.err"
if grep -q 'internal error' "$TMP/empty.err"; then echo 'FAIL empty compiler arguments reached an internal exception' >&2; exit 1; fi
echo 'PASS: empty compile-command executable rejected as a bounded input error'
python3 - "$TMP/project" <<'PYBLANK'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]).resolve()
(root/'build'/'blank-executable.json').write_text(json.dumps([{
  "directory":str(root/'build'), "file":"../src/args.cpp", "arguments":[""]
}]),encoding='utf-8')
PYBLANK
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main inspect "$TMP/project" --compile-commands build/blank-executable.json --clang "$CLANG_BIN" > "$TMP/blank.out" 2> "$TMP/blank.err"
BLANK_RC=$?
set -e
[ "$BLANK_RC" -eq 4 ]
grep -q 'requires a non-empty compiler executable' "$TMP/blank.err"
if grep -q 'internal error' "$TMP/blank.err"; then echo 'FAIL blank compiler executable reached an internal exception' >&2; exit 1; fi
echo 'PASS: blank compiler executable rejected as a bounded input error'
# A source listed twice with different commands is ambiguous for the current one-IR-per-TU model.
python3 - "$TMP/project" "$CLANG_BIN" <<'PY2'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]); db=root/'build/duplicate.json'; clang=sys.argv[2]
row={"directory":str(root/'build'),"file":"../src/args.cpp","arguments":[clang,"-I../include","-c","../src/args.cpp"]}
db.write_text(json.dumps([row,row]),encoding='utf-8')
PY2
set +e
java -cp "$ROOT/build/classes" com.avntsd.cli.Main inspect "$TMP/project" --compile-commands build/duplicate.json --clang "$CLANG_BIN" > "$TMP/duplicate.out" 2> "$TMP/duplicate.err"
STATUS=$?
set -e
[ "$STATUS" -eq 4 ]
grep -q 'multiple compile commands target the same translation unit' "$TMP/duplicate.err"
echo 'PASS: duplicate translation-unit configurations rejected explicitly'

# Unsupported standards must be rejected rather than silently downgraded to C++17.
python3 - "$TMP/project" "$CLANG_BIN" <<'PY3'
import json, pathlib, sys
root=pathlib.Path(sys.argv[1]).resolve(); clang=sys.argv[2]
row={"directory":str(root/'build'),"file":"../src/args.cpp","arguments":[clang,"-std","c++20","-I../include","-c","../src/args.cpp"]}
(root/'build'/'cxx20.json').write_text(json.dumps([row]),encoding='utf-8')
PY3
mkdir -p "$TMP/project/rules"
printf 'RULE STANDARD_CHECK\nFUNCTION: from_arguments\nREQUIRE: result == 7\nVIOLATION: V\n' > "$TMP/project/rules/check.rule"
java -cp "$ROOT/build/classes" com.avntsd.cli.Main pipeline "$TMP/project" --repository-root "$ROOT" --execute --rules "$TMP/project/rules" --compile-commands build/cxx20.json --clang "$CLANG_BIN" --format json > "$TMP/cxx20.json"
python3 - "$TMP/cxx20.json" "$TMP/project" <<'PY4'
import json, pathlib, sys
r=json.load(open(sys.argv[1],encoding='utf-8')); project=pathlib.Path(sys.argv[2])
diags=r['engineExecution']['frontendDiagnostics']
assert any(d['code']=='C009' and 'supports only -std=c++17' in d['message'] for d in diags), diags
assert r['engineExecution']['state']=='NO_ANALYZABLE_IR', r['engineExecution']
assert r['engineExecution']['diagnosticErrors'] >= 1, r['engineExecution']
assert r['diagnostics'] == diags, (r.get('diagnostics'), diags)
assert r['coverage']['diagnosticErrors'] >= 1, r['coverage']
assert r['coverage']['frontendDiagnostics'] >= 1, r['coverage']
assert not list((project/'.avntsd/ir').glob('*.avir.json')) if (project/'.avntsd/ir').exists() else True
print('PASS unsupported C++20 compile configuration rejected without C++17 downgrade')
PY4
