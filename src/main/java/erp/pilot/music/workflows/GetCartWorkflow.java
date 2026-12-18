package erp.pilot.music.workflows;

import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.CatalogModels.CartLineView;
import erp.pilot.music.model.CatalogModels.CartView;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Customer read-only workflow returning all cart items with exact BigDecimal retail list totals.
 */
public final class GetCartWorkflow implements Workflow<Void, CartView> {

    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedRead("music.cart.get", Set.of(Role.CUSTOMER));

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<CartView> outputType() {
        return CartView.class;
    }

    @Override
    public CartView execute(WorkflowContext ctx, TxContext tx, Void input) throws SQLException {
        String sql = """
                SELECT c.track_id, c.cd_qty, c.vinyl_qty, c.buy_mp3,
                       t.song_title, t.artist, t.album,
                       t.cd_list_price, t.vinyl_list_price, t.mp3_list_price,
                       t.cd_stock, t.vinyl_stock, t.mp3_available
                FROM music.cart_items c
                JOIN music.tracks t ON t.id = c.track_id
                WHERE c.user_id = ?
                ORDER BY t.song_title ASC, c.track_id ASC
                """;

        List<CartLineView> lines = new ArrayList<>();
        BigDecimal grandTotal = BigDecimal.ZERO;

        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            ps.setObject(1, ctx.requireCaller().userId());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    int cdQty = rs.getInt("cd_qty");
                    int vinylQty = rs.getInt("vinyl_qty");
                    boolean buyMp3 = rs.getBoolean("buy_mp3");
                    BigDecimal cdPrice = rs.getBigDecimal("cd_list_price");
                    BigDecimal vinylPrice = rs.getBigDecimal("vinyl_list_price");
                    BigDecimal mp3Price = rs.getBigDecimal("mp3_list_price");

                    BigDecimal lineTotal = cdPrice.multiply(BigDecimal.valueOf(cdQty))
                            .add(vinylPrice.multiply(BigDecimal.valueOf(vinylQty)))
                            .add(buyMp3 ? mp3Price : BigDecimal.ZERO);
                    grandTotal = grandTotal.add(lineTotal);

                    lines.add(new CartLineView(
                            rs.getLong("track_id"),
                            rs.getString("song_title"),
                            rs.getString("artist"),
                            rs.getString("album"),
                            cdQty,
                            vinylQty,
                            buyMp3,
                            cdPrice,
                            vinylPrice,
                            mp3Price,
                            rs.getInt("cd_stock"),
                            rs.getInt("vinyl_stock"),
                            rs.getBoolean("mp3_available"),
                            lineTotal
                    ));
                }
            }
        }
        return new CartView(List.copyOf(lines), grandTotal);
    }
}
