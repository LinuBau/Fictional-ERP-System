package erp.fw.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;

/**
 * Factory for bounded HikariCP pools and per-transaction PostgreSQL timeout guards.
 */
public final class DataSourceFactory {

    private DataSourceFactory() {
    }

    public static HikariDataSource create(DatabaseConfig config) {
        Objects.requireNonNull(config, "config must not be null");

        HikariConfig hikari = new HikariConfig();
        hikari.setPoolName("erp-hikari-pool");
        hikari.setJdbcUrl(config.jdbcUrl());
        hikari.setUsername(config.username());
        hikari.setPassword(config.password());
        hikari.setMaximumPoolSize(config.maxPoolSize());
        hikari.setMinimumIdle(config.minIdle());
        hikari.setConnectionTimeout(config.connectionTimeout().toMillis());
        // Every workflow runs in an explicit ACID transaction controlled by WorkflowEngine.
        hikari.setAutoCommit(false);

        // pgjdbc tuning: batch insert rewriting & clear pg_stat_activity identification
        hikari.addDataSourceProperty("ApplicationName", "erp-workflow-framework");
        hikari.addDataSourceProperty("reWriteBatchedInserts", "true");

        return new HikariDataSource(hikari);
    }

    /**
     * Applies Layer 3 transaction-scoped lock & statement timeouts (reset automatically on COMMIT/ROLLBACK).
     */
    public static void applyTransactionTimeouts(Connection connection, DatabaseConfig config) throws SQLException {
        Objects.requireNonNull(connection, "connection must not be null");
        Objects.requireNonNull(config, "config must not be null");
        if (connection.getAutoCommit()) {
            throw new IllegalStateException("SET LOCAL timeouts require an active transaction (autoCommit=false)");
        }
        long lockMs = config.lockTimeout().toMillis();
        long stmtMs = config.statementTimeout().toMillis();
        try (Statement stmt = connection.createStatement()) {
            stmt.execute("SET LOCAL lock_timeout = '" + lockMs + "ms'; "
                    + "SET LOCAL statement_timeout = '" + stmtMs + "ms'");
        }
    }
}
