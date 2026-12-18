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
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Employee/Admin-only workflow: creates a new EMPLOYEE account and logs an atomic JSONB audit record.
 */
public final class CreateEmployeeWorkflow
        implements Workflow<CreateEmployeeWorkflow.Input, CreateEmployeeWorkflow.Output> {

    private static final Set<String> SUPPORTED_LOCALES = Set.of("de", "en", "fr", "sv");
    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("fw.user.createEmployee", Set.of(Role.EMPLOYEE, Role.ADMIN));

    public record Input(String username, String passwordHash, String locale) {
    }

    public record Output(UUID userId, String username, Role role, String locale) {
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
                : ctx.locale().getLanguage();

        UUID newUserId = UUID.randomUUID();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, newUserId);
            ps.setString(2, cleanUser);
            ps.setString(3, input.passwordHash());
            ps.setString(4, Role.EMPLOYEE.name());
            ps.setString(5, locale);
            ps.executeUpdate();
        } catch (SQLException e) {
            if ("23505".equals(e.getSQLState())) {
                throw new DomainException(new DomainError.Conflict("error.auth.username_taken"));
            }
            throw e;
        }

        Output out = new Output(newUserId, cleanUser, Role.EMPLOYEE, locale);
        tx.recordAudit("fw.users", newUserId.toString(), AuditAction.CREATE, null, out);
        return out;
    }
}
