package erp.pilot.music.model;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Immutable Music catalog track entity mapped from music.tracks.
 */
public record Track(
        long id,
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
        boolean mp3Available,
        int version
) {
    public boolean cdAvailable() {
        return cdStock > 0;
    }

    public boolean vinylAvailable() {
        return vinylStock > 0;
    }

    public String youtubeSearchUrl() {
        String query = URLEncoder.encode((artist == null ? "" : artist) + " " + (songTitle == null ? "" : songTitle),
                StandardCharsets.UTF_8);
        return "https://www.youtube.com/results?search_query=" + query;
    }
}
