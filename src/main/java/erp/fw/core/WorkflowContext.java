package erp.fw.core;

import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Immutable upfront context passed into every stateless workflow execution.
 */
public record WorkflowContext(
        UUID correlationId,
        Instant requestedAt,
        Locale locale,
        Optional<CallerIdentity> caller,
        Optional<UUID> idempotencyKey
) {
    public WorkflowContext {
        Objects.requireNonNull(correlationId, "correlationId must not be null");
        Objects.requireNonNull(requestedAt, "requestedAt must not be null");
        Objects.requireNonNull(locale, "locale must not be null");
        Objects.requireNonNull(caller, "caller must not be null");
        Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
    }

    public CallerIdentity requireCaller() {
        return caller.orElseThrow(() -> new DomainException(new DomainError.Unauthorized("error.auth.required")));
    }
}
