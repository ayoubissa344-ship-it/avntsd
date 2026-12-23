package com.avntsd.ir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Authenticates entries of the Clang AST cache with an HMAC keyed by a per-user secret.
 *
 * <p>The cache lives inside the analysed project, which may be untrusted. Cache keys are content hashes an
 * attacker can compute, so without authentication a hostile repository could ship a forged AST that hides
 * defects. The secret never leaves the user's configuration directory; when it is unavailable the cache is
 * disabled rather than trusted.
 */
final class AstCacheIntegrity {
    private final byte[] secret;

    private AstCacheIntegrity(byte[] secret) { this.secret = secret; }

    private static volatile AstCacheIntegrity shared;
    private static volatile boolean attempted;

    /** Returns null when no per-user secret can be created or read; callers then bypass the cache. */
    static AstCacheIntegrity open() {
        if (!attempted) {
            synchronized (AstCacheIntegrity.class) {
                if (!attempted) { shared = create(); attempted = true; }
            }
        }
        return shared;
    }

    private static AstCacheIntegrity create() {
        try {
            Path directory = keyDirectory();
            if (directory == null) return null;
            Files.createDirectories(directory);
            Path keyFile = directory.resolve("cache-hmac.key");
            if (!Files.exists(keyFile)) {
                byte[] fresh = new byte[32];
                new SecureRandom().nextBytes(fresh);
                Path temp = Files.createTempFile(directory, "key-", ".tmp");
                try {
                    try { Files.setPosixFilePermissions(temp, PosixFilePermissions.fromString("rw-------")); }
                    catch (UnsupportedOperationException ignored) { /* non-POSIX file system */ }
                    Files.write(temp, fresh);
                    try { Files.move(temp, keyFile, StandardCopyOption.ATOMIC_MOVE); }
                    catch (FileAlreadyExistsException | AtomicMoveNotSupportedException ignored) { /* lost a race: use the winner */ }
                } finally { Files.deleteIfExists(temp); }
            }
            if (!Files.isRegularFile(keyFile, LinkOption.NOFOLLOW_LINKS)) return null;
            byte[] secret = Files.readAllBytes(keyFile);
            return secret.length == 32 ? new AstCacheIntegrity(secret) : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static Path keyDirectory() {
        String override = System.getenv("AVNTSD_CACHE_KEY_DIR");
        if (override != null && !override.isBlank()) return Path.of(override);
        String xdg = System.getenv("XDG_CONFIG_HOME");
        if (xdg != null && !xdg.isBlank()) return Path.of(xdg, "avntsd");
        String home = System.getProperty("user.home");
        return home == null || home.isBlank() ? null : Path.of(home, ".config", "avntsd");
    }

    /** MAC binding a cache key to the exact AST bytes. */
    String mac(String cacheKey, byte[] ast) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            mac.update(cacheKey.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            mac.update(ast);
            return HexFormat.of().formatHex(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean verify(String cacheKey, byte[] ast, String expectedHex) {
        return MessageDigest.isEqual(mac(cacheKey, ast).getBytes(StandardCharsets.UTF_8),
                expectedHex.strip().getBytes(StandardCharsets.UTF_8));
    }
}
