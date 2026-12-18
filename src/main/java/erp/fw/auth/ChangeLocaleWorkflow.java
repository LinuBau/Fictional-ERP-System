package erp.fw.auth;

import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/**
 * Authenticated workflow: updates the user's preferred UI language in fw.users.
 */
public final class ChangeLocaleWorkflow implements Workflow<ChangeLocaleWorkflow.Input, String> {

    private static final Set<String> SUPPORTED = Set.of("de", "en", "fr", "sv");
    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedWrite("fw.user.changeLocale", Set.of());

    public record Input(String locale) {
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<String> outputType() {
        return String.class;
    }

    @Override
    public String execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        String target = (input == null || input.locale() == null) ? "" : input.locale().trim().toLowerCase();
        if (!SUPPORTED.contains(target)) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("locale", "error.validation.locale_invalid")));
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "UPDATE fw.users SET locale = ? WHERE id = ?")) {
            ps.setString(1, target);
            ps.setObject(2, ctx.requireCaller().userId());
            ps.executeUpdate();
        }
        return target;
    }
}
