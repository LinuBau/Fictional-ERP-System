package erp.fw.db;

import java.time.Duration;
import java.util.Objects;
import java.util.function.Function;

/**
 * Immutable PostgreSQL & HikariCP configuration for the ERP Workflow Framework.
 */
public record DatabaseConfig(
        String jdbcUrl,
        String username,
        String password,
        int maxPoolSize,
        int minIdle,
        Duration connectionTimeout,
        Duration lockTimeout,
        Duration statementTimeout
) {
    public static final String DEFAULT_JDBC_URL = "jdbc:postgresql://localhost:5432/erp";
    public static final String DEFAULT_USERNAME = "erp";
    public static final String DEFAULT_PASSWORD = "erp";
    public static final int DEFAULT_MAX_POOL_SIZE = 24;
    public static final int DEFAULT_MIN_IDLE = 4;
    public static final Duration DEFAULT_CONNECTION_TIMEOUT = Duration.ofMillis(3000);
    public static final Duration DEFAULT_LOCK_TIMEOUT = Duration.ofMillis(500);
    public static final Duration DEFAULT_STATEMENT_TIMEOUT = Duration.ofMillis(3000);

    public DatabaseConfig {
        if (jdbcUrl == null || jdbcUrl.isBlank() || !jdbcUrl.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("jdbcUrl must be a non-blank jdbc:postgresql: URL");
        }
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        Objects.requireNonNull(password, "password must not be null");
        if (maxPoolSize < 1 || maxPoolSize > 200) {
            throw new IllegalArgumentException("maxPoolSize must be between 1 and 200");
        }
        if (minIdle < 0 || minIdle > maxPoolSize) {
            throw new IllegalArgumentException("minIdle must be between 0 and maxPoolSize");
        }
        requirePositive(connectionTimeout, "connectionTimeout");
        requirePositive(lockTimeout, "lockTimeout");
        requirePositive(statementTimeout, "statementTimeout");
    }

    public static DatabaseConfig defaults(String jdbcUrl, String username, String password) {
        return new DatabaseConfig(
                jdbcUrl,
                username,
                password,
                DEFAULT_MAX_POOL_SIZE,
                Math.min(DEFAULT_MIN_IDLE, DEFAULT_MAX_POOL_SIZE),
                DEFAULT_CONNECTION_TIMEOUT,
                DEFAULT_LOCK_TIMEOUT,
                DEFAULT_STATEMENT_TIMEOUT
        );
    }

    public static DatabaseConfig fromEnv() {
        return fromLookup(key -> {
            String prop = System.getProperty(key);
            return (prop != null && !prop.isBlank()) ? prop : System.getenv(key);
        });
    }

    public static DatabaseConfig fromLookup(Function<String, String> lookup) {
        Objects.requireNonNull(lookup, "lookup must not be null");
        String url = getOrDefault(lookup, "ERP_DB_URL", DEFAULT_JDBC_URL);
        String user = getOrDefault(lookup, "ERP_DB_USER", DEFAULT_USERNAME);
        String pass = lookup.apply("ERP_DB_PASSWORD");
        if (pass == null) {
            pass = DEFAULT_PASSWORD;
        }
        int maxPool = parsePositiveInt(lookup, "ERP_DB_MAX_POOL_SIZE", DEFAULT_MAX_POOL_SIZE);
        int defaultMinIdle = Math.min(DEFAULT_MIN_IDLE, maxPool);
        int minIdle = parseNonNegativeInt(lookup, "ERP_DB_MIN_IDLE", defaultMinIdle);
        Duration connTimeout = Duration.ofMillis(
                parsePositiveLong(lookup, "ERP_DB_CONN_TIMEOUT_MS", DEFAULT_CONNECTION_TIMEOUT.toMillis()));
        Duration lockTimeout = Duration.ofMillis(
                parsePositiveLong(lookup, "ERP_DB_LOCK_TIMEOUT_MS", DEFAULT_LOCK_TIMEOUT.toMillis()));
        Duration stmtTimeout = Duration.ofMillis(
                parsePositiveLong(lookup, "ERP_DB_STATEMENT_TIMEOUT_MS", DEFAULT_STATEMENT_TIMEOUT.toMillis()));

        return new DatabaseConfig(url, user, pass, maxPool, minIdle, connTimeout, lockTimeout, stmtTimeout);
    }

    private static void requirePositive(Duration duration, String fieldName) {
        Objects.requireNonNull(duration, fieldName + " must not be null");
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(fieldName + " must be > 0ms");
        }
    }

    private static String getOrDefault(Function<String, String> lookup, String key, String fallback) {
        String val = lookup.apply(key);
        return (val == null || val.isBlank()) ? fallback : val.trim();
    }

    private static int parsePositiveInt(Function<String, String> lookup, String key, int fallback) {
        String raw = lookup.apply(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for " + key + ": " + raw, e);
        }
    }

    private static int parseNonNegativeInt(Function<String, String> lookup, String key, int fallback) {
        return parsePositiveInt(lookup, key, fallback);
    }

    private static long parsePositiveLong(Function<String, String> lookup, String key, long fallback) {
        String raw = lookup.apply(key);
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid long for " + key + ": " + raw, e);
        }
    }
}
