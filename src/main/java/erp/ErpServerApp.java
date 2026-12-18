package erp;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.auth.AuthService;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.PasswordHasher;
import erp.fw.core.WorkflowEngine;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.web.ErpWebServer;
import erp.pilot.music.web.MusicPilotWebModule;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;

/**
 * Application entry point for the ERP Workflow Framework server.
 */
public final class ErpServerApp {

    private static final Logger LOG = LoggerFactory.getLogger(ErpServerApp.class);
    private static final int DEFAULT_PORT = 8080;

    private ErpServerApp() {
    }

    public static void main(String[] args) throws Exception {
        boolean migrateOnly = Arrays.asList(args).contains("--migrate-only");
        DatabaseConfig dbConfig = DatabaseConfig.fromEnv();
        int port = parsePort(System.getenv("ERP_PORT"), DEFAULT_PORT);
        boolean secureCookies = Boolean.parseBoolean(System.getenv("ERP_SECURE_COOKIES"));

        LOG.info("Starting ERP Workflow Framework (Java {}) against {}",
                Runtime.version(), dbConfig.jdbcUrl());

        HikariDataSource dataSource = DataSourceFactory.create(dbConfig);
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
            LOG.info("--migrate-only requested; closing pool and exiting.");
            dataSource.close();
            return;
        }

        WorkflowEngine engine = new WorkflowEngine(dataSource, dbConfig, new ConcurrencyGate());
        AuthService authService = new AuthService(engine, new PasswordHasher());
        ErpWebServer server = new ErpWebServer(
                authService,
                engine,
                secureCookies,
                List.of(new MusicPilotWebModule(engine))
        );

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            LOG.info("Shutting down ERP Workflow Framework...");
            server.close();
            dataSource.close();
        }, "erp-shutdown"));

        int boundPort = server.start(port);
        LOG.info("ERP Workflow Framework listening on http://localhost:{}", boundPort);
    }

    private static int parsePort(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
