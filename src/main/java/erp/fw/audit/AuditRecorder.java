package erp.fw.audit;

import java.util.ArrayList;
import java.util.List;

/**
 * Transaction-scoped collector for audit entries emitted during a single workflow execution.
 */
public final class AuditRecorder {

    private final List<AuditEntry> staged = new ArrayList<>(4);

    public void stage(String entityType, String entityId, AuditAction action,
                      Object beforeState, Object afterState) {
        staged.add(new AuditEntry(entityType, entityId, action, beforeState, afterState));
    }

    public List<AuditEntry> entries() {
        return List.copyOf(staged);
    }

    public boolean isEmpty() {
        return staged.isEmpty();
    }
}
