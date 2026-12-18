package erp.pilot.music.workflows;

import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Set;

/**
 * Customer workflow: removes a track from music.cart_items.
 */
public final class RemoveCartItemWorkflow implements Workflow<Long, Void> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("music.cart.removeItem", Set.of(Role.CUSTOMER));

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<Void> outputType() {
        return Void.class;
    }

    @Override
    public Void execute(WorkflowContext ctx, TxContext tx, Long trackId) throws SQLException {
        if (trackId == null || trackId < 1) {
            return null;
        }
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "DELETE FROM music.cart_items WHERE user_id = ? AND track_id = ?")) {
            ps.setObject(1, ctx.requireCaller().userId());
            ps.setLong(2, trackId);
            ps.executeUpdate();
        }
        return null;
    }
}
