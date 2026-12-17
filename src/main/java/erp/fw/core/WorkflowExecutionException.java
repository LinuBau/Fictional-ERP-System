package erp.fw.core;

import java.util.UUID;

/**
 * Unchecked wrapper for unexpected infrastructure/SQL failures after transaction rollback.
 */
public final class WorkflowExecutionException extends RuntimeException {

    private final String workflowId;
    private final UUID correlationId;

    public WorkflowExecutionException(String workflowId, UUID correlationId, String message, Throwable cause) {
        super("Workflow '" + workflowId + "' [corr=" + correlationId + "] failed: " + message, cause);
        this.workflowId = workflowId;
        this.correlationId = correlationId;
    }

    public String workflowId() {
        return workflowId;
    }

    public UUID correlationId() {
        return correlationId;
    }
}
