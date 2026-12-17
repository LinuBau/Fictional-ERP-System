package erp.fw.db;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * Runs versioned SQL migrations for the framework core (fw) and pilot domain (music) schemas.
 */
public final class DatabaseMigrator {

    private static final Logger LOG = LoggerFactory.getLogger(DatabaseMigrator.class);

    private DatabaseMigrator() {
    }

    public static MigrateResult migrate(DataSource dataSource) {
        Objects.requireNonNull(dataSource, "dataSource must not be null");

        Flyway flyway = Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/migration")
                .defaultSchema("fw")
                .schemas("fw", "music")
                .createSchemas(true)
                .table("flyway_schema_history")
                .validateMigrationNaming(true)
                .load();

        MigrateResult result = flyway.migrate();
        LOG.info("Flyway migration complete: executed={}, targetSchemaVersion={}",
                result.migrationsExecuted, result.targetSchemaVersion);
        return result;
    }
}
