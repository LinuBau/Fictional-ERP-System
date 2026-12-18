package erp.pilot.music;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.audit.ListAuditLogWorkflow;
import erp.fw.auth.AuthService;
import erp.fw.auth.AuthSessionOutput;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.PasswordHasher;
import erp.fw.core.DomainError;
import erp.fw.core.Role;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.db.PostgresTestSupport;
import erp.pilot.music.model.CatalogModels.CartView;
import erp.pilot.music.model.CatalogModels.CatalogPage;
import erp.pilot.music.model.CatalogModels.InvoiceView;
import erp.pilot.music.model.CatalogModels.OrderConfirmation;
import erp.pilot.music.model.CatalogModels.TrackFilter;
import erp.pilot.music.model.Track;
import erp.pilot.music.workflows.CreateTrackWorkflow;
import erp.pilot.music.workflows.DeleteTrackWorkflow;
import erp.pilot.music.workflows.GetCartWorkflow;
import erp.pilot.music.workflows.GetInvoiceWorkflow;
import erp.pilot.music.workflows.GetTrackWorkflow;
import erp.pilot.music.workflows.ImportCsvCatalogWorkflow;
import erp.pilot.music.workflows.PlaceOrderWorkflow;
import erp.pilot.music.workflows.SearchCatalogWorkflow;
import erp.pilot.music.workflows.TrackMapper.TrackPayload;
import erp.pilot.music.workflows.UpdateTrackWorkflow;
import erp.pilot.music.workflows.UpsertCartItemWorkflow;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("db")
class MusicPilotWorkflowsTest {

    private static DatabaseConfig dbConfig;
    private static HikariDataSource dataSource;

    private WorkflowEngine engine;
    private AuthService authService;
    private PasswordHasher passwordHasher;

    private final SearchCatalogWorkflow searchCatalog = new SearchCatalogWorkflow();
    private final GetTrackWorkflow getTrack = new GetTrackWorkflow();
    private final CreateTrackWorkflow createTrack = new CreateTrackWorkflow();
    private final UpdateTrackWorkflow updateTrack = new UpdateTrackWorkflow();
    private final DeleteTrackWorkflow deleteTrack = new DeleteTrackWorkflow();
    private final ImportCsvCatalogWorkflow importCsv = new ImportCsvCatalogWorkflow();
    private final GetCartWorkflow getCart = new GetCartWorkflow();
    private final UpsertCartItemWorkflow upsertCart = new UpsertCartItemWorkflow();
    private final PlaceOrderWorkflow placeOrder = new PlaceOrderWorkflow();
    private final GetInvoiceWorkflow getInvoice = new GetInvoiceWorkflow();
    private final ListAuditLogWorkflow listAudit = new ListAuditLogWorkflow();

