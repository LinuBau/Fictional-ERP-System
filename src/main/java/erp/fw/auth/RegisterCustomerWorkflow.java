package erp.fw.auth;

import erp.fw.audit.AuditAction;
import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Public workflow: registers a new CUSTOMER account and creates an initial opaque session atomically.
 * Password hashing (Argon2id) MUST already be completed in Stage A before invoking this workflow.
 */
public final class RegisterCustomerWorkflow implements Workflow<RegisterCustomerWorkflow.Input, AuthSessionOutput> {

    public static final Duration SESSION_TTL = Duration.ofHours(8);
    private static final Set<String> SUPPORTED_LOCALES = Set.of("de", "en", "fr", "sv");
    private static final WorkflowSpec SPEC = WorkflowSpec.publicWrite("fw.auth.register");

    public record Input(String username, String passwordHash, String locale) {
    }

    private record UserAuditSnapshot(UUID userId, String username, Role role, String locale) {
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
        String cleanUser = (input == null || input.username() == null) ? "" : input.username().trim();
        if (cleanUser.length() < 3 || cleanUser.length() > 50) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("username", "error.validation.username_length")));
        }
        if (input.passwordHash() == null || !input.passwordHash().startsWith("$argon2id$")) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("password", "error.validation.password_invalid")));
        }
        String locale = (input.locale() != null && SUPPORTED_LOCALES.contains(input.locale()))
                ? input.locale()
                : "de";

        UUID userId = UUID.randomUUID();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, userId);
            ps.setString(2, cleanUser);
            ps.setString(3, input.passwordHash());
            ps.setString(4, Role.CUSTOMER.name());
            ps.setString(5, locale);
            ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new DomainException(new DomainError.Conflict("error.auth.username_taken"));
            }
            throw e;
        }

        String rawToken = TokenCrypto.generateOpaqueToken();
        byte[] tokenHash = TokenCrypto.sha256(rawToken);
        String csrfSecret = TokenCrypto.generateOpaqueToken();
        Instant expiresAt = Instant.now().plus(SESSION_TTL);

        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO fw.sessions (token_hash, user_id, csrf_secret, expires_at) VALUES (?, ?, ?, ?)")) {
            ps.setBytes(1, tokenHash);
            ps.setObject(2, userId);
            ps.setString(3, csrfSecret);
            ps.setTimestamp(4, Timestamp.from(expiresAt));
            ps.executeUpdate();
        }

        tx.recordAudit("fw.users", userId.toString(), AuditAction.CREATE, null,
                new UserAuditSnapshot(userId, cleanUser, Role.CUSTOMER, locale));

        return new AuthSessionOutput(userId, cleanUser, Role.CUSTOMER, locale, rawToken, csrfSecret);
    }
}
