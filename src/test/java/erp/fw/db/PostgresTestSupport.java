package erp.fw.db;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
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

    public enum DbMode {
        NOT_STARTED,
        EXTERNAL_JDBC_URL,
        TESTCONTAINERS_DOCKER,
        EMBEDDED_POSTGRES_BINARY
    }

    public record DbEnvironmentInfo(
            DbMode mode,
            boolean dockerAvailable,
            String jdbcUrl,
            String serverVersion,
            String runtimeLocation,
            String dataDirectory
    ) {
    }

    private static DatabaseConfig sharedBaseConfig;
    private static PostgreSQLContainer<?> container;
    private static EmbeddedPostgres embeddedPostgres;
    private static DbMode activeMode = DbMode.NOT_STARTED;
    private static Boolean cachedDockerAvailable;
    private static String serverVersion = "N/A (Postgres not used by this test)";
    private static String runtimeLocation = "N/A (Postgres not started)";
    private static String dataDirectory = "N/A";

    private PostgresTestSupport() {
    }

    public static synchronized DatabaseConfig baseConfig() {
        if (sharedBaseConfig != null) {
            return sharedBaseConfig;
        }

        boolean dockerUp = isDockerAvailable();
        String externalUrl = lookup("ERP_TEST_DB_URL");
        if (externalUrl != null && !externalUrl.isBlank()) {
            String user = lookupOrDefault("ERP_TEST_DB_USER", "erp");
            String pass = lookupOrDefault("ERP_TEST_DB_PASSWORD", "erp");
            LOG.info("Using external PostgreSQL test database: {}", externalUrl);
            sharedBaseConfig = DatabaseConfig.defaults(externalUrl, user, pass);
            activeMode = DbMode.EXTERNAL_JDBC_URL;
            runtimeLocation = "External PostgreSQL server via ERP_TEST_DB_URL (" + externalUrl + ")";
            captureLivePostgresMetadata(sharedBaseConfig);
            return sharedBaseConfig;
        }

        if (dockerUp) {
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
            activeMode = DbMode.TESTCONTAINERS_DOCKER;
            runtimeLocation = "Docker Container " + container.getDockerImageName()
                    + " (id=" + container.getContainerId().substring(0, 12) + ")";
            captureLivePostgresMetadata(sharedBaseConfig);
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
            activeMode = DbMode.EMBEDDED_POSTGRES_BINARY;
            Path m2Cache = Path.of(System.getProperty("user.home"),
                    ".m2", "repository", "io", "zonky", "test", "postgres");
            Path tempEmbeddedDir = Path.of(System.getProperty("java.io.tmpdir"))
                    .resolve("embedded-pg");
            runtimeLocation = "Zonky Embedded Postgres binary unpacked in " + tempEmbeddedDir
                    + " (from Maven cache " + m2Cache + ")";
            captureLivePostgresMetadata(sharedBaseConfig);
            return sharedBaseConfig;
        } catch (IOException e) {
            throw new IllegalStateException("Failed to start Embedded PostgreSQL 16 test instance", e);
        }
    }

    public static synchronized DbEnvironmentInfo describeEnvironment() {
        boolean dockerUp = isDockerAvailable();
        String url = (sharedBaseConfig != null) ? sharedBaseConfig.jdbcUrl() : "N/A (no DB connection opened)";
        return new DbEnvironmentInfo(activeMode, dockerUp, url, serverVersion, runtimeLocation, dataDirectory);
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

    public static synchronized boolean isDockerAvailable() {
        if (cachedDockerAvailable != null) {
            return cachedDockerAvailable;
        }
        try {
            cachedDockerAvailable = DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable t) {
            cachedDockerAvailable = false;
        }
        return cachedDockerAvailable;
    }

    private static void captureLivePostgresMetadata(DatabaseConfig cfg) {
        try (Connection conn = DriverManager.getConnection(cfg.jdbcUrl(), cfg.username(), cfg.password());
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT version()")) {
                if (rs.next()) {
                    serverVersion = rs.getString(1);
                }
            }
            try (ResultSet rs = stmt.executeQuery("SHOW data_directory")) {
                if (rs.next()) {
                    dataDirectory = rs.getString(1);
                }
            }
        } catch (Exception e) {
            serverVersion = "Unknown (" + e.getMessage() + ")";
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
