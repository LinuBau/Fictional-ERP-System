package erp.fw.audit;

import java.util.Objects;

/**
 * Immutable staged audit record to be flushed atomically inside the active workflow transaction.
 */
public record AuditEntry(
        String entityType,
        String entityId,
        AuditAction action,
        Object beforeState,
        Object afterState
) {
    public AuditEntry {
        if (entityType == null || entityType.isBlank()) {
            throw new IllegalArgumentException("entityType must not be blank");
        }
        if (entityId == null || entityId.isBlank()) {
            throw new IllegalArgumentException("entityId must not be blank");
        }
        Objects.requireNonNull(action, "action must not be null");
    }
}
