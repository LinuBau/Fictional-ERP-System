package erp.fw.core;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.audit.AuditAction;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.TokenCrypto;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.db.PostgresTestSupport;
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
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("db")
class WorkflowEngineTest {

    private static DatabaseConfig dbConfig;
    private static HikariDataSource dataSource;

    private WorkflowEngine engine;

    record CreateTrackInput(String title, String artist, int cdStock, boolean failAfterInsert) {
    }

    record TrackCreated(long trackId, String title, String executedBy, String resolvedLocale) {
    }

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
        engine = new WorkflowEngine(dataSource, dbConfig, new ConcurrencyGate());
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE music.order_lines, music.orders, music.cart_items, music.tracks, "
                    + "fw.workflow_audit_log, fw.idempotency_keys, fw.sessions, fw.users RESTART IDENTITY CASCADE");
            conn.commit();
        }
    }

    @Test
    void commitsDomainMutationAndFlushesJsonbAuditAtomically() throws Exception {
        TestSession employee = seedUserAndSession("emp_anna", Role.EMPLOYEE, "sv");

        Workflow<CreateTrackInput, TrackCreated> createWorkflow = buildCreateTrackWorkflow(
                WorkflowSpec.authenticatedWrite("music.track.create", Set.of(Role.EMPLOYEE, Role.ADMIN)),
                new AtomicInteger()
        );

        WorkflowRequest req = WorkflowRequest.authenticatedPost(
                employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN);
        WorkflowResult<TrackCreated> result = engine.execute(
                req, createWorkflow, new CreateTrackInput("Starman", "David Bowie", 12, false));

        WorkflowResult.Success<TrackCreated> success = assertSuccess(result);
        assertFalse(success.replayedFromIdempotency());
        assertEquals("emp_anna", success.value().executedBy());
        assertEquals("sv", success.value().resolvedLocale());

        assertEquals(1, countRows("music.tracks"));
        assertEquals(1, countRows("fw.workflow_audit_log"));

        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "SELECT workflow_id, action, after_state->>'title' FROM fw.workflow_audit_log");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            assertEquals("music.track.create", rs.getString(1));
            assertEquals("CREATE", rs.getString(2));
            assertEquals("Starman", rs.getString(3));
            conn.rollback();
        }
    }

    @Test
    void rollsBackDomainWritesAuditAndIdempotencyOnDomainOrUnexpectedFailure() throws Exception {
        TestSession employee = seedUserAndSession("emp_bob", Role.EMPLOYEE, "de");
        UUID idemKey = UUID.randomUUID();

        Workflow<CreateTrackInput, TrackCreated> idempotentCreate = buildCreateTrackWorkflow(
                WorkflowSpec.idempotentWrite("music.track.create_idem", Set.of(Role.EMPLOYEE)),
                new AtomicInteger()
        );

        // 1) DomainException mid-transaction after INSERT + audit stage -> full rollback
        WorkflowRequest domainFailReq = WorkflowRequest.authenticatedPost(
                employee.rawToken(), employee.csrfSecret(), Optional.of(idemKey), Locale.GERMAN);
        WorkflowResult<TrackCreated> domainFailure = engine.execute(
                domainFailReq, idempotentCreate, new CreateTrackInput("Yellow", "Coldplay", 5, true));

        DomainError domainErr = assertFailure(domainFailure);
        assertInstanceOf(DomainError.Conflict.class, domainErr);
        assertEquals(0, countRows("music.tracks"));
        assertEquals(0, countRows("fw.workflow_audit_log"));
        assertEquals(0, countRows("fw.idempotency_keys"));

        // 2) Unexpected RuntimeException mid-transaction -> full rollback & WorkflowExecutionException
        Workflow<CreateTrackInput, TrackCreated> crashingWorkflow = new Workflow<>() {
            @Override
            public WorkflowSpec spec() {
                return WorkflowSpec.authenticatedWrite("music.track.crash", Set.of(Role.EMPLOYEE));
            }

            @Override
            public Class<TrackCreated> outputType() {
                return TrackCreated.class;
            }

            @Override
            public TrackCreated execute(WorkflowContext ctx, TxContext tx, CreateTrackInput input) throws SQLException {
                insertTrack(tx.conn(), input.title(), input.artist(), input.cdStock());
                tx.recordAudit("music.tracks", "1", AuditAction.CREATE, null, input);
                throw new IllegalStateException("simulated crash");
            }
        };

        WorkflowRequest crashReq = WorkflowRequest.authenticatedPost(
                employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN);
        assertThrows(WorkflowExecutionException.class, () ->
                engine.execute(crashReq, crashingWorkflow, new CreateTrackInput("Crash", "Test", 1, false)));

        assertEquals(0, countRows("music.tracks"));
        assertEquals(0, countRows("fw.workflow_audit_log"));
    }

    @Test
    void enforcesZeroMsSessionRevocationUserBanCsrfAndRoleAuthorization() throws Exception {
        TestSession customer = seedUserAndSession("cust_clara", Role.CUSTOMER, "en");
        TestSession employee = seedUserAndSession("emp_dan", Role.EMPLOYEE, "de");

        Workflow<CreateTrackInput, TrackCreated> employeeOnly = buildCreateTrackWorkflow(
                WorkflowSpec.authenticatedWrite("music.track.create", Set.of(Role.EMPLOYEE)),
                new AtomicInteger()
        );

        // 1) Anonymous request rejected pre-DB
        WorkflowResult<TrackCreated> anonRes = engine.execute(
                WorkflowRequest.anonymous("127.0.0.1", Locale.ENGLISH),
                employeeOnly,
                new CreateTrackInput("A", "B", 1, false)
        );
        assertInstanceOf(DomainError.Unauthorized.class, assertFailure(anonRes));

        // 2) Wrong CSRF secret rejected with Forbidden
        WorkflowResult<TrackCreated> badCsrfRes = engine.execute(
                WorkflowRequest.authenticatedPost(employee.rawToken(), "wrong-csrf-token", Optional.empty(), Locale.GERMAN),
                employeeOnly,
                new CreateTrackInput("A", "B", 1, false)
        );
        assertInstanceOf(DomainError.Forbidden.class, assertFailure(badCsrfRes));

        // 3) Customer role calling Employee workflow rejected with Forbidden
        WorkflowResult<TrackCreated> wrongRoleRes = engine.execute(
                WorkflowRequest.authenticatedPost(customer.rawToken(), customer.csrfSecret(), Optional.empty(), Locale.ENGLISH),
                employeeOnly,
                new CreateTrackInput("A", "B", 1, false)
        );
        assertInstanceOf(DomainError.Forbidden.class, assertFailure(wrongRoleRes));

        // 4) Revoke employee session -> very next request (0ms lag) fails with Unauthorized
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "UPDATE fw.sessions SET revoked_at = NOW() WHERE token_hash = ?")) {
            ps.setBytes(1, TokenCrypto.sha256(employee.rawToken()));
            ps.executeUpdate();
            conn.commit();
        }

        WorkflowResult<TrackCreated> revokedRes = engine.execute(
                WorkflowRequest.authenticatedPost(employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN),
                employeeOnly,
                new CreateTrackInput("A", "B", 1, false)
        );
        assertInstanceOf(DomainError.Unauthorized.class, assertFailure(revokedRes));

        // 5) Deactivate customer user -> very next request on active session fails with Unauthorized
        Workflow<Void, String> customerRead = new Workflow<>() {
            @Override
            public WorkflowSpec spec() {
                return WorkflowSpec.authenticatedRead("music.catalog.ping", Set.of(Role.CUSTOMER));
            }

            @Override
            public Class<String> outputType() {
                return String.class;
            }

            @Override
            public String execute(WorkflowContext ctx, TxContext tx, Void input) {
                return ctx.requireCaller().username();
            }
        };

        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE fw.users SET is_active = FALSE WHERE id = ?")) {
            ps.setObject(1, customer.userId());
            ps.executeUpdate();
            conn.commit();
        }

        WorkflowResult<String> bannedRes = engine.execute(
                WorkflowRequest.authenticatedGet(customer.rawToken(), Locale.ENGLISH),
                customerRead,
                null
        );
        assertInstanceOf(DomainError.Unauthorized.class, assertFailure(bannedRes));
    }

    @Test
    void enforcesStageAPerUserConcurrencyGateWithoutBlockingOtherUsers() throws Exception {
        WorkflowEngine gatedEngine = new WorkflowEngine(
                dataSource, dbConfig, new ConcurrencyGate(1, 4, Duration.ZERO));

        TestSession userA = seedUserAndSession("user_a", Role.EMPLOYEE, "de");
        TestSession userB = seedUserAndSession("user_b", Role.EMPLOYEE, "de");

        CountDownLatch enteredTx = new CountDownLatch(1);
        CountDownLatch releaseTx = new CountDownLatch(1);

        Workflow<Void, String> holdingWrite = new Workflow<>() {
            @Override
            public WorkflowSpec spec() {
                return WorkflowSpec.authenticatedWrite("test.hold", Set.of(Role.EMPLOYEE));
            }

            @Override
            public Class<String> outputType() {
                return String.class;
            }

            @Override
            public String execute(WorkflowContext ctx, TxContext tx, Void input) {
                if ("user_a".equals(ctx.requireCaller().username())) {
                    enteredTx.countDown();
                    try {
                        assertTrue(releaseTx.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return ctx.requireCaller().username();
            }
        };

        try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<WorkflowResult<String>> firstUserA = vThreads.submit(() ->
                    gatedEngine.execute(
                            WorkflowRequest.authenticatedPost(userA.rawToken(), userA.csrfSecret(), Optional.empty(), Locale.GERMAN),
                            holdingWrite,
                            null
                    ));

            assertTrue(enteredTx.await(5, TimeUnit.SECONDS));

            // User A's 2nd simultaneous write must be rejected at Stage A with RateLimited
            WorkflowResult<String> secondUserA = gatedEngine.execute(
                    WorkflowRequest.authenticatedPost(userA.rawToken(), userA.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    holdingWrite,
                    null
            );
            assertInstanceOf(DomainError.RateLimited.class, assertFailure(secondUserA));

            // User B's write succeeds immediately without waiting on User A
            WorkflowResult<String> userBRes = gatedEngine.execute(
                    WorkflowRequest.authenticatedPost(userB.rawToken(), userB.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    holdingWrite,
                    null
            );
            assertSuccess(userBRes);

            releaseTx.countDown();
            assertSuccess(firstUserA.get(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void idempotentMutationExecutesExactlyOnceUnder20ConcurrentVirtualThreadSubmits() throws Exception {
        // Use a wide gate here so all 20 virtual threads bypass Stage A throttling and race directly on PostgreSQL idempotency locks
        WorkflowEngine raceEngine = new WorkflowEngine(
                dataSource, dbConfig, new ConcurrencyGate(25, 25, Duration.ofSeconds(2)));
        TestSession employee = seedUserAndSession("emp_idem", Role.EMPLOYEE, "en");
        UUID sharedIdemKey = UUID.randomUUID();
        AtomicInteger executionCount = new AtomicInteger();

        Workflow<CreateTrackInput, TrackCreated> idempotentCreate = buildCreateTrackWorkflow(
                WorkflowSpec.idempotentWrite("music.track.create_idem", Set.of(Role.EMPLOYEE)),
                executionCount
        );

        int callers = 20;
        try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<WorkflowResult<TrackCreated>>> tasks = new ArrayList<>(callers);
            for (int i = 0; i < callers; i++) {
                tasks.add(() -> raceEngine.execute(
                        WorkflowRequest.authenticatedPost(
                                employee.rawToken(), employee.csrfSecret(), Optional.of(sharedIdemKey), Locale.ENGLISH),
                        idempotentCreate,
                        new CreateTrackInput("Bohemian Rhapsody", "Queen", 50, false)
                ));
            }

            List<Future<WorkflowResult<TrackCreated>>> futures = vThreads.invokeAll(tasks);
            int freshExecutions = 0;
            int replays = 0;
            Long expectedTrackId = null;

            for (Future<WorkflowResult<TrackCreated>> future : futures) {
                WorkflowResult.Success<TrackCreated> res = assertSuccess(future.get());
                if (res.replayedFromIdempotency()) {
                    replays++;
                } else {
                    freshExecutions++;
                }
                if (expectedTrackId == null) {
                    expectedTrackId = res.value().trackId();
                } else {
                    assertEquals(expectedTrackId, res.value().trackId());
                }
                assertEquals("Bohemian Rhapsody", res.value().title());
            }

            assertEquals(1, freshExecutions);
            assertEquals(callers - 1, replays);
        }

        assertEquals(1, executionCount.get());
        assertEquals(1, countRows("music.tracks"));
        assertEquals(1, countRows("fw.workflow_audit_log"));

        // Reusing the same idempotencyKey for a different workflow ID must fail with Conflict
        Workflow<CreateTrackInput, TrackCreated> differentWorkflow = buildCreateTrackWorkflow(
                WorkflowSpec.idempotentWrite("music.track.other_workflow", Set.of(Role.EMPLOYEE)),
                new AtomicInteger()
        );
        WorkflowResult<TrackCreated> mismatch = engine.execute(
                WorkflowRequest.authenticatedPost(
                        employee.rawToken(), employee.csrfSecret(), Optional.of(sharedIdemKey), Locale.ENGLISH),
                differentWorkflow,
                new CreateTrackInput("Other", "Artist", 1, false)
        );
        assertInstanceOf(DomainError.Conflict.class, assertFailure(mismatch));
    }

    @Test
    void retriesSerializable40001ConflictEnforcesLockTimeoutAndRecyclesSingleConnection() throws Exception {
        TestSession employee = seedUserAndSession("emp_tx", Role.EMPLOYEE, "de");

        // 1) Force a genuine PostgreSQL 40001 write-skew serialization conflict and verify automatic retry succeeds
        CyclicBarrier barrier = new CyclicBarrier(2);
        AtomicBoolean syncFirstWave = new AtomicBoolean(true);
        AtomicInteger totalInvocations = new AtomicInteger();

        Workflow<String, Integer> serializableAppend = new Workflow<>() {
            @Override
            public WorkflowSpec spec() {
                return new WorkflowSpec("music.track.serializable_seed",
                        TxMode.SERIALIZABLE_WRITE, true, Set.of(Role.EMPLOYEE), false, 3);
            }

            @Override
            public Class<Integer> outputType() {
                return Integer.class;
            }

            @Override
            public Integer execute(WorkflowContext ctx, TxContext tx, String title) throws SQLException {
                totalInvocations.incrementAndGet();
                int existingCount;
                try (Statement stmt = tx.conn().createStatement();
                     ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM music.tracks")) {
                    rs.next();
                    existingCount = rs.getInt(1);
                }

                if (syncFirstWave.get()) {
                    try {
                        barrier.await(2, TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                    } finally {
                        syncFirstWave.set(false);
                    }
                }

                insertTrack(tx.conn(), title + "#" + existingCount, "Queen", 10);
                return existingCount + 1;
            }
        };

        try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<WorkflowResult<Integer>> f1 = vThreads.submit(() -> engine.execute(
                    WorkflowRequest.authenticatedPost(employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    serializableAppend, "TrackA"));
            Future<WorkflowResult<Integer>> f2 = vThreads.submit(() -> engine.execute(
                    WorkflowRequest.authenticatedPost(employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    serializableAppend, "TrackB"));

            assertSuccess(f1.get(5, TimeUnit.SECONDS));
            assertSuccess(f2.get(5, TimeUnit.SECONDS));
        }
        assertEquals(2, countRows("music.tracks"));
        assertTrue(totalInvocations.get() >= 3, "At least one thread must have hit 40001 and retried");

        // 2) Verify 500ms SET LOCAL lock_timeout aborts cleanly with Conflict when a row lock is held
        long lockedTrackId;
        try (Connection locker = dataSource.getConnection()) {
            try (Statement stmt = locker.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT id FROM music.tracks ORDER BY id LIMIT 1 FOR UPDATE")) {
                assertTrue(rs.next());
                lockedTrackId = rs.getLong(1);
            }

            Workflow<Long, Void> contestedUpdate = new Workflow<>() {
                @Override
                public WorkflowSpec spec() {
                    return new WorkflowSpec("music.track.lock_test",
                            TxMode.READ_WRITE, true, Set.of(Role.EMPLOYEE), false, 0);
                }

                @Override
                public Class<Void> outputType() {
                    return Void.class;
                }

                @Override
                public Void execute(WorkflowContext ctx, TxContext tx, Long id) throws SQLException {
                    try (PreparedStatement ps = tx.conn().prepareStatement(
                            "UPDATE music.tracks SET cd_stock = cd_stock + 1 WHERE id = ?")) {
                        ps.setLong(1, id);
                        ps.executeUpdate();
                    }
                    return null;
                }
            };

            WorkflowResult<Void> lockTimeoutRes = engine.execute(
                    WorkflowRequest.authenticatedPost(employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    contestedUpdate, lockedTrackId);
            DomainError err = assertFailure(lockTimeoutRes);
            assertEquals(new DomainError.Conflict("error.tx.timeout"), err);

            locker.rollback();
        }

        // 3) Single-connection HikariCP pool (maxPoolSize=1) recycles READ_ONLY -> SERIALIZABLE_WRITE -> READ_WRITE cleanly
        DatabaseConfig singleConnCfg = PostgresTestSupport.configWithMaxPool(1);
        try (HikariDataSource singlePool = DataSourceFactory.create(singleConnCfg)) {
            WorkflowEngine singlePoolEngine = new WorkflowEngine(singlePool, singleConnCfg, new ConcurrencyGate());

            Workflow<Void, Integer> readOnlyCount = new Workflow<>() {
                @Override
                public WorkflowSpec spec() {
                    return WorkflowSpec.authenticatedRead("music.track.count", Set.of(Role.EMPLOYEE));
                }

                @Override
                public Class<Integer> outputType() {
                    return Integer.class;
                }

                @Override
                public Integer execute(WorkflowContext ctx, TxContext tx, Void input) throws SQLException {
                    try (Statement stmt = tx.conn().createStatement();
                         ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM music.tracks")) {
                        rs.next();
                        return rs.getInt(1);
                    }
                }
            };

            assertSuccess(singlePoolEngine.execute(
                    WorkflowRequest.authenticatedGet(employee.rawToken(), Locale.GERMAN), readOnlyCount, null));

            assertSuccess(singlePoolEngine.execute(
                    WorkflowRequest.authenticatedPost(employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    serializableAppend, "SinglePoolSerializable"));

            Workflow<CreateTrackInput, TrackCreated> standardWrite = buildCreateTrackWorkflow(
                    WorkflowSpec.authenticatedWrite("music.track.standard", Set.of(Role.EMPLOYEE)),
                    new AtomicInteger()
            );
            assertSuccess(singlePoolEngine.execute(
                    WorkflowRequest.authenticatedPost(employee.rawToken(), employee.csrfSecret(), Optional.empty(), Locale.GERMAN),
                    standardWrite, new CreateTrackInput("SinglePoolReadWrite", "Bowie", 3, false)));
        }
    }

    private static <T> WorkflowResult.Success<T> assertSuccess(WorkflowResult<T> result) {
        if (result instanceof WorkflowResult.Success<T> success) {
            return success;
        }
        throw new AssertionError("Expected WorkflowResult.Success but got: " + result);
    }

    private static <T> DomainError assertFailure(WorkflowResult<T> result) {
        if (result instanceof WorkflowResult.Failure<T> failure) {
            return failure.error();
        }
        throw new AssertionError("Expected WorkflowResult.Failure but got: " + result);
    }

    private Workflow<CreateTrackInput, TrackCreated> buildCreateTrackWorkflow(
            WorkflowSpec spec,
            AtomicInteger executionCounter
    ) {
        return new Workflow<>() {
            @Override
            public WorkflowSpec spec() {
                return spec;
            }

            @Override
            public Class<TrackCreated> outputType() {
                return TrackCreated.class;
            }

            @Override
            public TrackCreated execute(WorkflowContext ctx, TxContext tx, CreateTrackInput input) throws SQLException {
                executionCounter.incrementAndGet();
                long trackId = insertTrack(tx.conn(), input.title(), input.artist(), input.cdStock());
                TrackCreated out = new TrackCreated(
                        trackId,
                        input.title(),
                        ctx.requireCaller().username(),
                        ctx.locale().getLanguage()
                );
                tx.recordAudit("music.tracks", String.valueOf(trackId), AuditAction.CREATE, null, out);
                if (input.failAfterInsert()) {
                    throw new DomainException(new DomainError.Conflict("error.simulated_abort"));
                }
                return out;
            }
        };
    }

    private static long insertTrack(Connection conn, String title, String artist, int cdStock) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO music.tracks (artist, album, song_title, genre, "
                        + "cd_list_price, vinyl_list_price, mp3_list_price, "
                        + "cd_cost_price, vinyl_cost_price, mp3_cost_price, "
                        + "cd_stock, vinyl_stock, mp3_available) "
                        + "VALUES (?, 'Test Album', ?, 'Rock', 10.99, 19.99, 0.99, 7.99, 14.99, 0.89, ?, 0, TRUE) "
                        + "RETURNING id")) {
            ps.setString(1, artist);
            ps.setString(2, title);
            ps.setInt(3, cdStock);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        }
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

    private TestSession seedUserAndSession(String username, Role role, String locale) throws SQLException {
        UUID userId = UUID.randomUUID();
        String rawToken = TokenCrypto.generateOpaqueToken();
        byte[] tokenHash = TokenCrypto.sha256(rawToken);
        String csrfSecret = TokenCrypto.generateOpaqueToken();

        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement userPs = conn.prepareStatement(
                    "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
                userPs.setObject(1, userId);
                userPs.setString(2, username);
                userPs.setString(3, "argon2id-placeholder");
                userPs.setString(4, role.name());
                userPs.setString(5, locale);
                userPs.executeUpdate();
            }
            try (PreparedStatement sessPs = conn.prepareStatement(
                    "INSERT INTO fw.sessions (token_hash, user_id, csrf_secret, expires_at) VALUES (?, ?, ?, ?)")) {
                sessPs.setBytes(1, tokenHash);
                sessPs.setObject(2, userId);
                sessPs.setString(3, csrfSecret);
                sessPs.setTimestamp(4, Timestamp.from(Instant.now().plus(8, ChronoUnit.HOURS)));
                sessPs.executeUpdate();
            }
            conn.commit();
        }
        return new TestSession(userId, rawToken, csrfSecret);
    }

    private record TestSession(UUID userId, String rawToken, String csrfSecret) {
    }
}
