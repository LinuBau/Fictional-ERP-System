package erp.load;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.auth.AuthService;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.PasswordHasher;
import erp.fw.auth.TokenCrypto;
import erp.fw.core.DomainError;
import erp.fw.core.Role;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.db.PostgresTestSupport;
import erp.fw.web.ErpWebServer;
import erp.pilot.music.model.CatalogModels.OrderConfirmation;
import erp.pilot.music.web.MusicPilotWebModule;
import erp.pilot.music.workflows.PlaceOrderWorkflow;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordingStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tier 4 Virtual-Thread Concurrency, Oversell Protection, Deadlock-Free Ordering & JFR Carrier-Pinning Suite.
 */
@Tag("load")
class VirtualThreadConcurrencyLoadTest {

    private static final Logger LOG = LoggerFactory.getLogger(VirtualThreadConcurrencyLoadTest.class);

    private static DatabaseConfig dbConfig;
    private static HikariDataSource dataSource;
    private static WorkflowEngine engine;
    private static ErpWebServer server;
    private static String baseUrl;

    private record SeededSession(UUID userId, String rawToken, String csrfSecret) {
    }

    @BeforeAll
    static void startEnvironment() throws Exception {
        // Bounded 20-connection HikariCP pool shared across hundreds/thousands of virtual threads
        dbConfig = new DatabaseConfig(
                PostgresTestSupport.baseConfig().jdbcUrl(),
                PostgresTestSupport.baseConfig().username(),
                PostgresTestSupport.baseConfig().password(),
                20,
                4,
                Duration.ofSeconds(10),
                Duration.ofSeconds(3),
                Duration.ofSeconds(5)
        );
        dataSource = DataSourceFactory.create(dbConfig);
        try (Connection conn = dataSource.getConnection()) {
            PostgresTestSupport.resetSchemas(conn);
        }
        DatabaseMigrator.migrate(dataSource);

        engine = new WorkflowEngine(dataSource, dbConfig, new ConcurrencyGate(4, 32, Duration.ofSeconds(2)));
        AuthService authService = new AuthService(engine, new PasswordHasher(2048, 1, 1, 4));
        server = new ErpWebServer(authService, engine, false, List.of(new MusicPilotWebModule(engine)));
        int port = server.start(0);
        baseUrl = "http://localhost:" + port;
    }

