#!/bin/sh
# Verify SHA-256 behavior and String/byte-array equivalence.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then sh "$ROOT/scripts/build.sh"; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
cat > "$TMP/HashingSmoke.java" <<'JAVA'
import com.avntsd.util.Hashing;
import java.nio.charset.StandardCharsets;

public final class HashingSmoke {
    public static void main(String[] args) throws Exception {
        if (!Hashing.sha256("").equals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")) throw new AssertionError("empty vector");
        if (!Hashing.sha256("abc").equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")) throw new AssertionError("abc vector");
        byte[] unicode = "avntSD-تحليل-安全".getBytes(StandardCharsets.UTF_8);
        if (!Hashing.sha256(unicode).equals(Hashing.sha256(new String(unicode, StandardCharsets.UTF_8)))) throw new AssertionError("String/byte equivalence");
        System.out.println("HASHING CONTRACT PASS: known vectors, UTF-8, and String/byte-array equivalence");
    }
}
JAVA
"$ROOT/scripts/javac.sh" --release 21 -cp "$ROOT/build/classes" -d "$TMP" "$TMP/HashingSmoke.java"
java -cp "$ROOT/build/classes:$TMP" HashingSmoke
