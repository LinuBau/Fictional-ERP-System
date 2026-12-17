package erp;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;

/**
 * Application entry point for the ERP Workflow Framework server.
 */
public final class ErpServerApp {

    private static final Logger LOG = LoggerFactory.getLogger(ErpServerApp.class);

    private ErpServerApp() {
    }

    public static void main(String[] args) throws Exception {
        boolean migrateOnly = Arrays.asList(args).contains("--migrate-only");
        DatabaseConfig dbConfig = DatabaseConfig.fromEnv();
        LOG.info("Starting ERP Workflow Framework (Java {}) against {}",
                Runtime.version(), dbConfig.jdbcUrl());

        try (HikariDataSource dataSource = DataSourceFactory.create(dbConfig)) {
            MigrateResult migration = DatabaseMigrator.migrate(dataSource);
            try (Connection conn = dataSource.getConnection();
                 Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT current_database(), version()")) {
                if (rs.next()) {
                    LOG.info("Connected to database '{}' ({}), schema version={}",
                            rs.getString(1), rs.getString(2), migration.targetSchemaVersion);
                }
                conn.rollback();
            }

            if (migrateOnly) {
                LOG.info("--migrate-only requested; exiting cleanly.");
            }
        }
    }
}