    @BeforeAll
    static void setUpPool() throws Exception {
        dbConfig = PostgresTestSupport.configWithMaxPool(10);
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
    void importsLegacySongsCsvAtomicallyAndRollsBackMalformedCsv() throws Exception {
        AuthSessionOutput emp = seedAndLoginEmployee("emp_csv");
        Path legacyCsv = Path.of("legacy", "Programmieren 3 Gruppe 4", "Songs.csv");
        assertTrue(Files.isRegularFile(legacyCsv), "Legacy Songs.csv must exist in repo");
        String csvContent = Files.readString(legacyCsv, StandardCharsets.UTF_8);

        // Malformed CSV must roll back atomically (0 tracks inserted)
        String badCsv = "1,Artist,Album,Title,A1,B1,9.99,19.99,0.99,5.00,10.00,0.50,Rock,true,10,5,mbid-ok\n"
                + "2,BrokenLineOnlyThreeCols,Bad";
        WorkflowResult<ImportCsvCatalogWorkflow.ImportSummary> badRes = engine.execute(
                postReq(emp, Optional.empty()), importCsv,
                new ImportCsvCatalogWorkflow.Input(badCsv, "bad.csv"));
        assertInstanceOf(DomainError.ValidationFailed.class, assertFailure(badRes));

        CatalogPage emptyCatalog = assertSuccess(engine.execute(getReq(emp), searchCatalog, TrackFilter.all()));
        assertEquals(0, emptyCatalog.totalHits(), "Failed CSV import must roll back completely");

        // Real legacy 107-row Songs.csv imports cleanly
        ImportCsvCatalogWorkflow.ImportSummary summary = assertSuccess(engine.execute(
                postReq(emp, Optional.empty()), importCsv,
                new ImportCsvCatalogWorkflow.Input(csvContent, "Songs.csv")));
        assertEquals(107, summary.importedRows());

        CatalogPage rockPage = assertSuccess(engine.execute(
                getReq(emp), searchCatalog,
                new TrackFilter("", "", "", "Rock", true, true, true, null, null, 200, 0)));
        assertTrue(rockPage.totalHits() > 5);
        assertFalse(rockPage.distinctArtists().isEmpty());
    }

    @Test
    void employeeCrudAllowsZeroStockPreservesDuplicateTitlesDetectsVersionConflictAndAudits() throws Exception {
        AuthSessionOutput emp = seedAndLoginEmployee("emp_crud");

        // Create two tracks with the EXACT same song title (legacy TreeMap dropped duplicates!) and 0 vinyl stock
        Track t1 = assertSuccess(engine.execute(postReq(emp, Optional.empty()), createTrack,
                samplePayload("mbid-1", "Artist One", "Album A", "Same Title", 5, 0)));
        Track t2 = assertSuccess(engine.execute(postReq(emp, Optional.empty()), createTrack,
                samplePayload("mbid-2", "Artist Two", "Album B", "Same Title", 3, 0)));

        CatalogPage search = assertSuccess(engine.execute(getReq(emp), searchCatalog,
                new TrackFilter("Same Title", "", "", "", true, true, true, null, null, 50, 0)));
        assertEquals(2, search.totalHits(), "Duplicate song titles must both appear in catalog search");

        // Update t1 (version 1 -> 2)
        Track updated = assertSuccess(engine.execute(postReq(emp, Optional.empty()), updateTrack,
                new UpdateTrackWorkflow.Input(t1.id(), 1,
                        samplePayload("mbid-1", "Artist One", "Album A", "Updated Title", 0, 4))));
        assertEquals(2, updated.version());
        assertEquals(0, updated.cdStock());
        assertEquals(4, updated.vinylStock());

        // Stale optimistic version (expectedVersion=1) must fail with Conflict
        WorkflowResult<Track> staleRes = engine.execute(postReq(emp, Optional.empty()), updateTrack,
                new UpdateTrackWorkflow.Input(t1.id(), 1,
                        samplePayload("mbid-1", "Artist One", "Album A", "Stale", 1, 1)));
        assertInstanceOf(DomainError.Conflict.class, assertFailure(staleRes));

        // Delete t2
        assertSuccess(engine.execute(postReq(emp, Optional.empty()), deleteTrack, t2.id()));

        // Audit log contains CREATE x2, UPDATE x1, DELETE x1
        ListAuditLogWorkflow.AuditLogPage auditPage =
                assertSuccess(engine.execute(getReq(emp), listAudit, new ListAuditLogWorkflow.Input(50, 0)));
        assertTrue(auditPage.totalCount() >= 4);
    }

    @Test
    void cartCheckoutUsesRetailListPricesDeductsStockIsIdempotentAndEnforcesInvoiceOwnership() throws Exception {
        AuthSessionOutput emp = seedAndLoginEmployee("emp_shop");
        AuthSessionOutput custA = assertSuccess(
                authService.registerCustomer("127.0.0.1", "cust_a", "Pass12345!", "Pass12345!", "en"));
        AuthSessionOutput custB = assertSuccess(
                authService.registerCustomer("127.0.0.1", "cust_b", "Pass12345!", "Pass12345!", "de"));

        // Track: CD list=10.99, Vinyl list=19.99, MP3 list=0.99 (cost=0.49!), stock: 10 CDs, 5 Vinyls
        Track track = assertSuccess(engine.execute(postReq(emp, Optional.empty()), createTrack,
                new TrackPayload("mbid-checkout", "The Beatles", "Abbey Road", "Come Together", "Rock",
                        "A1", "B1",
                        new BigDecimal("10.99"), new BigDecimal("19.99"), new BigDecimal("0.99"),
                        new BigDecimal("6.00"), new BigDecimal("12.00"), new BigDecimal("0.49"),
                        10, 5, true)));

        // Customer A adds 2 CDs + 1 Vinyl + 1 MP3 -> 2*10.99 + 1*19.99 + 0.99 = 42.96
        assertSuccess(engine.execute(postReq(custA, Optional.empty()), upsertCart,
                new UpsertCartItemWorkflow.Input(track.id(), 2, 1, true)));

        CartView cart = assertSuccess(engine.execute(getReq(custA), getCart, null));
        assertEquals(new BigDecimal("42.96"), cart.grandTotal());

        // Idempotent checkout + duplicate submit replay
        UUID idemKey = UUID.randomUUID();
        WorkflowResult<OrderConfirmation> firstOrderRes = engine.execute(
                postReq(custA, Optional.of(idemKey)), placeOrder,
                new PlaceOrderWorkflow.Input("Alice Example", "Main Street 42, Berlin"));
        WorkflowResult.Success<OrderConfirmation> firstOrder = assertSuccessWrapper(firstOrderRes);
        assertFalse(firstOrder.replayedFromIdempotency());
        assertEquals(new BigDecimal("42.96"), firstOrder.value().totalAmount());
        assertEquals(3, firstOrder.value().lineCount());

        WorkflowResult<OrderConfirmation> replayOrderRes = engine.execute(
                postReq(custA, Optional.of(idemKey)), placeOrder,
                new PlaceOrderWorkflow.Input("Alice Example", "Main Street 42, Berlin"));
        WorkflowResult.Success<OrderConfirmation> replayOrder = assertSuccessWrapper(replayOrderRes);
        assertTrue(replayOrder.replayedFromIdempotency());
        assertEquals(firstOrder.value().orderId(), replayOrder.value().orderId());

        // Stock deducted exactly once: 10-2=8 CDs, 5-1=4 Vinyls
        Track afterOrder = assertSuccess(engine.execute(getReq(emp), getTrack, track.id()));
        assertEquals(8, afterOrder.cdStock());
        assertEquals(4, afterOrder.vinylStock());

        // Invoice ownership: Customer A & Employee can view; Customer B gets Forbidden
        InvoiceView invA = assertSuccess(engine.execute(getReq(custA), getInvoice, firstOrder.value().orderId()));
        assertEquals(new BigDecimal("42.96"), invA.totalAmount());
        assertTrue(invA.toPlainText().contains("42.96 EUR"));

        assertSuccess(engine.execute(getReq(emp), getInvoice, firstOrder.value().orderId()));
        assertInstanceOf(DomainError.Forbidden.class,
                assertFailure(engine.execute(getReq(custB), getInvoice, firstOrder.value().orderId())));
    }

    private AuthSessionOutput seedAndLoginEmployee(String username) throws Exception {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, username);
            ps.setString(3, passwordHasher.hash("EmpPass123!"));
            ps.setString(4, Role.EMPLOYEE.name());
            ps.setString(5, "de");
            ps.executeUpdate();
            conn.commit();
        }
        return assertSuccess(authService.login("127.0.0.1", username, "EmpPass123!", Locale.GERMAN));
    }

    private static TrackPayload samplePayload(
            String mbid, String artist, String album, String title, int cdStock, int vinylStock) {
        return new TrackPayload(
                mbid, artist, album, title, "Rock", "A1", "B1",
                new BigDecimal("10.99"), new BigDecimal("19.99"), new BigDecimal("0.99"),
                new BigDecimal("6.00"), new BigDecimal("12.00"), new BigDecimal("0.49"),
                cdStock, vinylStock, true
        );
    }

    private static WorkflowRequest getReq(AuthSessionOutput session) {
        return WorkflowRequest.authenticatedGet(session.rawSessionToken(), Locale.GERMAN);
    }

    private static WorkflowRequest postReq(AuthSessionOutput session, Optional<UUID> idemKey) {
        return WorkflowRequest.authenticatedPost(session.rawSessionToken(), session.csrfSecret(), idemKey, Locale.GERMAN);
    }

    private static <T> WorkflowResult.Success<T> assertSuccessWrapper(WorkflowResult<T> result) {
        if (result instanceof WorkflowResult.Success<T> s) {
            return s;
        }
        throw new AssertionError("Expected Success but got: " + result);
    }

    private static <T> T assertSuccess(WorkflowResult<T> result) {
        return assertSuccessWrapper(result).value();
    }

    private static <T> DomainError assertFailure(WorkflowResult<T> result) {
        if (result instanceof WorkflowResult.Failure<T> f) {
            return f.error();
        }
        throw new AssertionError("Expected Failure but got: " + result);
    }
}
