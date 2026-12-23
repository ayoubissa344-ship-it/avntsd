package com.avntsd.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;

/**
 * SHA-256 helpers. Digests are identical on every execution path.
 *
 * <p>Path selection: the JDK implementation (hardware-intrinsified by HotSpot) handles small inputs, where
 * a JNI transition costs more than the hash; the optional native library ({@link NativeSha256}) handles
 * large inputs and batches, where its SIMD multi-buffer kernels win. See docs/architecture/NATIVE_ACCELERATION.md.
 */
public final class Hashing {
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    /**
     * Single-input native routing is opt-in: HotSpot already uses SHA-NI/ARMv8 intrinsics, and measurements
     * show no gain on those JVMs. Enable with -Davntsd.native.single=true on JVMs without SHA intrinsics.
     */
    private static final boolean NATIVE_SINGLE = Boolean.getBoolean("avntsd.native.single");
    /** Smallest single input routed to the native library; override with -Davntsd.native.minBytes. */
    static final int NATIVE_MIN_BYTES = Integer.getInteger("avntsd.native.minBytes", 16384);
    /** Native array access pins the array; bound each call so garbage collection is never blocked for long. */
    private static final int NATIVE_MAX_CALL_BYTES = 8 << 20;
    /** Upper bound on bytes packed into one native batch call. */
    private static final int BATCH_PACK_LIMIT = 64 << 20;
    /** Files up to this size are hashed in one read; larger files are streamed. */
    private static final long WHOLE_FILE_LIMIT = 32L << 20;

    private static final ThreadLocal<MessageDigest> DIGEST = ThreadLocal.withInitial(() -> {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 is required by the Java platform", e); }
    });

    private Hashing() {}

    public static String sha256(String text) {
        Objects.requireNonNull(text, "text");
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    /** Hashes the supplied bytes without converting them through an intermediate String. */
    public static String sha256(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        return hex(digest(bytes));
    }

    /** Raw 32-byte digest of the supplied bytes. */
    public static byte[] digest(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (NATIVE_SINGLE && bytes.length >= NATIVE_MIN_BYTES && NativeSha256.hardwareSingleStream()) return nativeDigest(bytes);
        return DIGEST.get().digest(bytes);
    }

    private static byte[] nativeDigest(byte[] bytes) {
        if (bytes.length <= NATIVE_MAX_CALL_BYTES) return NativeSha256.sha256(bytes, 0, bytes.length);
        MessageDigest md = DIGEST.get();
        md.update(bytes);
        return md.digest(); // very large arrays: chunking would need a native streaming context, JDK is equivalent
    }

    /**
     * Hashes many independent inputs. With the native library present, inputs are packed and hashed
     * several per SIMD register; otherwise this is a plain loop. Result order matches input order.
     */
    public static String[] sha256Batch(List<byte[]> inputs) {
        Objects.requireNonNull(inputs, "inputs");
        int n = inputs.size();
        String[] result = new String[n];
        if (n < 4 || !nativeBatchPays(inputs)) {
            for (int i = 0; i < n; i++) result[i] = sha256(inputs.get(i));
            return result;
        }
        int start = 0;
        while (start < n) {
            long bytes = 0;
            int end = start;
            while (end < n && (end == start || bytes + inputs.get(end).length <= BATCH_PACK_LIMIT)) bytes += inputs.get(end++).length;
            hashPacked(inputs, start, end, bytes, result);
            start = end;
        }
        return result;
    }

    /** Per-thread scratch buffers: direct-buffer allocation costs more than the hashing it enables. */
    private static final class Scratch {
        ByteBuffer packed = ByteBuffer.allocateDirect(1 << 20);
        final ByteBuffer out = ByteBuffer.allocateDirect(4096 * 32);
        long[] spans = new long[8192];
        void reserve(int bytes) {
            if (packed.capacity() < bytes) packed = ByteBuffer.allocateDirect(Math.max(bytes, packed.capacity() * 2 > BATCH_PACK_LIMIT ? BATCH_PACK_LIMIT : packed.capacity() * 2));
            packed.clear();
        }
    }
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /**
     * Native batching wins only for messages of at least 4 KiB on average (packing and the JNI call dominate
     * below that). 16-lane AVX-512 beat the JDK at 16 KiB and above (1 KiB was within noise); 8-lane AVX2 is used only when
     * the JDK has no hardware SHA-256 to compete with.
     */
    private static boolean nativeBatchPays(List<byte[]> inputs) {
        int lanes = NativeSha256.batchLanes();
        if (lanes < 8) return false;
        if (lanes < 16 && NativeSha256.hardwareSingleStream()) return false;
        long total = 0;
        for (byte[] data : inputs) total += data.length;
        return total / inputs.size() >= 4096;
    }

    private static void hashPacked(List<byte[]> inputs, int start, int end, long bytes, String[] result) {
        int count = end - start;
        if (count < 4 || bytes > BATCH_PACK_LIMIT) {
            for (int i = start; i < end; i++) result[i] = sha256(inputs.get(i));
            return;
        }
        Scratch scratch = SCRATCH.get();
        scratch.reserve((int) bytes);
        byte[] digest = new byte[32];
        for (int base = start; base < end; base += 4096) {
            int chunk = Math.min(4096, end - base);
            if (scratch.spans.length < chunk * 2) scratch.spans = new long[chunk * 2];
            ByteBuffer packed = scratch.packed;
            packed.clear();
            for (int i = 0; i < chunk; i++) {
                byte[] data = inputs.get(base + i);
                scratch.spans[2 * i] = packed.position();
                scratch.spans[2 * i + 1] = data.length;
                packed.put(data);
            }
            scratch.out.clear();
            NativeSha256.sha256Batch(packed, scratch.spans, chunk, scratch.out);
            for (int i = 0; i < chunk; i++) {
                scratch.out.position(i * 32).get(digest);
                result[base + i] = hex(digest);
            }
        }
    }

    /** Hashes a file's contents. Large files are streamed so memory use stays bounded. */
    public static String sha256File(Path file) throws IOException {
        long size = Files.size(file);
        if (size <= WHOLE_FILE_LIMIT) return sha256(Files.readAllBytes(file));
        MessageDigest md = DIGEST.get();
        md.reset();
        byte[] buffer = new byte[1 << 20];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) > 0) md.update(buffer, 0, read);
        }
        return hex(md.digest());
    }

    static String hex(byte[] digest) {
        char[] encoded = new char[digest.length * 2];
        for (int i = 0; i < digest.length; i++) {
            int value = digest[i] & 0xff;
            encoded[i * 2] = HEX[value >>> 4];
            encoded[i * 2 + 1] = HEX[value & 0x0f];
        }
        return new String(encoded);
    }
}
