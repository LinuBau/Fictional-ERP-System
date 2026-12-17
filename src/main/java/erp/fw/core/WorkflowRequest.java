package erp.fw.core;

import erp.fw.auth.TokenCrypto;

import java.time.Instant;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Immutable Stage A request envelope entering WorkflowEngine before DB connection acquisition.
 */
public record WorkflowRequest(
        UUID correlationId,
        Instant requestedAt,
        Locale fallbackLocale,
        String actorRateLimitKey,
        Optional<byte[]> sessionTokenHash,
        Optional<String> csrfToken,
        boolean enforceCsrf,
        Optional<UUID> idempotencyKey
) {
    public WorkflowRequest {
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        Objects.requireNonNull(fallbackLocale, "fallbackLocale must not be null");
        if (actorRateLimitKey == null || actorRateLimitKey.isBlank()) {
            throw new IllegalArgumentException("actorRateLimitKey must not be blank");
        }
        Objects.requireNonNull(sessionTokenHash, "sessionTokenHash must not be null");
        sessionTokenHash = sessionTokenHash.map(bytes -> Arrays.copyOf(bytes, bytes.length));
        Objects.requireNonNull(csrfToken, "csrfToken must not be null");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
    }

    public Optional<byte[]> sessionTokenHashCopy() {
        return sessionTokenHash.map(bytes -> Arrays.copyOf(bytes, bytes.length));
    }

    public static WorkflowRequest anonymous(String clientIp, Locale fallbackLocale) {
        String ipKey = "ip:" + ((clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim());
        return new WorkflowRequest(
                UUID.randomUUID(),
                Instant.now(),
                fallbackLocale,
                ipKey,
                Optional.empty(),
                Optional.empty(),
                false,
                Optional.empty()
        );
    }

    public static WorkflowRequest authenticatedGet(String rawSessionToken, Locale fallbackLocale) {
        byte[] hash = TokenCrypto.sha256(rawSessionToken);
        return new WorkflowRequest(
                UUID.randomUUID(),
                Instant.now(),
                fallbackLocale,
                "sid:" + TokenCrypto.toHex(hash),
                Optional.of(hash),
                Optional.empty(),
                false,
                Optional.empty()
        );
    }

    public static WorkflowRequest authenticatedPost(
            String rawSessionToken,
            String csrfToken,
            Optional<UUID> idempotencyKey,
            Locale fallbackLocale
    ) {
        byte[] hash = TokenCrypto.sha256(rawSessionToken);
        return new WorkflowRequest(
                UUID.randomUUID(),
                Instant.now(),
                fallbackLocale,
                "sid:" + TokenCrypto.toHex(hash),
                Optional.of(hash),
                Optional.ofNullable(csrfToken),
                true,
                idempotencyKey
        );
    }
}
