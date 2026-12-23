#!/bin/sh
# Verify the optional native SHA-256 library and its Java bridge: correctness on every path, safe fallback.
# Native checks are skipped (reported) when no C++ compiler is available; Java fallback checks always run.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
if [ "${AVNTSD_SKIP_BUILD:-0}" != "1" ]; then sh "$ROOT/scripts/build.sh" >/dev/null; fi
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT HUP INT TERM
chmod 755 "$TMP"
NATIVE_DIR="$TMP/native"
HAVE_NATIVE=0
if command -v "${CXX:-c++}" >/dev/null 2>&1; then
  sh "$ROOT/scripts/build-native.sh" "$NATIVE_DIR" >/dev/null
  "$NATIVE_DIR/test_sha256" | tail -1
  if command -v python3 >/dev/null 2>&1; then python3 -I "$ROOT/native/tests/test_against_hashlib.py" "$NATIVE_DIR/libavntsd_native.so"; fi
  HAVE_NATIVE=1
else
  echo "SKIP native build: no C++ compiler (set CXX)"
fi
cat > "$TMP/NativeSmoke.java" <<'JAVA'
import com.avntsd.util.Hashing;
import java.security.MessageDigest;
import java.util.*;

public final class NativeSmoke {
    public static void main(String[] args) throws Exception {
        boolean expectNative = args.length > 0 && args[0].equals("expect-native");
        MessageDigest jdk = MessageDigest.getInstance("SHA-256");
        Random random = new Random(42);
        // Single inputs across the routing thresholds.
        for (int len : new int[] {0, 1, 55, 56, 64, 4095, 16383, 16384, 65536, 1 << 20}) {
            byte[] data = new byte[len]; random.nextBytes(data);
            String want = HexFormat.of().formatHex(jdk.digest(data));
            if (!Hashing.sha256(data).equals(want)) throw new AssertionError("single length " + len);
        }
        // Batches: mixed sizes, empty inputs, large messages, above and below the native threshold.
        for (int round = 0; round < 25; round++) {
            List<byte[]> inputs = new ArrayList<>();
            int count = random.nextInt(60);
            for (int i = 0; i < count; i++) {
                int len = random.nextInt(5) == 0 ? 0 : random.nextInt(3) == 0 ? random.nextInt(200_000) : random.nextInt(9000);
                byte[] data = new byte[len]; random.nextBytes(data); inputs.add(data);
            }
            String[] got = Hashing.sha256Batch(inputs);
            if (got.length != count) throw new AssertionError("batch size");
            for (int i = 0; i < count; i++)
                if (!got[i].equals(HexFormat.of().formatHex(jdk.digest(inputs.get(i))))) throw new AssertionError("batch round " + round + " item " + i);
        }
        boolean nativeLoaded = com.avntsd.util.NativeSha256.available();
        if (expectNative != nativeLoaded) throw new AssertionError("native availability: expected " + expectNative + " got " + nativeLoaded);
        System.out.println("JAVA HASHING PASS: native=" + nativeLoaded + " backend=" + com.avntsd.util.NativeSha256.backendName()
                + " lanes=" + com.avntsd.util.NativeSha256.batchLanes());
    }
}
JAVA
"$ROOT/scripts/javac.sh" --release 21 -cp "$ROOT/build/classes" -d "$TMP" "$TMP/NativeSmoke.java"
CP="$ROOT/build/classes:$TMP"
# 1. No library configured: pure JDK path.
java -cp "$CP" NativeSmoke no-native
# 2. Library configured: results identical, native active.
if [ "$HAVE_NATIVE" = 1 ]; then
  java -cp "$CP" -Davntsd.native.lib="$NATIVE_DIR/libavntsd_native.so" NativeSmoke expect-native
  # 3. Hardening: explicit off switch, relative path, missing file and a group-writable library are all refused.
  java -cp "$CP" -Davntsd.native=off -Davntsd.native.lib="$NATIVE_DIR/libavntsd_native.so" NativeSmoke no-native >/dev/null
  java -cp "$CP" -Davntsd.native.lib="libavntsd_native.so" NativeSmoke no-native >/dev/null
  java -cp "$CP" -Davntsd.native.lib="$TMP/does-not-exist.so" NativeSmoke no-native >/dev/null
  cp "$NATIVE_DIR/libavntsd_native.so" "$TMP/unsafe.so"; chmod 775 "$TMP/unsafe.so"
  java -cp "$CP" -Davntsd.native.lib="$TMP/unsafe.so" NativeSmoke no-native >/dev/null
  echo "NATIVE LOADER HARDENING PASS: off-switch, relative path, missing file and group-writable library are refused"
fi
