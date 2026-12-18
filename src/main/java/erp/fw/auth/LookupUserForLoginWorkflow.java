package erp.fw.auth;

import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.TxMode;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;

/**
 * Stage B1 read-only credential lookup so Argon2id password verification runs outside any DB transaction.
 */
public final class LookupUserForLoginWorkflow
        implements Workflow<LookupUserForLoginWorkflow.Input, LookupUserForLoginWorkflow.Output> {

    private static final WorkflowSpec SPEC =
            new WorkflowSpec("fw.auth.lookup", TxMode.READ_ONLY, false, Set.of(), false, 1);

    public record Input(String username) {
    }

    public record Output(
            boolean found,
            UUID userId,
            String username,
            String passwordHash,
            Role role,
            String locale,
            boolean active
    ) {
        public static Output notFound() {
            return new Output(false, null, null, null, null, null, false);
        }
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Output> outputType() {
        return Output.class;
    }

    @Override
    public Output execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        if (input == null || input.username() == null || input.username().isBlank()) {
            return Output.notFound();
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT id, username, password_hash, role, locale, is_active FROM fw.users WHERE LOWER(username::text) = LOWER(?)")) {
            ps.setString(1, input.username().trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Output.notFound();
                }
                return new Output(
                        true,
                        rs.getObject("id", UUID.class),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        Role.valueOf(rs.getString("role")),
                        rs.getString("locale"),
                        rs.getBoolean("is_active")
                );
            }
        }
    }
}
