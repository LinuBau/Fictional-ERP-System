package erp.fw.auth;

import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Set;

/**
 * Authenticated workflow: revokes the current opaque session immediately (0ms revocation lag).
 */
public final class LogoutWorkflow implements Workflow<LogoutWorkflow.Input, Void> {

    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedWrite("fw.auth.logout", Set.of());

    public record Input(byte[] tokenHash) {
        public Input {
            tokenHash = tokenHash == null ? null : Arrays.copyOf(tokenHash, tokenHash.length);
        }

        public byte[] tokenHashCopy() {
            return tokenHash == null ? null : Arrays.copyOf(tokenHash, tokenHash.length);
        }
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Void> outputType() {
        return Void.class;
    }

    @Override
    public Void execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        if (input == null || input.tokenHash() == null) {
            return null;
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE fw.sessions SET revoked_at = NOW() WHERE token_hash = ? AND user_id = ?")) {
            ps.setBytes(1, input.tokenHashCopy());
            ps.setObject(2, ctx.requireCaller().userId());
            ps.executeUpdate();
        }
        return null;
    }
}
