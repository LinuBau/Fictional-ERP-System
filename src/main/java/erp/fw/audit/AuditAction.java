package erp.fw.audit;

/**
 * Standardized audit actions matching fw.workflow_audit_log CHECK constraint.
 */
public enum AuditAction {
    CREATE,
    UPDATE,
    DELETE,
    ORDER,
    IMPORT
}
