package erp.pilot.music.workflows;

import erp.fw.core.DomainError;
import erp.fw.core.DomainException;
import erp.pilot.music.model.Track;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stateless SQL row mapper and domain validator for music.tracks.
 */
public final class TrackMapper {

    public static final String SELECT_COLUMNS = """
            id, mbid, artist, album, song_title, genre, shelf_cd, shelf_vinyl,
            cd_list_price, vinyl_list_price, mp3_list_price,
            cd_cost_price, vinyl_cost_price, mp3_cost_price,
            cd_stock, vinyl_stock, mp3_available, version
            """;

    private TrackMapper() {
    }

    public record TrackPayload(
            String mbid,
            String artist,
            String album,
            String songTitle,
            String genre,
            String shelfCd,
            String shelfVinyl,
            BigDecimal cdListPrice,
            BigDecimal vinylListPrice,
            BigDecimal mp3ListPrice,
            BigDecimal cdCostPrice,
            BigDecimal vinylCostPrice,
            BigDecimal mp3CostPrice,
            int cdStock,
            int vinylStock,
            boolean mp3Available
    ) {
    }

    public static Track fromResultSet(ResultSet rs) throws SQLException {
        return new Track(
                rs.getLong("id"),
                rs.getString("mbid"),
                rs.getString("artist"),
                rs.getString("album"),
                rs.getString("song_title"),
                rs.getString("genre"),
                rs.getString("shelf_cd"),
                rs.getString("shelf_vinyl"),
                rs.getBigDecimal("cd_list_price"),
                rs.getBigDecimal("vinyl_list_price"),
                rs.getBigDecimal("mp3_list_price"),
                rs.getBigDecimal("cd_cost_price"),
                rs.getBigDecimal("vinyl_cost_price"),
                rs.getBigDecimal("mp3_cost_price"),
                rs.getInt("cd_stock"),
                rs.getInt("vinyl_stock"),
                rs.getBoolean("mp3_available"),
                rs.getInt("version")
        );
    }

    public static void validatePayload(TrackPayload p) {
        if (p == null) {
            throw new DomainException(new DomainError.ValidationFailed(Map.of("track", "error.validation.invalid")));
        }
        Map<String, String> errors = new LinkedHashMap<>();
        if (p.artist() == null || p.artist().isBlank()) {
            errors.put("artist", "error.music.artist_required");
        }
        if (p.album() == null || p.album().isBlank()) {
            errors.put("album", "error.music.album_required");
        }
        if (p.songTitle() == null || p.songTitle().isBlank()) {
            errors.put("songTitle", "error.music.title_required");
        }
        requireNonNegative(p.cdListPrice(), "cdListPrice", errors);
        requireNonNegative(p.vinylListPrice(), "vinylListPrice", errors);
        requireNonNegative(p.mp3ListPrice(), "mp3ListPrice", errors);
        requireNonNegative(p.cdCostPrice(), "cdCostPrice", errors);
        requireNonNegative(p.vinylCostPrice(), "vinylCostPrice", errors);
        requireNonNegative(p.mp3CostPrice(), "mp3CostPrice", errors);
        if (p.cdStock() < 0) {
            errors.put("cdStock", "error.music.stock_negative");
        }
        if (p.vinylStock() < 0) {
            errors.put("vinylStock", "error.music.stock_negative");
        }
        if (!errors.isEmpty()) {
            throw new DomainException(new DomainError.ValidationFailed(errors));
        }
    }

    public static String normalizeNullableMbid(String raw) {
        if (raw == null || raw.isBlank() || "null".equalsIgnoreCase(raw.trim())) {
            return null;
        }
        return raw.trim();
    }

    public static String nonNullTrim(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private static void requireNonNegative(BigDecimal value, String field, Map<String, String> errors) {
        if (value == null || value.compareTo(BigDecimal.ZERO) < 0) {
            errors.put(field, "error.music.price_negative");
        }
    }
}
