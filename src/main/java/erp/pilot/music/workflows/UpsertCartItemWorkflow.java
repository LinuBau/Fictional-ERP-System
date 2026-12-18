package erp.pilot.music.workflows;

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
import java.util.Map;
import java.util.Set;

/**
 * Customer workflow: adds or updates a track's CD/Vinyl/MP3 selection in music.cart_items.
 */
public final class UpsertCartItemWorkflow implements Workflow<UpsertCartItemWorkflow.Input, Void> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("music.cart.upsertItem", Set.of(Role.CUSTOMER));

    public record Input(long trackId, int cdQty, int vinylQty, boolean buyMp3) {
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
        if (input == null || input.trackId() < 1) {
            throw new DomainException(new DomainError.NotFound("music.tracks", "invalid"));
        }
        if (input.cdQty() < 0 || input.vinylQty() < 0) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("quantity", "error.music.stock_negative")));
        }
        if (input.cdQty() == 0 && input.vinylQty() == 0 && !input.buyMp3()) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("quantity", "error.cart.empty_selection")));
        }

        int cdStock;
        int vinylStock;
        boolean mp3Available;
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT cd_stock, vinyl_stock, mp3_available FROM music.tracks WHERE id = ?")) {
            ps.setLong(1, input.trackId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(input.trackId())));
                }
                cdStock = rs.getInt("cd_stock");
                vinylStock = rs.getInt("vinyl_stock");
                mp3Available = rs.getBoolean("mp3_available");
            }
        }

        if (input.cdQty() > cdStock || input.vinylQty() > vinylStock || (input.buyMp3() && !mp3Available)) {
            throw new DomainException(new DomainError.Conflict("error.music.insufficient_stock"));
        }

        String upsertSql = """
                INSERT INTO music.cart_items (user_id, track_id, cd_qty, vinyl_qty, buy_mp3, updated_at)
                VALUES (?, ?, ?, ?, ?, NOW())
                ON CONFLICT (user_id, track_id) DO UPDATE SET
                    cd_qty = EXCLUDED.cd_qty,
                    vinyl_qty = EXCLUDED.vinyl_qty,
                    buy_mp3 = EXCLUDED.buy_mp3,
                    updated_at = NOW()
                """;
        try (PreparedStatement ps = tx.conn().prepareStatement(upsertSql)) {
            ps.setObject(1, ctx.requireCaller().userId());
            ps.setLong(2, input.trackId());
            ps.setInt(3, input.cdQty());
            ps.setInt(4, input.vinylQty());
            ps.setBoolean(5, input.buyMp3());
            ps.executeUpdate();
        }
        return null;
    }
}
