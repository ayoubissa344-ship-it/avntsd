#!/bin/sh
# Regression checks for the 3.1.0 hardening fixes. Each block fails if its fix is reverted.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then sh "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"; [ -z "${UI_PID:-}" ] || kill "$UI_PID" 2>/dev/null || true' EXIT HUP INT TERM
export AVNTSD_CACHE_KEY_DIR="$TMP/keys"
RULE="$ROOT/src/test/resources/rules/cpp-memory.rule"
mkdir -p "$TMP/p"
printf '// caf\351 (Latin-1 byte)\nint add(int a, int b) { return a + b; }\n' > "$TMP/p/legacy.cpp"

# 1. Non-UTF-8 source must not abort the whole scan.
if command -v clang++ >/dev/null 2>&1; then
  "$ROOT/bin/avntsd" scan "$TMP/p" --rules "$RULE" --format json --output "$TMP/scan.json" >/dev/null 2>"$TMP/err.txt" || { cat "$TMP/err.txt"; echo "FAIL: Latin-1 source aborted the scan" >&2; exit 1; }
  grep -q "I/O error" "$TMP/err.txt" && { echo "FAIL: I/O error on Latin-1 source" >&2; exit 1; }
  echo "PASS: Latin-1 source is analyzed instead of aborting the scan"

  # 2. A tampered AST cache entry must be ignored and rewritten.
  ENTRY="$(find "$TMP/p/.avntsd/cache/clang-ast" -name '*.ast.json' | head -1)"
  [ -n "$ENTRY" ] || { echo "FAIL: no cache entry written" >&2; exit 1; }
  FORGED='{"kind":"TranslationUnitDecl","inner":[]}'
  printf '%s' "$FORGED" > "$ENTRY"
  "$ROOT/bin/avntsd" scan "$TMP/p" --rules "$RULE" --format json --output "$TMP/scan2.json" >/dev/null 2>&1 || true
  # Clang node ids differ per process, so the regenerated entry is not byte-identical to the first one;
  # the forged content must simply be gone.
  [ "$(cat "$ENTRY")" != "$FORGED" ] || { echo "FAIL: forged AST cache entry was trusted" >&2; exit 1; }
  echo "PASS: forged AST cache entry is rejected and regenerated (HMAC)"
else
  echo "SKIP: clang++ not installed (Latin-1 and cache-integrity checks)"
fi

# 3. DNS-rebinding: a non-loopback Host header must be refused; loopback hosts keep working.
if command -v curl >/dev/null 2>&1; then
  PORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1]); s.close()')
  "$ROOT/bin/avntsd" ui "$TMP/p" --port "$PORT" >"$TMP/ui.log" 2>&1 &
  UI_PID=$!
  i=0; until curl -s -o /dev/null "http://127.0.0.1:$PORT/api/health"; do i=$((i+1)); [ $i -lt 50 ] || { cat "$TMP/ui.log"; echo "FAIL: UI did not start" >&2; exit 1; }; sleep 0.2; done
  code() { curl -s -o /dev/null -w '%{http_code}' "$@"; }
  [ "$(code "http://127.0.0.1:$PORT/api/health")" = 200 ] || { echo "FAIL: loopback request refused" >&2; exit 1; }
  [ "$(code "http://localhost:$PORT/api/health")" = 200 ] || { echo "FAIL: localhost request refused" >&2; exit 1; }
  [ "$(code -H "Host: attacker.example:$PORT" "http://127.0.0.1:$PORT/api/project")" = 403 ] || { echo "FAIL: rebinding Host accepted" >&2; exit 1; }
  [ "$(code -H "Origin: http://127.0.0.1.attacker.example:$PORT" "http://127.0.0.1:$PORT/api/health")" = 403 ] || { echo "FAIL: look-alike Origin accepted" >&2; exit 1; }
  echo "PASS: Control Room refuses non-loopback Host and look-alike Origin headers"
else
  echo "SKIP: curl not installed (Control Room Host-header check)"
fi

# 4. Git option injection: a remote that git would parse as an option is refused before git runs.
cat > "$TMP/GitInjection.java" <<'JAVA'
import com.avntsd.engine.GitRepositoryScanner;
import java.io.IOException;
import java.util.List;
public final class GitInjection {
    public static void main(String[] args) throws Exception {
        for (String remote : new String[] {"--upload-pack=touch /tmp/avntsd-pwned", "-c core.sshCommand=x"}) {
            try { GitRepositoryScanner.scan(remote, null, List.of(), List.of(), 10, "clang++", List.of(), false); throw new AssertionError("accepted " + remote); }
            catch (IOException expected) { if (!expected.getMessage().contains("refusing")) throw new AssertionError(expected.getMessage()); }
        }
        try { GitRepositoryScanner.scan("https://example.invalid/r.git", "--upload-pack=x", List.of(), List.of(), 10, "clang++", List.of(), false); throw new AssertionError("accepted ref"); }
        catch (IOException expected) { if (!expected.getMessage().contains("refusing")) throw new AssertionError(expected.getMessage()); }
        System.out.println("PASS: option-like Git remotes and refs are refused");
    }
}
JAVA
"$ROOT/scripts/javac.sh" --release 21 -cp "$ROOT/build/classes" -d "$TMP" "$TMP/GitInjection.java"
java -cp "$ROOT/build/classes:$TMP" GitInjection
echo "SECURITY HARDENING PASS"
