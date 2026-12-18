package erp.pilot.music.workflows;

import erp.fw.core.CallerIdentity;
import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.CatalogModels.InvoiceView;
import erp.pilot.music.model.CatalogModels.OrderLineView;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Read-only workflow loading an order & lines for printable HTML/CSS invoice or .txt download.
 * Enforces owner-only access for CUSTOMER role; EMPLOYEE/ADMIN may view any invoice.
 */
public final class GetInvoiceWorkflow implements Workflow<UUID, InvoiceView> {

    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedRead("music.order.getInvoice", Set.of());

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<InvoiceView> outputType() {
        return InvoiceView.class;
    }

    @Override
    public InvoiceView execute(WorkflowContext ctx, TxContext tx, UUID orderId) throws SQLException {
        if (orderId == null) {
            throw new DomainException(new DomainError.NotFound("music.orders", "null"));
        }

        CallerIdentity caller = ctx.requireCaller();
        UUID ownerId;
        String customerName;
        String billingAddress;
        BigDecimal totalAmount;
        Instant createdAt;

        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT user_id, customer_name, billing_address, total_amount, created_at FROM music.orders WHERE id = ?")) {
            ps.setObject(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException(new DomainError.NotFound("music.orders", orderId.toString()));
                }
                ownerId = rs.getObject("user_id", UUID.class);
                customerName = rs.getString("customer_name");
                billingAddress = rs.getString("billing_address");
                totalAmount = rs.getBigDecimal("total_amount");
                Timestamp ts = rs.getTimestamp("created_at");
                createdAt = ts != null ? ts.toInstant() : Instant.EPOCH;
            }
        }

        boolean isStaff = caller.hasRole(Role.EMPLOYEE) || caller.hasRole(Role.ADMIN);
        if (!isStaff && !ownerId.equals(caller.userId())) {
            throw new DomainException(new DomainError.Forbidden("error.auth.forbidden"));
        }

        List<OrderLineView> lines = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT song_title_snapshot, artist_snapshot, format, quantity, unit_list_price, line_total "
                        + "FROM music.order_lines WHERE order_id = ? ORDER BY id ASC")) {
            ps.setObject(1, orderId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    lines.add(new OrderLineView(
                            rs.getString("song_title_snapshot"),
                            rs.getString("artist_snapshot"),
                            rs.getString("format"),
                            rs.getInt("quantity"),
                            rs.getBigDecimal("unit_list_price"),
                            rs.getBigDecimal("line_total")
                    ));
                }
            }
        }

        return new InvoiceView(orderId, ownerId, customerName, billingAddress, totalAmount, createdAt, List.copyOf(lines));
    }
}
