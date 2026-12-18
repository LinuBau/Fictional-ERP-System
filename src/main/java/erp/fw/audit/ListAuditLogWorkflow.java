package erp.fw.audit;

import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Reusable framework workflow: paginated query over fw.workflow_audit_log for Employees & Admins.
 */
public final class ListAuditLogWorkflow
        implements Workflow<ListAuditLogWorkflow.Input, ListAuditLogWorkflow.AuditLogPage> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedRead("fw.audit.list", Set.of(Role.EMPLOYEE, Role.ADMIN));

    public record Input(int limit, int offset) {
        public Input {
            if (limit < 1 || limit > 200) {
                limit = 50;
            }
            if (offset < 0) {
                offset = 0;
            }
        }
    }

    public record AuditLogRow(
            long id,
            UUID correlationId,
            String workflowId,
            String actorUsername,
            String entityType,
            String entityId,
            String action,
            String beforeStateJson,
            String afterStateJson,
            Instant executedAt
    ) {
    }

    public record AuditLogPage(List<AuditLogRow> rows, int totalCount, int limit, int offset) {
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<AuditLogPage> outputType() {
        return AuditLogPage.class;
    }

    @Override
    public AuditLogPage execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        Input effective = (input == null) ? new Input(50, 0) : input;

        int total;
        try (PreparedStatement countPs = tx.conn().prepareStatement("SELECT COUNT(*) FROM fw.workflow_audit_log");
             ResultSet rs = countPs.executeQuery()) {
            rs.next();
            total = rs.getInt(1);
        }

        List<AuditLogRow> rows = new ArrayList<>();
        String sql = """
                SELECT a.id, a.correlation_id, a.workflow_id, u.username,
                       a.entity_type, a.entity_id, a.action,
                       a.before_state::text, a.after_state::text, a.executed_at
                FROM fw.workflow_audit_log a
                LEFT JOIN fw.users u ON u.id = a.actor_user_id
                ORDER BY a.executed_at DESC, a.id DESC
                LIMIT ? OFFSET ?
                """;
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setInt(1, effective.limit());
            ps.setInt(2, effective.offset());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Timestamp ts = rs.getTimestamp("executed_at");
                    rows.add(new AuditLogRow(
                            rs.getLong("id"),
                            rs.getObject("correlation_id", UUID.class),
                            rs.getString("workflow_id"),
                            rs.getString("username"),
                            rs.getString("entity_type"),
                            rs.getString("entity_id"),
                            rs.getString("action"),
                            rs.getString(8),
                            rs.getString(9),
                            ts != null ? ts.toInstant() : Instant.EPOCH
                    ));
                }
            }
        }
        return new AuditLogPage(List.copyOf(rows), total, effective.limit(), effective.offset());
    }
}
