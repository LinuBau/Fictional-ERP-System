package erp.fw.auth;

import erp.fw.core.CallerIdentity;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;

/**
 * Read-only workflow returning the verified caller's session view and CSRF secret for rendering HTML forms.
 */
public final class SessionInfoWorkflow implements Workflow<SessionInfoWorkflow.Input, SessionInfoWorkflow.SessionView> {

    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedRead("fw.auth.session_info", Set.of());

    public record Input(byte[] tokenHash) {
        public Input {
            tokenHash = tokenHash == null ? null : Arrays.copyOf(tokenHash, tokenHash.length);
        }

        public byte[] tokenHashCopy() {
            return tokenHash == null ? null : Arrays.copyOf(tokenHash, tokenHash.length);
        }
    }

    public record SessionView(
            UUID userId,
            String username,
            Role role,
            String locale,
            String csrfSecret
    ) {
        public boolean isEmployeeOrAdmin() {
            return role == Role.EMPLOYEE || role == Role.ADMIN;
        }
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<SessionView> outputType() {
        return SessionView.class;
    }

    @Override
    public SessionView execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        CallerIdentity caller = ctx.requireCaller();
        Role primaryRole = caller.roles().iterator().next();
        String csrfSecret = "";
        if (input != null && input.tokenHash() != null) {
            try (PreparedStatement ps = tx.conn().prepareStatement(
                    "SELECT csrf_secret FROM fw.sessions WHERE token_hash = ? AND user_id = ?")) {
                ps.setBytes(1, input.tokenHashCopy());
                ps.setObject(2, caller.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        csrfSecret = rs.getString(1);
                    }
                }
            }
        }
        return new SessionView(
                caller.userId(),
                caller.username(),
                primaryRole,
                ctx.locale().getLanguage(),
                csrfSecret
        );
    }
}
