package erp.fw.db;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("db")
class FlywaySchemaMigrationTest {

    private static DatabaseConfig dbConfig;
    private static HikariDataSource dataSource;

    @BeforeAll
    static void setUpPool() throws Exception {
        dbConfig = PostgresTestSupport.configWithMaxPool(8);
        dataSource = DataSourceFactory.create(dbConfig);
        try (Connection conn = dataSource.getConnection()) {
            PostgresTestSupport.resetSchemas(conn);
        }
    }

    @AfterAll
    static void closePool() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void ensureMigratedAndCleanTables() throws Exception {
        DatabaseMigrator.migrate(dataSource);
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE music.order_lines, music.orders, music.cart_items, music.tracks, "
                    + "fw.workflow_audit_log, fw.idempotency_keys, fw.sessions, fw.users RESTART IDENTITY CASCADE");
            conn.commit();
        }
    }

    @Test
    void migrationsAreIdempotentAndReachTargetVersion2() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            PostgresTestSupport.resetSchemas(conn);
        }

        MigrateResult firstRun = DatabaseMigrator.migrate(dataSource);
        assertEquals(2, firstRun.migrationsExecuted);
        assertEquals("2", firstRun.targetSchemaVersion);

        MigrateResult secondRun = DatabaseMigrator.migrate(dataSource);
        assertEquals(0, secondRun.migrationsExecuted);
    }

    @Test
    void frameworkUsersOpaqueSessionsAndJsonbAuditEnforceConstraints() throws Exception {
        UUID userId = UUID.randomUUID();
        byte[] validSha256 = MessageDigest.getInstance("SHA-256")
                .digest("random-256-bit-opaque-cookie-token".getBytes(StandardCharsets.UTF_8));

        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
                ps.setObject(1, userId);
                ps.setString(2, "Mitarbeiter");
                ps.setString(3, "$argon2id$v=19$m=19456,t=2,p=1$dummy$dummy");
                ps.setString(4, "EMPLOYEE");
                ps.setString(5, "de");
                assertEquals(1, ps.executeUpdate());
            }

            // CITEXT must reject case-variant duplicate username ("mitarbeiter" vs "Mitarbeiter")
            try (PreparedStatement dup = conn.prepareStatement(
                    "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
                dup.setObject(1, UUID.randomUUID());
                dup.setString(2, "mitarbeiter");
                dup.setString(3, "hash");
                dup.setString(4, "CUSTOMER");
                dup.setString(5, "en");
                assertThrows(SQLException.class, dup::executeUpdate);
            }
            conn.rollback();
        }

        // Re-insert cleanly and verify fw.sessions 32-byte SHA-256 constraint + JSONB audit log
        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
                ps.setObject(1, userId);
                ps.setString(2, "Mitarbeiter");
                ps.setString(3, "$argon2id$v=19$m=19456,t=2,p=1$dummy$dummy");
                ps.setString(4, "EMPLOYEE");
                ps.setString(5, "de");
                ps.executeUpdate();
            }

            try (PreparedStatement sessionInsert = conn.prepareStatement(
                    "INSERT INTO fw.sessions (token_hash, user_id, csrf_secret, expires_at) VALUES (?, ?, ?, ?)")) {
                sessionInsert.setBytes(1, validSha256);
                sessionInsert.setObject(2, userId);
                sessionInsert.setString(3, "0123456789abcdef0123456789abcdef");
                sessionInsert.setTimestamp(4, Timestamp.from(Instant.now().plus(8, ChronoUnit.HOURS)));
                assertEquals(1, sessionInsert.executeUpdate());
            }

            try (PreparedStatement auditInsert = conn.prepareStatement(
                    "INSERT INTO fw.workflow_audit_log "
                            + "(correlation_id, workflow_id, actor_user_id, entity_type, entity_id, action, after_state) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)")) {
                auditInsert.setObject(1, UUID.randomUUID());
                auditInsert.setString(2, "music.track.create");
                auditInsert.setObject(3, userId);
                auditInsert.setString(4, "music.tracks");
                auditInsert.setString(5, "1");
                auditInsert.setString(6, "CREATE");
                auditInsert.setString(7, "{\"songTitle\":\"Come Together\",\"cdStock\":10}");
                assertEquals(1, auditInsert.executeUpdate());
            }
            conn.commit();

            // Verify invalid short token_hash (not 32 bytes) is rejected by CHECK constraint
            try (PreparedStatement badHash = conn.prepareStatement(
                    "INSERT INTO fw.sessions (token_hash, user_id, csrf_secret, expires_at) VALUES (?, ?, ?, ?)")) {
                badHash.setBytes(1, new byte[]{1, 2, 3, 4});
                badHash.setObject(2, userId);
                badHash.setString(3, "0123456789abcdef0123456789abcdef");
                badHash.setTimestamp(4, Timestamp.from(Instant.now().plus(1, ChronoUnit.HOURS)));
                assertThrows(SQLException.class, badHash::executeUpdate);
            }
            conn.rollback();
        }
    }

    @Test
    void musicPilotSchemaEnforcesExactCurrencyStockAndCartChecks() throws Exception {
        UUID customerId = UUID.randomUUID();
        long trackId;

        try (Connection conn = dataSource.getConnection()) {
            try (PreparedStatement userPs = conn.prepareStatement(
                    "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
                userPs.setObject(1, customerId);
                userPs.setString(2, "customer1");
                userPs.setString(3, "hash");
                userPs.setString(4, "CUSTOMER");
                userPs.setString(5, "en");
                userPs.executeUpdate();
            }

            try (PreparedStatement trackPs = conn.prepareStatement(
                    "INSERT INTO music.tracks (mbid, artist, album, song_title, genre, "
                            + "cd_list_price, vinyl_list_price, mp3_list_price, "
                            + "cd_cost_price, vinyl_cost_price, mp3_cost_price, "
                            + "cd_stock, vinyl_stock, mp3_available) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id")) {
                trackPs.setString(1, "mbid-beatles-1");
                trackPs.setString(2, "The Beatles");
                trackPs.setString(3, "Abbey Road");
                trackPs.setString(4, "Come Together");
                trackPs.setString(5, "Rock");
                trackPs.setBigDecimal(6, new BigDecimal("10.99"));
                trackPs.setBigDecimal(7, new BigDecimal("19.99"));
                trackPs.setBigDecimal(8, new BigDecimal("0.99"));
                trackPs.setBigDecimal(9, new BigDecimal("7.99"));
                trackPs.setBigDecimal(10, new BigDecimal("14.99"));
                trackPs.setBigDecimal(11, new BigDecimal("0.89"));
                trackPs.setInt(12, 5);
                trackPs.setInt(13, 2);
                trackPs.setBoolean(14, true);
                try (ResultSet rs = trackPs.executeQuery()) {
                    assertTrue(rs.next());
                    trackId = rs.getLong(1);
                }
            }
            conn.commit();

            // Negative stock deduction must fail via CHECK (cd_stock >= 0)
            try (PreparedStatement negStock = conn.prepareStatement(
                    "UPDATE music.tracks SET cd_stock = -1 WHERE id = ?")) {
                negStock.setLong(1, trackId);
                assertThrows(SQLException.class, negStock::executeUpdate);
            }
            conn.rollback();

            // Empty cart row (0 CD, 0 Vinyl, false MP3) must fail via CHECK constraint
            try (PreparedStatement emptyCart = conn.prepareStatement(
                    "INSERT INTO music.cart_items (user_id, track_id, cd_qty, vinyl_qty, buy_mp3) "
                            + "VALUES (?, ?, 0, 0, FALSE)")) {
                emptyCart.setObject(1, customerId);
                emptyCart.setLong(2, trackId);
                assertThrows(SQLException.class, emptyCart::executeUpdate);
            }
            conn.rollback();
        }
    }

    @Test
    void virtualThreadsLeaseBoundedHikariPoolWithTransactionTimeouts() throws Exception {
        int virtualThreadCount = 200;
        try (ExecutorService vThreads = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<String>> tasks = new ArrayList<>(virtualThreadCount);
            for (int i = 0; i < virtualThreadCount; i++) {
                tasks.add(() -> {
                    assertTrue(Thread.currentThread().isVirtual(), "Expected execution on a Java 21 Virtual Thread");
                    try (Connection conn = dataSource.getConnection()) {
                        DataSourceFactory.applyTransactionTimeouts(conn, dbConfig);
                        String lockTimeout;
                        try (Statement stmt = conn.createStatement();
                             ResultSet rs = stmt.executeQuery("SHOW lock_timeout")) {
                            assertTrue(rs.next());
                            lockTimeout = rs.getString(1);
                        }
                        conn.commit();
                        return lockTimeout;
                    }
                });
            }

            List<Future<String>> futures = vThreads.invokeAll(tasks);
            for (Future<String> future : futures) {
                assertEquals("500ms", future.get());
            }
        }
        assertEquals(0, dataSource.getHikariPoolMXBean().getActiveConnections(),
                "All connections must be returned to HikariCP after virtual threads complete");
    }
}