    @AfterAll
    static void stopEnvironment() {
        if (server != null) {
            server.close();
        }
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void cleanDb() throws Exception {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE music.order_lines, music.orders, music.cart_items, music.tracks, "
                    + "fw.workflow_audit_log, fw.idempotency_keys, fw.sessions, fw.users RESTART IDENTITY CASCADE");
            conn.commit();
        }
    }

    @Test
    void flashSale500VirtualThreadsRacingFor25CdsHasZeroOversell() throws Exception {
        final int totalBuyers = 500;
        final int initialStock = 25;

        long hotTrackId = seedTrack("Hot Limited Vinyl/CD", "Queen", initialStock, 0);
        List<SeededSession> buyers = seedCustomerSessionsWithCart(totalBuyers, List.of(hotTrackId));

        PlaceOrderWorkflow placeOrder = new PlaceOrderWorkflow();
        CountDownLatch startGun = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger cleanConflicts = new AtomicInteger();

        long t0 = System.nanoTime();
        try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Void>> tasks = new ArrayList<>(totalBuyers);
            for (int i = 0; i < totalBuyers; i++) {
                SeededSession buyer = buyers.get(i);
                int buyerIdx = i;
                tasks.add(() -> {
                    startGun.await();
                    WorkflowRequest req = WorkflowRequest.authenticatedPost(
                            buyer.rawToken(), buyer.csrfSecret(), Optional.of(UUID.randomUUID()), Locale.ENGLISH);
                    WorkflowResult<OrderConfirmation> res = engine.execute(
                            req, placeOrder, new PlaceOrderWorkflow.Input("Buyer " + buyerIdx, "Street " + buyerIdx));
                    if (res instanceof WorkflowResult.Success<OrderConfirmation>) {
                        succeeded.incrementAndGet();
                    } else if (res instanceof WorkflowResult.Failure<OrderConfirmation> f
                            && f.error() instanceof DomainError.Conflict) {
                        cleanConflicts.incrementAndGet();
                    } else {
                        throw new AssertionError("Unexpected workflow outcome: " + res);
                    }
                    return null;
                });
            }

            List<Future<Void>> futures = new ArrayList<>(totalBuyers);
            for (Callable<Void> task : tasks) {
                futures.add(vThreads.submit(task));
            }
            startGun.countDown();
            for (Future<Void> f : futures) {
                f.get();
            }
        }
        long elapsedMs = Duration.ofNanos(System.nanoTime() - t0).toMillis();

        LOG.info("Flash-Sale 500 VT Benchmark: succeeded={}, cleanConflicts={}, elapsed={}ms, activePoolConns={}",
                succeeded.get(), cleanConflicts.get(), elapsedMs,
                dataSource.getHikariPoolMXBean().getActiveConnections());

        assertEquals(initialStock, succeeded.get(), "Exactly 25 orders must succeed");
        assertEquals(totalBuyers - initialStock, cleanConflicts.get(), "Remaining 475 buyers must get clean Conflict");
        assertEquals(0, readCdStock(hotTrackId), "Final CD stock must be exactly 0 (zero oversell)");
        assertEquals(initialStock, countRows("music.orders"));
        assertEquals(initialStock, countRows("fw.workflow_audit_log"));
        assertEquals(0, dataSource.getHikariPoolMXBean().getActiveConnections());
    }

    @Test
    void overlappingMultiTrackCartsLockInAscendingOrderWithZeroDeadlocks() throws Exception {
        final int trackCount = 5;
        final int buyersCount = 40;
        final int stockPerTrack = 100;

        List<Long> trackIds = new ArrayList<>();
        for (int i = 0; i < trackCount; i++) {
            trackIds.add(seedTrack("Overlap Track " + i, "Artist " + i, stockPerTrack, 0));
        }

        // Seed 40 buyers with overlapping carts inserted in alternating ascending & descending orders
        List<SeededSession> buyers = new ArrayList<>(buyersCount);
        for (int i = 0; i < buyersCount; i++) {
            List<Long> cartTracks = new ArrayList<>(trackIds);
            if (i % 2 == 1) {
                Collections.reverse(cartTracks);
            }
            buyers.addAll(seedCustomerSessionsWithCart(1, cartTracks, "overlap_buyer_" + i));
        }

        PlaceOrderWorkflow placeOrder = new PlaceOrderWorkflow();
        CountDownLatch startGun = new CountDownLatch(1);

        try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<WorkflowResult<OrderConfirmation>>> futures = new ArrayList<>(buyersCount);
            for (int i = 0; i < buyersCount; i++) {
                SeededSession buyer = buyers.get(i);
                int idx = i;
                futures.add(vThreads.submit(() -> {
                    startGun.await();
                    WorkflowRequest req = WorkflowRequest.authenticatedPost(
                            buyer.rawToken(), buyer.csrfSecret(), Optional.of(UUID.randomUUID()), Locale.GERMAN);
                    return engine.execute(req, placeOrder,
                            new PlaceOrderWorkflow.Input("Overlap " + idx, "Allee " + idx));
                }));
            }
            startGun.countDown();
            for (Future<WorkflowResult<OrderConfirmation>> f : futures) {
                WorkflowResult<OrderConfirmation> res = f.get();
                assertTrue(res instanceof WorkflowResult.Success<OrderConfirmation>,
                        "Ascending FOR UPDATE lock order must prevent deadlocks, got: " + res);
            }
        }

        for (long id : trackIds) {
            assertEquals(stockPerTrack - buyersCount, readCdStock(id),
                    "Every track must have exact stock deducted across all 40 overlapping checkouts");
        }
    }

    @Test
    void mixed1000VirtualThreadHttpWorkloadAchievesZeroJfrCarrierPinning() throws Exception {
        for (int i = 0; i < 40; i++) {
            seedTrack("Catalog Song " + i, "Band " + (i % 8), 50, 20);
        }

        List<SeededSession> customers = seedCustomerSessionsWithCart(40, List.of());
        List<SeededSession> employees = seedSessions(5, Role.EMPLOYEE, "load_emp_");

        AtomicInteger pinnedEventsInAppOrJdbc = new AtomicInteger();
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>(1000));

        final int totalRequests = 1000;
        HttpClient httpClient = HttpClient.newBuilder()
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .connectTimeout(Duration.ofSeconds(5))
                .build();

        long t0;
        try (RecordingStream rs = new RecordingStream()) {
            rs.enable("jdk.VirtualThreadPinned").withThreshold(Duration.ofMillis(20));
            rs.onEvent("jdk.VirtualThreadPinned", event -> {
                RecordedStackTrace stack = event.getStackTrace();
                if (stack != null) {
                    for (RecordedFrame frame : stack.getFrames()) {
                        String cls = frame.getMethod().getType().getName();
                        if (cls.startsWith("erp.")
                                || cls.startsWith("org.postgresql.")
                                || cls.startsWith("com.zaxxer.hikari.")) {
                            pinnedEventsInAppOrJdbc.incrementAndGet();
                            LOG.warn("Detected VirtualThreadPinned ({}ms) in {}",
                                    event.getDuration().toMillis(), cls);
                            break;
                        }
                    }
                }
            });
            rs.startAsync();

            t0 = System.nanoTime();
            try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<Void>> futures = new ArrayList<>(totalRequests);
                for (int i = 0; i < totalRequests; i++) {
                    final int reqIdx = i;
                    futures.add(vThreads.submit(() -> {
                        String path;
                        SeededSession session;
                        if (reqIdx % 20 == 0) {
                            path = "/audit";
                            session = employees.get(reqIdx % employees.size());
                        } else if (reqIdx % 10 == 0) {
                            path = "/dashboard";
                            session = customers.get(reqIdx % customers.size());
                        } else {
                            path = "/music/catalog?filtered=1&artist=Band&cd=1&vinyl=1&mp3=1";
                            session = customers.get(reqIdx % customers.size());
                        }

                        long reqStart = System.nanoTime();
                        HttpResponse<String> response = httpClient.send(
                                HttpRequest.newBuilder(URI.create(baseUrl + path))
                                        .header("Cookie", ErpWebServer.SESSION_COOKIE + "=" + session.rawToken())
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
                        long reqMs = Duration.ofNanos(System.nanoTime() - reqStart).toMillis();
                        latenciesMs.add(reqMs);

                        assertEquals(200, response.statusCode(), "Expected 200 OK for " + path);
                        assertEquals("true", response.headers().firstValue("X-Virtual-Thread").orElse("false"));
                        return null;
                    }));
                }

                for (Future<Void> f : futures) {
                    f.get();
                }
            }
        }

        long totalMs = Math.max(1L, Duration.ofNanos(System.nanoTime() - t0).toMillis());
        Collections.sort(latenciesMs);
        long p50 = latenciesMs.get((int) (latenciesMs.size() * 0.50));
        long p95 = latenciesMs.get((int) (latenciesMs.size() * 0.95));
        long p99 = latenciesMs.get((int) (latenciesMs.size() * 0.99));
        double rps = (totalRequests * 1000.0) / totalMs;

        LOG.info("1,000-VT Mixed HTTP Benchmark: total={}ms, throughput={} req/s, p50={}ms, p95={}ms, p99={}ms, pinnedEvents={}",
                totalMs, String.format(Locale.ROOT, "%.1f", rps), p50, p95, p99, pinnedEventsInAppOrJdbc.get());

        assertEquals(totalRequests, latenciesMs.size());
        assertEquals(0, pinnedEventsInAppOrJdbc.get(),
                "Zero VirtualThreadPinned (>=20ms) events allowed in erp.*, pgjdbc, or HikariCP");
        assertEquals(0, dataSource.getHikariPoolMXBean().getActiveConnections());
    }

    private long seedTrack(String title, String artist, int cdStock, int vinylStock) throws Exception {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO music.tracks (artist, album, song_title, genre, "
                             + "cd_list_price, vinyl_list_price, mp3_list_price, "
                             + "cd_cost_price, vinyl_cost_price, mp3_cost_price, "
                             + "cd_stock, vinyl_stock, mp3_available) "
                             + "VALUES (?, 'Load Album', ?, 'Rock', 10.99, 19.99, 0.99, 6.00, 12.00, 0.49, ?, ?, TRUE) "
                             + "RETURNING id")) {
            ps.setString(1, artist);
            ps.setString(2, title);
            ps.setInt(3, cdStock);
            ps.setInt(4, vinylStock);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                long id = rs.getLong(1);
                conn.commit();
                return id;
            }
        }
    }

    private List<SeededSession> seedCustomerSessionsWithCart(int count, List<Long> trackIds) throws Exception {
        return seedCustomerSessionsWithCart(count, trackIds, "load_buyer_");
    }

    private List<SeededSession> seedCustomerSessionsWithCart(int count, List<Long> trackIds, String prefix)
            throws Exception {
        List<SeededSession> sessions = seedSessions(count, Role.CUSTOMER, prefix);
        if (!trackIds.isEmpty()) {
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO music.cart_items (user_id, track_id, cd_qty, vinyl_qty, buy_mp3) "
                                 + "VALUES (?, ?, 1, 0, FALSE)")) {
                for (SeededSession s : sessions) {
                    for (long tid : trackIds) {
                        ps.setObject(1, s.userId());
                        ps.setLong(2, tid);
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
                conn.commit();
            }
        }
        return sessions;
    }

    private List<SeededSession> seedSessions(int count, Role role, String prefix) throws Exception {
        List<SeededSession> sessions = new ArrayList<>(count);
        Instant expires = Instant.now().plus(4, ChronoUnit.HOURS);
        try (Connection conn = dataSource.getConnection();
             PreparedStatement userPs = conn.prepareStatement(
                     "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)");
             PreparedStatement sessPs = conn.prepareStatement(
                     "INSERT INTO fw.sessions (token_hash, user_id, csrf_secret, expires_at) VALUES (?, ?, ?, ?)")) {
            for (int i = 0; i < count; i++) {
                UUID userId = UUID.randomUUID();
                String rawToken = TokenCrypto.generateOpaqueToken();
                String csrf = TokenCrypto.generateOpaqueToken();

                userPs.setObject(1, userId);
                userPs.setString(2, prefix + i + "_" + userId.toString().substring(0, 6));
                userPs.setString(3, "argon2id-load-seed");
                userPs.setString(4, role.name());
                userPs.setString(5, "en");
                userPs.addBatch();

                sessPs.setBytes(1, TokenCrypto.sha256(rawToken));
                sessPs.setObject(2, userId);
                sessPs.setString(3, csrf);
                sessPs.setTimestamp(4, Timestamp.from(expires));
                sessPs.addBatch();

                sessions.add(new SeededSession(userId, rawToken, csrf));
            }
            userPs.executeBatch();
            sessPs.executeBatch();
            conn.commit();
        }
        return sessions;
    }

    private int readCdStock(long trackId) throws Exception {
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

    private int countRows(String table) throws Exception {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            int count = rs.getInt(1);
            conn.rollback();
            return count;
        }
    }
}
