package erp;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.auth.AuthService;
import erp.fw.auth.AuthSessionOutput;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.PasswordHasher;
import erp.fw.core.Role;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.web.ErpWebServer;
import erp.pilot.music.web.MusicPilotWebModule;
import erp.pilot.music.workflows.ImportCsvCatalogWorkflow;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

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
        boolean bootstrapDemo = Boolean.parseBoolean(System.getenv("ERP_BOOTSTRAP_DEMO"));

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
        PasswordHasher passwordHasher = new PasswordHasher();
        AuthService authService = new AuthService(engine, passwordHasher);

        if (bootstrapDemo) {
            seedDemoDataIfEmpty(dataSource, engine, authService, passwordHasher);
        }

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

    private static void seedDemoDataIfEmpty(
            HikariDataSource dataSource,
            WorkflowEngine engine,
            AuthService authService,
            PasswordHasher passwordHasher
    ) throws Exception {
        boolean hasEmployee;
        boolean hasTracks;
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM fw.users WHERE role IN ('EMPLOYEE', 'ADMIN')")) {
                rs.next();
                hasEmployee = rs.getInt(1) > 0;
            }
            try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM music.tracks")) {
                rs.next();
                hasTracks = rs.getInt(1) > 0;
            }
            conn.rollback();
        }

        if (!hasEmployee) {
            try (Connection conn = dataSource.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
                ps.setObject(1, UUID.randomUUID());
                ps.setString(2, "mitarbeiter");
                ps.setString(3, passwordHasher.hash("mitarbeiter123"));
                ps.setString(4, Role.EMPLOYEE.name());
                ps.setString(5, "de");
                ps.executeUpdate();
                conn.commit();
            }
            LOG.info("Demo bootstrap: created default employee login (username=mitarbeiter, password=mitarbeiter123)");
        }

        if (!hasTracks) {
            Path songsCsv = Path.of("legacy", "Programmieren 3 Gruppe 4", "Songs.csv");
            if (Files.isRegularFile(songsCsv)) {
                WorkflowResult<AuthSessionOutput> loginRes =
                        authService.login("127.0.0.1", "mitarbeiter", "mitarbeiter123", Locale.GERMAN);
                if (loginRes instanceof WorkflowResult.Success<AuthSessionOutput> s) {
                    String csv = Files.readString(songsCsv, StandardCharsets.UTF_8);
                    WorkflowRequest req = WorkflowRequest.authenticatedPost(
                            s.value().rawSessionToken(), s.value().csrfSecret(), Optional.empty(), Locale.GERMAN);
                    engine.execute(req, new ImportCsvCatalogWorkflow(),
                            new ImportCsvCatalogWorkflow.Input(csv, "Songs.csv"));
                    authService.logout(req);
                    LOG.info("Demo bootstrap: imported sample catalog from {}", songsCsv);
                }
            }
        }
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
