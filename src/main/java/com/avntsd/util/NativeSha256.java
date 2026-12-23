package com.avntsd.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

/**
 * Optional bridge to the native SHA-256 library ({@code native/}, see docs/architecture/NATIVE_ACCELERATION.md).
 *
 * <p>The bridge is strictly an accelerator: when the library is absent, unsafe, incompatible or fails its
 * known-answer test, {@link #available()} is false and callers use the JDK implementation. Digests are
 * bit-identical either way. The library is loaded only from an explicit absolute path
 * ({@code -Davntsd.native.lib} or {@code AVNTSD_NATIVE_LIB}); {@code java.library.path} and the working
 * directory are never searched. {@code -Davntsd.native=off} disables loading entirely.
 */
public final class NativeSha256 {
    private static final int EXPECTED_ABI_MAJOR = 1;
    private static final boolean LOADED = load();

    private NativeSha256() {}

    /** True when the native library is loaded, ABI-compatible and verified. */
    public static boolean available() { return LOADED; }

    /** Name of the active native backend, or {@code "none"} when unavailable. */
    public static String backendName() { return LOADED ? backendName0() : "none"; }

    /** Number of messages hashed in parallel by the native batch path (1 when unavailable). */
    public static int batchLanes() { return LOADED ? batchLanes0() : 1; }

    /** True when the single-stream native path uses dedicated SHA-256 CPU instructions. */
    public static boolean hardwareSingleStream() { return LOADED && (backendFlags0() & 1) != 0; }

    /** Hashes {@code data[off, off+len)}. Requires {@link #available()}. */
    static byte[] sha256(byte[] data, int off, int len) {
        if (!LOADED) throw new IllegalStateException("native SHA-256 is not available");
        java.util.Objects.checkFromIndexSize(off, len, data.length);
        byte[] out = new byte[32];
        sha256Array(data, off, len, out);
        return out;
    }

    /**
     * Hashes {@code count} messages packed in {@code packed} (a direct buffer). {@code spans} holds
     * {@code offset, length} pairs. Digest i is written to {@code out} at {@code 32 * i}.
     */
    static void sha256Batch(ByteBuffer packed, long[] spans, int count, ByteBuffer out) {
        if (!LOADED) throw new IllegalStateException("native SHA-256 is not available");
        if (!packed.isDirect() || !out.isDirect()) throw new IllegalArgumentException("direct buffers required");
        sha256BatchNative(packed, spans, count, out);
    }

    // --- native methods (JNI) ---
    private static native int abiVersion();
    private static native boolean abiCompatible();
    private static native String backendName0();
    private static native int backendFlags0();
    private static native int batchLanes0();
    private static native int selfTest();
    private static native void sha256Array(byte[] data, int off, int len, byte[] out);
    private static native void sha256BatchNative(ByteBuffer packed, long[] spans, int count, ByteBuffer out);

    private static boolean load() {
        String mode = System.getProperty("avntsd.native", "auto");
        if ("off".equalsIgnoreCase(mode) || "false".equalsIgnoreCase(mode)) return false;
        String configured = System.getProperty("avntsd.native.lib");
        if (configured == null || configured.isBlank()) configured = System.getenv("AVNTSD_NATIVE_LIB");
        if (configured == null || configured.isBlank()) return false;
        try {
            Path library = Path.of(configured);
            if (!library.isAbsolute()) return reject("library path must be absolute: " + configured);
            if (!Files.isRegularFile(library, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(library))
                return reject("not a regular file: " + library);
            if (!safePermissions(library)) return reject("library or its directory is writable by others: " + library);
            System.load(library.toRealPath().toString());
            if (!abiCompatible() || selfTest() != 0) return reject("ABI mismatch or native self-test failed");
            // Independent known-answer check across the JNI boundary.
            byte[] digest = new byte[32];
            sha256Array(new byte[] {'a', 'b', 'c'}, 0, 3, digest);
            if (!"ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad".equals(hex(digest)))
                return reject("known-answer test failed");
            return true;
        } catch (UnsatisfiedLinkError | RuntimeException | IOException e) {
            return reject(e.toString());
        }
    }

    private static boolean reject(String reason) {
        if ("1".equals(System.getenv("AVNTSD_NATIVE_DEBUG"))) System.err.println("avntsd: native SHA-256 disabled: " + reason);
        return false;
    }

    /** Refuses libraries that another local user could have replaced. */
    private static boolean safePermissions(Path library) throws IOException {
        if (!library.getFileSystem().supportedFileAttributeViews().contains("posix")) return true;
        Set<PosixFilePermission> file = Files.getPosixFilePermissions(library);
        if (file.contains(PosixFilePermission.GROUP_WRITE) || file.contains(PosixFilePermission.OTHERS_WRITE)) return false;
        Path parent = library.toRealPath().getParent();
        if (parent == null) return true;
        Set<PosixFilePermission> dir = Files.getPosixFilePermissions(parent);
        boolean sticky = false; // sticky bit is not exposed portably; treat group/other-writable directories as unsafe
        return sticky || !(dir.contains(PosixFilePermission.GROUP_WRITE) || dir.contains(PosixFilePermission.OTHERS_WRITE));
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return sb.toString();
    }
}
