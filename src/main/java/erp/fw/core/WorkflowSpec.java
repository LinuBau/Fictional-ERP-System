package erp.fw.core;

import java.util.Objects;
import java.util.Set;

/**
 * Static declarative metadata describing a Workflow's transaction, authorization, idempotency, and retry policy.
 */
public record WorkflowSpec(
        String id,
        TxMode txMode,
        boolean requiresAuth,
        Set<Role> allowedRoles,
        boolean idempotentMutation,
        int maxRetries
) {
    public static final int DEFAULT_MAX_RETRIES = 3;

    public WorkflowSpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Workflow id must not be blank");
        }
        Objects.requireNonNull(txMode, "txMode must not be null");
        Objects.requireNonNull(allowedRoles, "allowedRoles must not be null");
        allowedRoles = Set.copyOf(allowedRoles);
        if (!allowedRoles.isEmpty() && !requiresAuth) {
            throw new IllegalArgumentException("Workflows with allowedRoles must set requiresAuth=true");
        }
        if (idempotentMutation && (!txMode.isWrite() || !requiresAuth)) {
            throw new IllegalArgumentException("Idempotent mutations require write TxMode and requiresAuth=true");
        }
        if (maxRetries < 0 || maxRetries > 10) {
            throw new IllegalArgumentException("maxRetries must be between 0 and 10");
        }
    }

    public static WorkflowSpec publicWrite(String id) {
        return new WorkflowSpec(id, TxMode.READ_WRITE, false, Set.of(), false, DEFAULT_MAX_RETRIES);
    }

    public static WorkflowSpec authenticatedRead(String id, Set<Role> allowedRoles) {
        return new WorkflowSpec(id, TxMode.READ_ONLY, true, allowedRoles, false, 1);
    }

    public static WorkflowSpec authenticatedWrite(String id, Set<Role> allowedRoles) {
        return new WorkflowSpec(id, TxMode.READ_WRITE, true, allowedRoles, false, DEFAULT_MAX_RETRIES);
    }

    public static WorkflowSpec idempotentWrite(String id, Set<Role> allowedRoles) {
        return new WorkflowSpec(id, TxMode.READ_WRITE, true, allowedRoles, true, DEFAULT_MAX_RETRIES);
    }
}
