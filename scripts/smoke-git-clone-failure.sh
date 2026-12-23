#!/bin/sh
set -eu
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
FAKE_BIN="$TMP/fake-bin"
mkdir -p "$FAKE_BIN" "$TMP/rules"
cat > "$FAKE_BIN/git" <<'GIT'
#!/bin/sh
printf "fatal: unable to access '%s/': Could not resolve host: example.invalid\\n" "$V8_REMOTE" >&2
exit 128
GIT
chmod +x "$FAKE_BIN/git"
cat > "$TMP/rules/connectivity.rule" <<'RULE'
RULE ConnectivitySmoke
FUNCTION: never_called
REQUIRE: result == 0
VIOLATION: SHOULD_NOT_RUN
RULE
REMOTE='https://test-user:test-token@example.invalid/v8/v8.git'
set +e
PATH="$FAKE_BIN:$PATH" V8_REMOTE="$REMOTE" java -cp "$ROOT/build/classes" \
  com.avntsd.cli.Main scan-git "$REMOTE" --rules "$TMP/rules" --format json \
  >"$TMP/stdout" 2>"$TMP/stderr"
STATUS=$?
set -e
if [ "$STATUS" -ne 4 ]; then
  echo "FAIL expected exit 4 for clone I/O failure, got $STATUS" >&2
  cat "$TMP/stderr" >&2
  exit 1
fi
grep -Fq 'Git clone failed (128)' "$TMP/stderr"
grep -Fq 'Could not resolve host: example.invalid' "$TMP/stderr"
if grep -Fq 'Git query failed' "$TMP/stderr"; then
  echo 'FAIL clone failure was masked by a follow-up Git query' >&2
  exit 1
fi
if grep -Fq 'test-token' "$TMP/stderr"; then
  echo 'FAIL remote credentials leaked into diagnostics' >&2
  exit 1
fi
[ ! -s "$TMP/stdout" ]
echo 'PASS clone failure is reported directly; no missing-repository follow-up; remote credentials redacted'
