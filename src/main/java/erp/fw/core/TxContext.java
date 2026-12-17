package erp.fw.core;

import erp.fw.audit.AuditAction;
import erp.fw.audit.AuditRecorder;

import java.sql.Connection;
import java.util.Objects;

/**
 * Transaction-scoped handle passed to a stateless Workflow, exposing the active JDBC Connection
 * and atomic audit-log staging.
 */
public final class TxContext {

    private final Connection connection;
    private final AuditRecorder auditRecorder;

    public TxContext(Connection connection, AuditRecorder auditRecorder) {
        this.connection = Objects.requireNonNull(connection, "connection must not be null");
        this.auditRecorder = Objects.requireNonNull(auditRecorder, "auditRecorder must not be null");
    }

    public Connection conn() {
        return connection;
    }

    public void recordAudit(String entityType, String entityId, AuditAction action,
                            Object beforeState, Object afterState) {
        auditRecorder.stage(entityType, entityId, action, beforeState, afterState);
    }
}
