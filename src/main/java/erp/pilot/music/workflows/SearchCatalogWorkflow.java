package erp.pilot.music.workflows;

import erp.fw.core.TxContext;
import erp.fw.core.Workflow;
import erp.fw.core.WorkflowContext;
import erp.fw.core.WorkflowSpec;
import erp.pilot.music.model.CatalogModels.CatalogPage;
import erp.pilot.music.model.CatalogModels.TrackFilter;
import erp.pilot.music.model.Track;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Stateless read-only catalog search & multi-attribute filter workflow.
 * Uses deterministic ORDER BY (song_title, id) so duplicate song titles are never dropped.
 */
public final class SearchCatalogWorkflow implements Workflow<TrackFilter, CatalogPage> {

    private static final WorkflowSpec SPEC = WorkflowSpec.authenticatedRead("music.catalog.search", Set.of());

    @Override
    public WorkflowSpec spec() {
        return SPEC;
    }

    @Override
    public Class<CatalogPage> outputType() {
        return CatalogPage.class;
    }

    @Override
    public CatalogPage execute(WorkflowContext ctx, TxContext tx, TrackFilter rawFilter) throws SQLException {
        TrackFilter f = (rawFilter == null) ? TrackFilter.all() : rawFilter;
        int limit = (f.limit() < 1 || f.limit() > 500) ? 200 : f.limit();
        int offset = Math.max(0, f.offset());

        StringBuilder where = new StringBuilder(" WHERE 1=1 ");
        List<Object> params = new ArrayList<>();

        if (f.title() != null && !f.title().isBlank()) {
            where.append(" AND song_title ILIKE ? ");
            params.add("%" + f.title().trim() + "%");
        }
        if (f.artist() != null && !f.artist().isBlank()) {
            where.append(" AND artist ILIKE ? ");
            params.add("%" + f.artist().trim() + "%");
        }
        if (f.album() != null && !f.album().isBlank()) {
            where.append(" AND album ILIKE ? ");
            params.add("%" + f.album().trim() + "%");
        }
        if (f.genre() != null && !f.genre().isBlank()) {
            where.append(" AND genre = ? ");
            params.add(f.genre().trim());
        }

        // Format + retail price range matching (only applied if at least one format filter or price bound is active)
        boolean anyFormatSelected = f.includeCd() || f.includeVinyl() || f.includeMp3();
        if (!anyFormatSelected) {
            where.append(" AND 1=0 ");
        } else if (!f.includeCd() || !f.includeVinyl() || !f.includeMp3()
                || f.minPrice() != null || f.maxPrice() != null) {
            BigDecimal min = (f.minPrice() == null) ? BigDecimal.ZERO : f.minPrice();
            BigDecimal max = (f.maxPrice() == null) ? new BigDecimal("99999999.99") : f.maxPrice();
            List<String> formatClauses = new ArrayList<>();
            if (f.includeCd()) {
                formatClauses.add("(cd_stock > 0 AND cd_list_price >= ? AND cd_list_price <= ?)");
                params.add(min);
                params.add(max);
            }
            if (f.includeVinyl()) {
                formatClauses.add("(vinyl_stock > 0 AND vinyl_list_price >= ? AND vinyl_list_price <= ?)");
                params.add(min);
                params.add(max);
            }
            if (f.includeMp3()) {
                formatClauses.add("(mp3_available = TRUE AND mp3_list_price >= ? AND mp3_list_price <= ?)");
                params.add(min);
                params.add(max);
            }
            where.append(" AND (").append(String.join(" OR ", formatClauses)).append(") ");
        }

        Connection conn = tx.conn();

        int totalHits;
        try (PreparedStatement countPs = conn.prepareStatement("SELECT COUNT(*) FROM music.tracks" + where)) {
            bindParams(countPs, params);
            try (ResultSet rs = countPs.executeQuery()) {
                rs.next();
                totalHits = rs.getInt(1);
            }
        }

        List<Track> tracks = new ArrayList<>();
        String querySql = "SELECT " + TrackMapper.SELECT_COLUMNS
                + " FROM music.tracks " + where
                + " ORDER BY song_title ASC, id ASC LIMIT ? OFFSET ?";
        try (PreparedStatement ps = conn.prepareStatement(querySql)) {
            int idx = bindParams(ps, params);
            ps.setInt(idx++, limit);
            ps.setInt(idx, offset);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    tracks.add(TrackMapper.fromResultSet(rs));
                }
            }
        }

        return new CatalogPage(
                List.copyOf(tracks),
                totalHits,
                distinctValues(conn, "song_title"),
                distinctValues(conn, "artist"),
                distinctValues(conn, "album"),
                distinctValues(conn, "genre")
        );
    }

    private static int bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
        int idx = 1;
        for (Object param : params) {
            if (param instanceof BigDecimal bd) {
                ps.setBigDecimal(idx++, bd);
            } else {
                ps.setString(idx++, String.valueOf(param));
            }
        }
        return idx;
    }

    private static List<String> distinctValues(Connection conn, String column) throws SQLException {
        List<String> values = new ArrayList<>();
        String sql = "SELECT DISTINCT " + column + " FROM music.tracks WHERE " + column + " <> '' ORDER BY " + column + " ASC LIMIT 250";
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return List.copyOf(values);
    }
}
