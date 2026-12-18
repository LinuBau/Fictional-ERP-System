package erp.fw.auth;

import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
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
import java.util.UUID;

/**
 * Stage B2 write workflow: creates an opaque SHA-256 session in fw.sessions after Stage A password verification.
 */
public final class CreateSessionWorkflow implements Workflow<CreateSessionWorkflow.Input, AuthSessionOutput> {

    private static final WorkflowSpec SPEC = WorkflowSpec.publicWrite("fw.auth.create_session");

    public record Input(UUID userId) {
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<AuthSessionOutput> outputType() {
        return AuthSessionOutput.class;
    }

    @Override
    public AuthSessionOutput execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        if (input == null || input.userId() == null) {
            throw new DomainException(new DomainError.Unauthorized("error.auth.invalid_credentials"));
        }

        String username;
        Role role;
        String locale;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT username, role, locale, is_active FROM fw.users WHERE id = ?")) {
            ps.setObject(1, input.userId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !rs.getBoolean("is_active")) {
                    throw new DomainException(new DomainError.Unauthorized("error.auth.invalid_credentials"));
                }
                username = rs.getString("username");
                role = Role.valueOf(rs.getString("role"));
                locale = rs.getString("locale");
            }
        }

        String rawToken = TokenCrypto.generateOpaqueToken();
        byte[] tokenHash = TokenCrypto.sha256(rawToken);
        String csrfSecret = TokenCrypto.generateOpaqueToken();
        Instant expiresAt = Instant.now().plus(RegisterCustomerWorkflow.SESSION_TTL);

        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO fw.sessions (token_hash, user_id, csrf_secret, expires_at) VALUES (?, ?, ?, ?)")) {
            ps.setBytes(1, tokenHash);
            ps.setObject(2, input.userId());
            ps.setString(3, csrfSecret);
            ps.setTimestamp(4, Timestamp.from(expiresAt));
            ps.executeUpdate();
        }

        return new AuthSessionOutput(input.userId(), username, role, locale, rawToken, csrfSecret);
    }
}
