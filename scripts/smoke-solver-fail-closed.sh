#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
mkdir -p "$TMP/bin"
cat > "$TMP/bin/z3-unknown" <<'SH'
#!/bin/sh
if [ "${1:-}" = "-version" ]; then echo 'Z3 version test-unknown'; exit 0; fi
cat >/dev/null
echo unknown
SH
cat > "$TMP/bin/z3-timeout" <<'SH'
#!/bin/sh
if [ "${1:-}" = "-version" ]; then echo 'Z3 version test-timeout'; exit 0; fi
cat >/dev/null
sleep 5
SH
cat > "$TMP/bin/z3-flood" <<'SH'
#!/bin/sh
if [ "${1:-}" = "-version" ]; then echo 'Z3 version test-flood'; exit 0; fi
cat >/dev/null
head -c 10000000 /dev/zero
SH
chmod +x "$TMP/bin/"z3-*
for mode in unknown timeout flood; do
  case "$mode" in
    unknown) solver="$TMP/bin/z3-unknown"; timeout=1000 ;;
    timeout) solver="$TMP/bin/z3-timeout"; timeout=100 ;;
    flood) solver="$TMP/bin/z3-flood"; timeout=2000 ;;
  esac
  set +e
  "$ROOT/bin/avntsd" verify "$ROOT/examples/symbolic-baseline" --solver "$solver" --timeout-ms "$timeout" --format json >"$TMP/$mode.json" 2>"$TMP/$mode.err"
  status=$?
  set -e
  [ "$status" -eq 0 ] || { cat "$TMP/$mode.err" >&2; echo "FAIL verify exited $status for $mode" >&2; exit 1; }
  python3 - "$TMP/$mode.json" "$mode" <<'PY'
import json,sys
r=json.load(open(sys.argv[1],encoding='utf-8'))
findings=r.get('findings',[])
assert findings, r
assert all(f.get('status') == 'INCONCLUSIVE' for f in findings), (sys.argv[2],[(f.get('ruleId'),f.get('status')) for f in findings])
print('PASS solver',sys.argv[2],': all verification results remain INCONCLUSIVE')
PY
done
