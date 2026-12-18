package erp.pilot.music.workflows;

import erp.fw.audit.AuditAction;
import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.CatalogModels.OrderConfirmation;
import erp.pilot.music.model.Track;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Idempotent Customer checkout workflow:
 * 1) Loads cart items in ascending track_id order,
 * 2) Locks all referenced tracks in strictly ascending ID order (SELECT ... ORDER BY id ASC FOR UPDATE)
 *    to prevent deadlocks between overlapping carts,
 * 3) Verifies stock & deducts each item's exact ordered CD/Vinyl quantity,
 * 4) Creates immutable order + order_lines using retail LIST prices (including mp3_list_price),
 * 5) Clears cart and stages ORDER audit snapshot—all atomically in one PostgreSQL transaction.
 */
public final class PlaceOrderWorkflow implements Workflow<PlaceOrderWorkflow.Input, OrderConfirmation> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.idempotentWrite("music.order.place", Set.of(Role.CUSTOMER));

    public record Input(String customerName, String billingAddress) {
    }

    private record CartEntry(long trackId, int cdQty, int vinylQty, boolean buyMp3) {
    }

    private record PendingOrderLine(
            long trackId,
            String songTitle,
            String artist,
            String format,
            int quantity,
            BigDecimal unitListPrice,
            BigDecimal lineTotal
    ) {
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<OrderConfirmation> outputType() {
        return OrderConfirmation.class;
    }

    @Override
    public OrderConfirmation execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        String customerName = (input == null || input.customerName() == null) ? "" : input.customerName().trim();
        String billingAddress = (input == null || input.billingAddress() == null) ? "" : input.billingAddress().trim();

        Map<String, String> fieldErrors = new LinkedHashMap<>();
        if (customerName.length() < 2) {
            fieldErrors.put("customerName", "error.order.customer_name_required");
        }
        if (billingAddress.length() < 5) {
            fieldErrors.put("billingAddress", "error.order.address_required");
        }
        if (!fieldErrors.isEmpty()) {
            throw new DomainException(new DomainError.ValidationFailed(fieldErrors));
        }

        UUID userId = ctx.requireCaller().userId();

        // 1) Read cart entries ordered by track_id ASC
        List<CartEntry> cartEntries = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT track_id, cd_qty, vinyl_qty, buy_mp3 FROM music.cart_items WHERE user_id = ? ORDER BY track_id ASC")) {
            ps.setObject(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    cartEntries.add(new CartEntry(
                            rs.getLong("track_id"),
                            rs.getInt("cd_qty"),
                            rs.getInt("vinyl_qty"),
                            rs.getBoolean("buy_mp3")
                    ));
                }
            }
        }
        if (cartEntries.isEmpty()) {
            throw new DomainException(new DomainError.Conflict("error.cart.empty"));
        }

        // 2) Layer 4: Lock all referenced music.tracks rows in strictly ascending ID order (deadlock-free)
        Long[] trackIds = cartEntries.stream().map(CartEntry::trackId).toArray(Long[]::new);
        Map<Long, Track> lockedTracks = new LinkedHashMap<>();
        Array sqlIdArray = tx.conn().createArrayOf("bigint", trackIds);
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + TrackMapper.SELECT_COLUMNS
                        + " FROM music.tracks WHERE id = ANY(?) ORDER BY id ASC FOR UPDATE")) {
            ps.setArray(1, sqlIdArray);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Track t = TrackMapper.fromResultSet(rs);
                    lockedTracks.put(t.id(), t);
                }
            }
        } finally {
            sqlIdArray.free();
        }

        // 3) Verify stock and prepare order lines using retail LIST prices
        List<PendingOrderLine> orderLines = new ArrayList<>();
        BigDecimal totalAmount = BigDecimal.ZERO;

        for (CartEntry entry : cartEntries) {
            Track track = lockedTracks.get(entry.trackId());
            if (track == null) {
                throw new DomainException(new DomainError.NotFound("music.tracks", String.valueOf(entry.trackId())));
            }
            if (entry.cdQty() > track.cdStock()
                    || entry.vinylQty() > track.vinylStock()
                    || (entry.buyMp3() && !track.mp3Available())) {
                throw new DomainException(new DomainError.Conflict("error.music.insufficient_stock"));
            }

            if (entry.cdQty() > 0) {
                BigDecimal lineTotal = track.cdListPrice().multiply(BigDecimal.valueOf(entry.cdQty()));
                totalAmount = totalAmount.add(lineTotal);
                orderLines.add(new PendingOrderLine(
                        track.id(), track.songTitle(), track.artist(), "CD",
                        entry.cdQty(), track.cdListPrice(), lineTotal));
            }
            if (entry.vinylQty() > 0) {
                BigDecimal lineTotal = track.vinylListPrice().multiply(BigDecimal.valueOf(entry.vinylQty()));
                totalAmount = totalAmount.add(lineTotal);
                orderLines.add(new PendingOrderLine(
                        track.id(), track.songTitle(), track.artist(), "VINYL",
                        entry.vinylQty(), track.vinylListPrice(), lineTotal));
            }
            if (entry.buyMp3()) {
                BigDecimal lineTotal = track.mp3ListPrice();
                totalAmount = totalAmount.add(lineTotal);
                orderLines.add(new PendingOrderLine(
                        track.id(), track.songTitle(), track.artist(), "MP3",
                        1, track.mp3ListPrice(), lineTotal));
            }
        }

        // 4) Deduct physical inventory atomically
        try (PreparedStatement deductPs = tx.conn().prepareStatement(
                "UPDATE music.tracks SET cd_stock = cd_stock - ?, vinyl_stock = vinyl_stock - ?, "
                        + "version = version + 1, updated_at = NOW() WHERE id = ?")) {
            for (CartEntry entry : cartEntries) {
                if (entry.cdQty() > 0 || entry.vinylQty() > 0) {
                    deductPs.setInt(1, entry.cdQty());
                    deductPs.setInt(2, entry.vinylQty());
                    deductPs.setLong(3, entry.trackId());
                    deductPs.addBatch();
                }
            }
            deductPs.executeBatch();
        }

        // 5) Insert order header & order lines
        UUID orderId = UUID.randomUUID();
        try (PreparedStatement orderPs = tx.conn().prepareStatement(
                "INSERT INTO music.orders (id, user_id, customer_name, billing_address, total_amount) "
                        + "VALUES (?, ?, ?, ?, ?)")) {
            orderPs.setObject(1, orderId);
            orderPs.setObject(2, userId);
            orderPs.setString(3, customerName);
            orderPs.setString(4, billingAddress);
            orderPs.setBigDecimal(5, totalAmount);
            orderPs.executeUpdate();
        }

        try (PreparedStatement linePs = tx.conn().prepareStatement(
                "INSERT INTO music.order_lines "
                        + "(order_id, track_id, song_title_snapshot, artist_snapshot, format, quantity, unit_list_price, line_total) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (PendingOrderLine line : orderLines) {
                linePs.setObject(1, orderId);
                linePs.setLong(2, line.trackId());
                linePs.setString(3, line.songTitle());
                linePs.setString(4, line.artist());
                linePs.setString(5, line.format());
                linePs.setInt(6, line.quantity());
                linePs.setBigDecimal(7, line.unitListPrice());
                linePs.setBigDecimal(8, line.lineTotal());
                linePs.addBatch();
            }
            linePs.executeBatch();
        }

        // 6) Clear customer's cart
        try (PreparedStatement clearPs = tx.conn().prepareStatement(
                "DELETE FROM music.cart_items WHERE user_id = ?")) {
            clearPs.setObject(1, userId);
            clearPs.executeUpdate();
        }

        OrderConfirmation confirmation = new OrderConfirmation(orderId, totalAmount, orderLines.size());
        tx.recordAudit("music.orders", orderId.toString(), AuditAction.ORDER, null, confirmation);
        return confirmation;
    }
}
