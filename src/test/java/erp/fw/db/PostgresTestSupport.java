package erp.fw.db;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;

/**
 * Shared PostgreSQL 16 test harness supporting:
 * 1) Explicit ERP_TEST_DB_URL (local/CI Postgres server),
 * 2) Testcontainers PostgreSQL 16 when Docker/WSL is running,
 * 3) Embedded PostgreSQL 16 (Zonky) fallback when Docker is unavailable.
 */
public final class PostgresTestSupport {

    private static final Logger LOG = LoggerFactory.getLogger(PostgresTestSupport.class);

    private static DatabaseConfig sharedBaseConfig;
    private static PostgreSQLContainer<?> container;
    private static EmbeddedPostgres embeddedPostgres;

    private PostgresTestSupport() {
    }

    public static synchronized DatabaseConfig baseConfig() {
        if (sharedBaseConfig != null) {
            return sharedBaseConfig;
        }

        String externalUrl = lookup("ERP_TEST_DB_URL");
        if (externalUrl != null && !externalUrl.isBlank()) {
            String user = lookupOrDefault("ERP_TEST_DB_USER", "erp");
            String pass = lookupOrDefault("ERP_TEST_DB_PASSWORD", "erp");
            LOG.info("Using external PostgreSQL test database: {}", externalUrl);
            sharedBaseConfig = DatabaseConfig.defaults(externalUrl, user, pass);
            return sharedBaseConfig;
        }

        if (isDockerAvailable()) {
            LOG.info("Docker detected — starting Testcontainers PostgreSQL 16 container...");
            container = new PostgreSQLContainer<>("postgres:16-alpine")
                    .withDatabaseName("erp_test")
                    .withUsername("erp_test")
                    .withPassword("erp_test");
            container.start();
            Runtime.getRuntime().addShutdownHook(new Thread(container::stop, "stop-pg-testcontainer"));
            sharedBaseConfig = DatabaseConfig.defaults(
                    container.getJdbcUrl(),
                    container.getUsername(),
                    container.getPassword()
            );
            return sharedBaseConfig;
        }

        LOG.info("Docker not active — starting Embedded PostgreSQL 16 binary for tests...");
        try {
            embeddedPostgres = EmbeddedPostgres.builder()
                    .setLocaleConfig("locale", "C")
                    .start();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    embeddedPostgres.close();
                } catch (IOException ignored) {
                }
            }, "stop-embedded-pg"));
            String jdbcUrl = embeddedPostgres.getJdbcUrl("postgres", "postgres");
            sharedBaseConfig = DatabaseConfig.defaults(jdbcUrl, "postgres", "postgres");
            return sharedBaseConfig;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to start Embedded PostgreSQL 16 test instance", e);
        }
    }

    public static DatabaseConfig configWithMaxPool(int maxPoolSize) {
        DatabaseConfig base = baseConfig();
        return new DatabaseConfig(
                base.jdbcUrl(),
                base.username(),
                base.password(),
                maxPoolSize,
                Math.min(2, maxPoolSize),
                Duration.ofSeconds(5),
                Duration.ofMillis(500),
                Duration.ofSeconds(3)
        );
    }

    public static void resetSchemas(Connection connection) throws Exception {
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("DROP SCHEMA IF EXISTS music CASCADE");
            stmt.execute("DROP SCHEMA IF EXISTS fw CASCADE");
        }
        connection.commit();
    }

    private static boolean isDockerAvailable() {
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            return false;
        }
    }

    private static String lookup(String key) {
        String prop = System.getProperty(key);
        return (prop != null && !prop.isBlank()) ? prop : System.getenv(key);
    }

    private static String lookupOrDefault(String key, String fallback) {
        String val = lookup(key);
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }
}
