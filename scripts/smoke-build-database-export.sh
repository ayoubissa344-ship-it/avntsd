#!/bin/sh
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
BUILD="$TMP/build"
mkdir -p "$BUILD"
cat > "$BUILD/build.ninja" <<'NINJA'
rule cxx
  command = clang++ -c $in -o $out
rule cc
  command = clang -c $in -o $out
build one.o: cxx one.cpp
build two.o: cc two.c
NINJA
"$ROOT/scripts/export-build-database.sh" "$BUILD" "$TMP/out/compile_commands.json" > "$TMP/export.log"
python3 - "$TMP/out/compile_commands.json" <<'PY'
import json,sys
rows=json.load(open(sys.argv[1],encoding='utf-8'))
assert len(rows)==2, rows
assert {r['file'] for r in rows}=={'one.cpp','two.c'}, rows
assert all(r.get('command') or r.get('arguments') for r in rows)
print('PASS Ninja compdb export and validation')
PY
# Existing GN-exported compile_commands.json is validated and preserved.
cat > "$BUILD/compile_commands.json" <<'JSON'
[{"directory":"/tmp/build","arguments":["clang++","-c","generated.cpp"],"file":"generated.cpp"}]
JSON
"$ROOT/scripts/export-build-database.sh" "$BUILD" "$TMP/gn/compile_commands.json" > "$TMP/gn.log"
python3 - "$TMP/gn/compile_commands.json" <<'PY'
import json,sys
rows=json.load(open(sys.argv[1],encoding='utf-8'))
assert len(rows)==1 and rows[0]['file']=='generated.cpp', rows
print('PASS existing GN compilation database validation')
PY
# Malformed input must fail closed.
printf '{bad json' > "$BUILD/compile_commands.json"
if "$ROOT/scripts/export-build-database.sh" "$BUILD" "$TMP/bad.json" >/dev/null 2>&1; then
  echo 'FAIL malformed compilation database was accepted' >&2; exit 1
fi
echo 'PASS malformed compilation database rejection'
