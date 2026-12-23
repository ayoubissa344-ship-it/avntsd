#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/project"
# A sparse oversized translation unit must be rejected before Clang AST emission.
truncate -s 33554433 "$TMP/project/oversized.cpp"
set +e
"$ROOT/bin/avntsd" inspect "$TMP/project" --format json > "$TMP/report.json"
status=$?
set -e
[ "$status" -eq 3 ]
python3 - "$TMP/report.json" <<'PY'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
assert r['status']=='NO_ANALYZABLE_IR', r
assert any(d['code']=='C007' and 'source translation unit exceeds' in d['message'] for d in r['diagnostics']), r
print('PASS oversized source rejected before Clang AST generation; diagnostic preserved')
PY

# Use a controlled compiler wrapper to exercise AST and diagnostic-output caps.
cat > "$TMP/fakeclang" <<'CLANG'
#!/bin/sh
case " $* " in
  *" --version "*) echo 'clang version 17.0.0 test-wrapper'; exit 0 ;;
  *" -dumpmachine "*) echo 'x86_64-unknown-linux-gnu'; exit 0 ;;
  *" -dM "*)
    cat <<'MACROS'
#define __SIZEOF_POINTER__ 8
#define __SIZEOF_LONG__ 8
#define __SIZEOF_INT__ 4
#define __SIZEOF_SHORT__ 2
#define __SIZEOF_LONG_LONG__ 8
#define __SIZEOF_WCHAR_T__ 4
#define __WCHAR_TYPE__ int
MACROS
    exit 0
    ;;
esac
if [ "${FAKE_CLANG_MODE:-ast}" = "stderr" ]; then
  head -c 5242880 /dev/zero >&2
  printf '{"kind":"TranslationUnitDecl","inner":[]}'
  exit 0
fi
i=0
while [ "$i" -lt 10 ]; do
  head -c 8388608 /dev/zero
  i=$((i + 1))
  sleep 0.05
done
CLANG
chmod +x "$TMP/fakeclang"
printf 'int bounded(void) { return 1; }\n' > "$TMP/project/bounded.cpp"
set +e
"$ROOT/bin/avntsd" inspect "$TMP/project" --clang "$TMP/fakeclang" --format json > "$TMP/ast-limit.json"
ast_status=$?
FAKE_CLANG_MODE=stderr "$ROOT/bin/avntsd" inspect "$TMP/project" --clang "$TMP/fakeclang" --format json > "$TMP/stderr-limit.json"
stderr_status=$?
set -e
[ "$ast_status" -eq 3 ]
[ "$stderr_status" -eq 3 ]
python3 - "$TMP/ast-limit.json" "$TMP/stderr-limit.json" <<'PYLIMITS'
import json,sys
ast=json.load(open(sys.argv[1],encoding='utf-8'))
err=json.load(open(sys.argv[2],encoding='utf-8'))
assert any(d['code']=='C007' and 'AST output exceeded' in d['message'] for d in ast['diagnostics']), ast
assert any(d['code']=='C007' and 'diagnostic output exceeded' in d['message'] for d in err['diagnostics']), err
print('PASS Clang AST and diagnostic output caps stop oversized compiler output and preserve diagnostics')
PYLIMITS
