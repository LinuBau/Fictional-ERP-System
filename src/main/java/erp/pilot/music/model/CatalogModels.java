package erp.pilot.music.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * Immutable catalog filter query and result page with native HTML5 datalist autocomplete options.
 */
public final class CatalogModels {

    private CatalogModels() {
    }

    public record TrackFilter(
            String title,
            String artist,
            String album,
            String genre,
            boolean includeCd,
            boolean includeVinyl,
            boolean includeMp3,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            int limit,
            int offset
    ) {
        public static TrackFilter all() {
            return new TrackFilter("", "", "", "", true, true, true, null, null, 200, 0);
        }
    }

    public record CatalogPage(
            List<Track> tracks,
            int totalHits,
            List<String> distinctTitles,
            List<String> distinctArtists,
            List<String> distinctAlbums,
            List<String> distinctGenres
    ) {
    }

    public record CartLineView(
            long trackId,
            String songTitle,
            String artist,
            String album,
            int cdQty,
            int vinylQty,
            boolean buyMp3,
            BigDecimal cdListPrice,
            BigDecimal vinylListPrice,
            BigDecimal mp3ListPrice,
            int availableCdStock,
            int availableVinylStock,
            boolean mp3Available,
            BigDecimal lineTotal
    ) {
    }

    public record CartView(List<CartLineView> items, BigDecimal grandTotal) {
    }

    public record OrderConfirmation(java.util.UUID orderId, BigDecimal totalAmount, int lineCount) {
    }

    public record OrderLineView(
            String songTitle,
            String artist,
            String format,
            int quantity,
            BigDecimal unitListPrice,
            BigDecimal lineTotal
    ) {
    }

    public record InvoiceView(
            java.util.UUID orderId,
            java.util.UUID userId,
            String customerName,
            String billingAddress,
            BigDecimal totalAmount,
            java.time.Instant createdAt,
            List<OrderLineView> lines
    ) {
        public String toPlainText() {
            StringBuilder sb = new StringBuilder();
            sb.append("INVOICE / RECHNUNG\n");
            sb.append("========================================\n");
            sb.append("Order ID : ").append(orderId).append("\n");
            sb.append("Date     : ").append(createdAt).append("\n");
            sb.append("Customer : ").append(customerName).append("\n");
            sb.append("Address  : ").append(billingAddress).append("\n");
            sb.append("----------------------------------------\n");
            for (OrderLineView line : lines) {
                sb.append(String.format("%-28s | %-5s | x%-3d | %8s EUR | %8s EUR%n",
                        line.songTitle() + " - " + line.artist(),
                        line.format(),
                        line.quantity(),
                        line.unitListPrice().toPlainString(),
                        line.lineTotal().toPlainString()));
            }
            sb.append("----------------------------------------\n");
            sb.append("TOTAL    : ").append(totalAmount.toPlainString()).append(" EUR\n");
            return sb.toString();
        }
    }
}
