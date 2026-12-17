package erp.fw.db;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Tag("unit")
class DatabaseConfigTest {

    @Test
    void defaultsUseExpectedPoolAndTimeoutSettings() {
        DatabaseConfig cfg = DatabaseConfig.fromLookup(key -> null);

        assertEquals(DatabaseConfig.DEFAULT_JDBC_URL, cfg.jdbcUrl());
        assertEquals(DatabaseConfig.DEFAULT_USERNAME, cfg.username());
        assertEquals(DatabaseConfig.DEFAULT_PASSWORD, cfg.password());
        assertEquals(24, cfg.maxPoolSize());
        assertEquals(4, cfg.minIdle());
        assertEquals(Duration.ofMillis(3000), cfg.connectionTimeout());
        assertEquals(Duration.ofMillis(500), cfg.lockTimeout());
        assertEquals(Duration.ofMillis(3000), cfg.statementTimeout());
    }

    @Test
    void customLookupOverridesAllFields() {
        Map<String, String> env = Map.of(
                "ERP_DB_URL", "jdbc:postgresql://db.internal:5432/erp_prod",
                "ERP_DB_USER", "erp_app",
                "ERP_DB_PASSWORD", "s3cr3t",
                "ERP_DB_MAX_POOL_SIZE", "32",
                "ERP_DB_MIN_IDLE", "8",
                "ERP_DB_CONN_TIMEOUT_MS", "2500",
                "ERP_DB_LOCK_TIMEOUT_MS", "400",
                "ERP_DB_STATEMENT_TIMEOUT_MS", "2000"
        );

        DatabaseConfig cfg = DatabaseConfig.fromLookup(env::get);

        assertEquals("jdbc:postgresql://db.internal:5432/erp_prod", cfg.jdbcUrl());
        assertEquals("erp_app", cfg.username());
        assertEquals("s3cr3t", cfg.password());
        assertEquals(32, cfg.maxPoolSize());
        assertEquals(8, cfg.minIdle());
        assertEquals(Duration.ofMillis(2500), cfg.connectionTimeout());
        assertEquals(Duration.ofMillis(400), cfg.lockTimeout());
        assertEquals(Duration.ofMillis(2000), cfg.statementTimeout());
    }

    @Test
    void smallMaxPoolClampsDefaultMinIdleAutomatically() {
        Map<String, String> env = Map.of("ERP_DB_MAX_POOL_SIZE", "2");
        DatabaseConfig cfg = DatabaseConfig.fromLookup(env::get);

        assertEquals(2, cfg.maxPoolSize());
        assertEquals(2, cfg.minIdle());
    }

    @Test
    void rejectsNonPostgresJdbcUrlAndInvalidBounds() {
        assertThrows(IllegalArgumentException.class, () ->
                DatabaseConfig.defaults("jdbc:mysql://localhost:3306/erp", "erp", "erp"));

        assertThrows(IllegalArgumentException.class, () ->
                new DatabaseConfig("jdbc:postgresql://localhost:5432/erp", "erp", "erp",
                        0, 0, Duration.ofSeconds(1), Duration.ofMillis(500), Duration.ofSeconds(3)));

        assertThrows(IllegalArgumentException.class, () ->
                new DatabaseConfig("jdbc:postgresql://localhost:5432/erp", "erp", "erp",
                        10, 12, Duration.ofSeconds(1), Duration.ofMillis(500), Duration.ofSeconds(3)));

        assertThrows(IllegalArgumentException.class, () ->
                new DatabaseConfig("jdbc:postgresql://localhost:5432/erp", "erp", "erp",
                        10, 2, Duration.ofSeconds(1), Duration.ZERO, Duration.ofSeconds(3)));
    }
}
