package erp.fw.core;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.audit.AuditAction;
import erp.fw.auth.AuthService;
import erp.fw.auth.AuthSessionOutput;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.PasswordHasher;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.db.PostgresTestSupport;
import erp.pilot.music.model.CatalogModels.OrderConfirmation;
import erp.pilot.music.model.Track;
import erp.pilot.music.workflows.CreateTrackWorkflow;
import erp.pilot.music.workflows.PlaceOrderWorkflow;
import erp.pilot.music.workflows.TrackMapper.TrackPayload;
import erp.pilot.music.workflows.UpsertCartItemWorkflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tier 3 Fault-Injection Atomicity Proof:
 * Simulates an unexpected crash AFTER PlaceOrderWorkflow has deducted stock, inserted orders/order_lines,
 * cleared cart_items, and staged ORDER audit entries, proving 100% PostgreSQL rollback.
 */
@Tag("db")
class FaultInjectionRollbackTest {

    private static DatabaseConfig dbConfig;
    private static HikariDataSource dataSource;

    private WorkflowEngine engine;
    private AuthService authService;
    private PasswordHasher passwordHasher;

    @BeforeAll
    static void setUpPool() throws Exception {
        dbConfig = PostgresTestSupport.configWithMaxPool(8);
        dataSource = DataSourceFactory.create(dbConfig);
        try (Connection conn = dataSource.getConnection()) {
            PostgresTestSupport.resetSchemas(conn);
        }
        DatabaseMigrator.migrate(dataSource);
    }

    @AfterAll
    static void closePool() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void resetTables() throws Exception {
        passwordHasher = new PasswordHasher(2048, 1, 1, 4);
        engine = new WorkflowEngine(dataSource, dbConfig, new ConcurrencyGate());
        authService = new AuthService(engine, passwordHasher);

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE music.order_lines, music.orders, music.cart_items, music.tracks, "
                    + "fw.workflow_audit_log, fw.idempotency_keys, fw.sessions, fw.users RESTART IDENTITY CASCADE");
            conn.commit();
        }
    }

    @Test
    void midCheckoutCrashRollsBackStockOrderCartAuditAndIdempotencyCompletely() throws Exception {
        // Seed employee & track with cd_stock = 10
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, "emp_fault");
            ps.setString(3, passwordHasher.hash("EmpPass123!"));
            ps.setString(4, Role.EMPLOYEE.name());
            ps.setString(5, "de");
            ps.executeUpdate();
            conn.commit();
        }
        AuthSessionOutput emp = ((WorkflowResult.Success<AuthSessionOutput>)
                authService.login("127.0.0.1", "emp_fault", "EmpPass123!", Locale.GERMAN)).value();

        Track track = ((WorkflowResult.Success<Track>) engine.execute(
                WorkflowRequest.authenticatedPost(emp.rawSessionToken(), emp.csrfSecret(), Optional.empty(), Locale.GERMAN),
                new CreateTrackWorkflow(),
                new TrackPayload("mbid-fault", "Pink Floyd", "Dark Side", "Time", "Rock", "A1", "B1",
                        new BigDecimal("12.99"), new BigDecimal("24.99"), new BigDecimal("1.29"),
                        new BigDecimal("7.00"), new BigDecimal("15.00"), new BigDecimal("0.60"),
                        10, 5, true))).value();

        // Register customer and put 3 CDs into cart
        AuthSessionOutput cust = ((WorkflowResult.Success<AuthSessionOutput>)
                authService.registerCustomer("127.0.0.1", "cust_fault", "CustPass123!", "CustPass123!", "en")).value();
        engine.execute(
                WorkflowRequest.authenticatedPost(cust.rawSessionToken(), cust.csrfSecret(), Optional.empty(), Locale.ENGLISH),
                new UpsertCartItemWorkflow(),
                new UpsertCartItemWorkflow.Input(track.id(), 3, 0, false));

        int auditCountBefore = countRows("fw.workflow_audit_log");

        // Fault-injected wrapper that executes the FULL PlaceOrderWorkflow SQL and then crashes before COMMIT
        PlaceOrderWorkflow realPlaceOrder = new PlaceOrderWorkflow();
        Workflow<PlaceOrderWorkflow.Input, OrderConfirmation> crashingCheckout = new Workflow<>() {
            @Override
            public WorkflowSpec spec() {
                return WorkflowSpec.idempotentWrite("music.order.place_fault_injected", Set.of(Role.CUSTOMER));
            }

            @Override
            public Class<OrderConfirmation> outputType() {
                return OrderConfirmation.class;
            }

            @Override
            public OrderConfirmation execute(WorkflowContext ctx, TxContext tx, PlaceOrderWorkflow.Input input)
                    throws SQLException {
                OrderConfirmation conf = realPlaceOrder.execute(ctx, tx, input);
                tx.recordAudit("music.orders", conf.orderId().toString(), AuditAction.ORDER, null, conf);
                throw new IllegalStateException("Injected power-loss / crash right before COMMIT");
            }
        };

        UUID idemKey = UUID.randomUUID();
        assertThrows(WorkflowExecutionException.class, () -> engine.execute(
                WorkflowRequest.authenticatedPost(cust.rawSessionToken(), cust.csrfSecret(), Optional.of(idemKey), Locale.ENGLISH),
                crashingCheckout,
                new PlaceOrderWorkflow.Input("Fault Test", "123 Crash Lane")));

        // Verify 100% rollback across ALL 5 tables
        assertEquals(10, readCdStock(track.id()), "CD stock must remain 10 after rollback");
        assertEquals(0, countRows("music.orders"), "Zero orders may be committed");
        assertEquals(0, countRows("music.order_lines"), "Zero order lines may be committed");
        assertEquals(1, countRows("music.cart_items"), "Customer cart must remain intact after rollback");
        assertEquals(0, countRows("fw.idempotency_keys"), "Idempotency key must not be wedged after rollback");
        assertEquals(auditCountBefore, countRows("fw.workflow_audit_log"), "Zero audit rows may be committed");
    }

    private int countRows(String table) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            int count = rs.getInt(1);
            conn.rollback();
            return count;
        }
    }

    private int readCdStock(long trackId) throws SQLException {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT cd_stock FROM music.tracks WHERE id = ?")) {
            ps.setLong(1, trackId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                int stock = rs.getInt(1);
                conn.rollback();
                return stock;
            }
        }
    }
}
