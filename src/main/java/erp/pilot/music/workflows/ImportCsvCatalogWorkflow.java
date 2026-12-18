package erp.pilot.music.workflows;

import erp.fw.audit.AuditAction;
import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.fw.core.Role;
import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Map;
import java.util.Set;

/**
 * Employee/Admin workflow: imports a 17-column legacy Songs.csv payload atomically.
 * Any malformed line throws ValidationFailed and rolls back the entire import batch.
 */
public final class ImportCsvCatalogWorkflow
        implements Workflow<ImportCsvCatalogWorkflow.Input, ImportCsvCatalogWorkflow.ImportSummary> {

    private static final WorkflowSpec SPEC =
            WorkflowSpec.authenticatedWrite("music.catalog.importCsv", Set.of(Role.EMPLOYEE, Role.ADMIN));

    public record Input(String csvContent, String sourceName) {
    }

    public record ImportSummary(int importedRows, String sourceName) {
    }

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<ImportSummary> outputType() {
        return ImportSummary.class;
    }

    @Override
    public ImportSummary execute(WorkflowContext ctx, TxContext tx, Input input) throws SQLException {
        if (input == null || input.csvContent() == null || input.csvContent().isBlank()) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("csvFile", "error.music.csv_empty")));
        }

        String upsertSql = """
                INSERT INTO music.tracks (
                    mbid, artist, album, song_title, genre, shelf_cd, shelf_vinyl,
                    cd_list_price, vinyl_list_price, mp3_list_price,
                    cd_cost_price, vinyl_cost_price, mp3_cost_price,
                    cd_stock, vinyl_stock, mp3_available
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (mbid) DO UPDATE SET
                    artist = EXCLUDED.artist,
                    album = EXCLUDED.album,
                    song_title = EXCLUDED.song_title,
                    genre = EXCLUDED.genre,
                    shelf_cd = EXCLUDED.shelf_cd,
                    shelf_vinyl = EXCLUDED.shelf_vinyl,
                    cd_list_price = EXCLUDED.cd_list_price,
                    vinyl_list_price = EXCLUDED.vinyl_list_price,
                    mp3_list_price = EXCLUDED.mp3_list_price,
                    cd_cost_price = EXCLUDED.cd_cost_price,
                    vinyl_cost_price = EXCLUDED.vinyl_cost_price,
                    mp3_cost_price = EXCLUDED.mp3_cost_price,
                    cd_stock = EXCLUDED.cd_stock,
                    vinyl_stock = EXCLUDED.vinyl_stock,
                    mp3_available = EXCLUDED.mp3_available,
                    version = music.tracks.version + 1,
                    updated_at = NOW()
                """;

        String[] lines = input.csvContent().split("\\R");
        int imported = 0;

        try (PreparedStatement ps = tx.conn().prepareStatement(upsertSql)) {
            for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
                String rawLine = lines[lineIdx].trim();
                if (rawLine.isEmpty()) {
                    continue;
                }
                String[] cols = rawLine.split(",", -1);
                if (cols.length != 17) {
                    throw new DomainException(new DomainError.ValidationFailed(
                            Map.of("csvFile", "error.music.csv_malformed")));
                }

                try {
                    String artist = cleanLegacyText(cols[1], "Unknown Artist");
                    String album = cleanLegacyText(cols[2], "Unknown Album");
                    String title = cleanLegacyText(cols[3], "Untitled");
                    String shelfCd = cols[4].trim();
                    String shelfVinyl = cols[5].trim();
                    BigDecimal cdList = parseNonNegativePrice(cols[6]);
                    BigDecimal vinylList = parseNonNegativePrice(cols[7]);
                    BigDecimal mp3List = parseNonNegativePrice(cols[8]);
                    BigDecimal cdCost = parseNonNegativePrice(cols[9]);
                    BigDecimal vinylCost = parseNonNegativePrice(cols[10]);
                    BigDecimal mp3Cost = parseNonNegativePrice(cols[11]);
                    String genre = cols[12].trim();
                    boolean mp3Available = Boolean.parseBoolean(cols[13].trim());
                    int cdStock = parseNonNegativeInt(cols[14]);
                    int vinylStock = parseNonNegativeInt(cols[15]);
                    String mbid = TrackMapper.normalizeNullableMbid(cols[16]);

                    ps.setString(1, mbid);
                    ps.setString(2, artist);
                    ps.setString(3, album);
                    ps.setString(4, title);
                    ps.setString(5, genre);
                    ps.setString(6, shelfCd);
                    ps.setString(7, shelfVinyl);
                    ps.setBigDecimal(8, cdList);
                    ps.setBigDecimal(9, vinylList);
                    ps.setBigDecimal(10, mp3List);
                    ps.setBigDecimal(11, cdCost);
                    ps.setBigDecimal(12, vinylCost);
                    ps.setBigDecimal(13, mp3Cost);
                    ps.setInt(14, cdStock);
                    ps.setInt(15, vinylStock);
                    ps.setBoolean(16, mp3Available);
                    ps.executeUpdate();
                    imported++;
                } catch (NumberFormatException e) {
                    throw new DomainException(new DomainError.ValidationFailed(
                            Map.of("csvFile", "error.music.csv_malformed")));
                }
            }
        }

        if (imported == 0) {
            throw new DomainException(new DomainError.ValidationFailed(
                    Map.of("csvFile", "error.music.csv_empty")));
        }

        String source = (input.sourceName() == null || input.sourceName().isBlank()) ? "upload.csv" : input.sourceName();
        ImportSummary summary = new ImportSummary(imported, source);
        tx.recordAudit("music.tracks", source, AuditAction.IMPORT, null, summary);
        return summary;
    }

    private static String cleanLegacyText(String raw, String fallback) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.isEmpty() || "null".equalsIgnoreCase(trimmed)) {
            return fallback;
        }
        return trimmed;
    }

    private static BigDecimal parseNonNegativePrice(String raw) {
        BigDecimal bd = new BigDecimal(raw.trim().replace(',', '.'));
        if (bd.compareTo(BigDecimal.ZERO) < 0) {
            throw new NumberFormatException("Negative price");
        }
        return bd;
    }

    private static int parseNonNegativeInt(String raw) {
        int val = Integer.parseInt(raw.trim());
        if (val < 0) {
            throw new NumberFormatException("Negative stock");
        }
        return val;
    }
}
