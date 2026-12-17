package erp.fw.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;

/**
 * Cryptographic helpers for 256-bit opaque session tokens, SHA-256 database hashes, and constant-time CSRF checks.
 */
public final class TokenCrypto {

    private static final SecureRandom CSPRNG = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final HexFormat HEX = HexFormat.of();

    private TokenCrypto() {
    }

    /**
     * Generates a 256-bit (32-byte) cryptographically random URL-safe opaque token (43 chars).
     */
    public static String generateOpaqueToken() {
        byte[] bytes = new byte[32];
        CSPRNG.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    /**
     * Computes the 32-byte SHA-256 digest stored as BYTEA in fw.sessions.token_hash.
     */
    public static byte[] sha256(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("rawToken must not be blank");
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /**
     * Formats a 32-byte hash as lowercase hex for rate-limit / concurrency gate keys (never logs raw tokens).
     */
    public static String toHex(byte[] hash) {
        return HEX.formatHex(hash);
    }

    /**
     * Constant-time comparison for session-bound CSRF secrets.
     */
    public static boolean constantTimeEquals(String expected, String provided) {
        if (expected == null || provided == null) {
            return false;
        }
        byte[] a = expected.getBytes(StandardCharsets.UTF_8);
        byte[] b = provided.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }
}
