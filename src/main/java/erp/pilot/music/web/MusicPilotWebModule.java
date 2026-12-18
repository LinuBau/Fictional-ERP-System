package erp.pilot.music.web;

import erp.fw.auth.SessionInfoWorkflow.SessionView;
import erp.fw.core.DomainError;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import erp.fw.web.I18n;
import erp.fw.web.WebModule;
import erp.fw.web.WebSupport;
import erp.pilot.music.model.CatalogModels.CartView;
import erp.pilot.music.model.CatalogModels.CatalogPage;
import erp.pilot.music.model.CatalogModels.InvoiceView;
import erp.pilot.music.model.CatalogModels.OrderConfirmation;
import erp.pilot.music.model.CatalogModels.TrackFilter;
import erp.pilot.music.model.Track;
import erp.pilot.music.workflows.CreateTrackWorkflow;
import erp.pilot.music.workflows.DeleteTrackWorkflow;
import erp.pilot.music.workflows.GetCartWorkflow;
import erp.pilot.music.workflows.GetInvoiceWorkflow;
import erp.pilot.music.workflows.GetTrackWorkflow;
import erp.pilot.music.workflows.ImportCsvCatalogWorkflow;
import erp.pilot.music.workflows.PlaceOrderWorkflow;
import erp.pilot.music.workflows.RemoveCartItemWorkflow;
import erp.pilot.music.workflows.SearchCatalogWorkflow;
import erp.pilot.music.workflows.TrackMapper.TrackPayload;
import erp.pilot.music.workflows.UpdateTrackWorkflow;
import erp.pilot.music.workflows.UpsertCartItemWorkflow;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.UploadedFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Pluggable Phase 1 Music Pilot web module registering plain HTML5 + CSS3 routes on ErpWebServer.
 */
public final class MusicPilotWebModule implements WebModule {

    private final WorkflowEngine engine;
    private final SearchCatalogWorkflow searchCatalog = new SearchCatalogWorkflow();
    private final GetTrackWorkflow getTrack = new GetTrackWorkflow();
    private final CreateTrackWorkflow createTrack = new CreateTrackWorkflow();
    private final UpdateTrackWorkflow updateTrack = new UpdateTrackWorkflow();
    private final DeleteTrackWorkflow deleteTrack = new DeleteTrackWorkflow();
    private final ImportCsvCatalogWorkflow importCsv = new ImportCsvCatalogWorkflow();
    private final GetCartWorkflow getCart = new GetCartWorkflow();
    private final UpsertCartItemWorkflow upsertCartItem = new UpsertCartItemWorkflow();
    private final RemoveCartItemWorkflow removeCartItem = new RemoveCartItemWorkflow();
    private final PlaceOrderWorkflow placeOrder = new PlaceOrderWorkflow();
    private final GetInvoiceWorkflow getInvoice = new GetInvoiceWorkflow();

    public MusicPilotWebModule(WorkflowEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine must not be null");
    }

    @Override
    public void registerRoutes(Javalin app, WebSupport web) {
        app.get("/music/catalog", ctx -> handleCatalog(ctx, web));
        app.post("/music/tracks", ctx -> handleCreateTrack(ctx, web));
        app.get("/music/tracks/{id}/edit", ctx -> handleEditTrackPage(ctx, web));
        app.post("/music/tracks/{id}", ctx -> handleUpdateTrack(ctx, web));
        app.post("/music/tracks/{id}/delete", ctx -> handleDeleteTrack(ctx, web));
        app.post("/music/import", ctx -> handleImportCsv(ctx, web));

        app.get("/music/cart", ctx -> handleCartPage(ctx, web));
        app.post("/music/cart/items", ctx -> handleUpsertCartItem(ctx, web));
        app.post("/music/cart/items/{trackId}/remove", ctx -> handleRemoveCartItem(ctx, web));

        app.post("/music/orders", ctx -> handlePlaceOrder(ctx, web));
        app.get("/music/orders/{id}/invoice", ctx -> handleInvoiceHtml(ctx, web));
        app.get("/music/orders/{id}/invoice.txt", ctx -> handleInvoiceTxt(ctx, web));
    }

    private void handleCatalog(Context ctx, WebSupport web) {
        SessionView session = web.requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        Optional<WorkflowRequest> reqOpt = web.authenticatedGetRequest(ctx);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }

        TrackFilter filter = parseFilter(ctx);
        WorkflowResult<CatalogPage> res = engine.execute(reqOpt.get(), searchCatalog, filter);
        switch (res) {
            case WorkflowResult.Success<CatalogPage> success -> {
                String flashKey = web.consumeFlashKey(ctx);
                Map<String, Object> model = new HashMap<>();
                model.put("session", session);
                model.put("catalog", success.value());
                model.put("filter", filter);
                model.put("flashMessage", flashKey == null ? null : I18n.t(session.locale(), flashKey));
                model.put("errorMessage", null);
                web.renderHtml(ctx, HttpStatus.OK, "catalog.jte", model);
            }
            case WorkflowResult.Failure<CatalogPage> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleCreateTrack(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        TrackPayload payload = parseTrackPayload(ctx);
        WorkflowResult<Track> res = engine.execute(reqOpt.get(), createTrack, payload);
        switch (res) {
            case WorkflowResult.Success<Track> ignored -> {
                web.setFlashCookie(ctx, "flash.track_created");
                ctx.redirect("/music/catalog", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<Track> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleEditTrackPage(Context ctx, WebSupport web) {
        SessionView session = web.requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        if (!session.isEmployeeOrAdmin()) {
            ctx.status(HttpStatus.FORBIDDEN).result(I18n.t(session.locale(), "error.auth.forbidden"));
            return;
        }
        long id = parseLongOrMinusOne(ctx.pathParam("id"));
        Optional<WorkflowRequest> reqOpt = web.authenticatedGetRequest(ctx);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowResult<Track> res = engine.execute(reqOpt.get(), getTrack, id);
        switch (res) {
            case WorkflowResult.Success<Track> success -> {
                Map<String, Object> model = new HashMap<>();
                model.put("session", session);
                model.put("track", success.value());
                model.put("errorMessage", null);
                web.renderHtml(ctx, HttpStatus.OK, "track_edit.jte", model);
            }
            case WorkflowResult.Failure<Track> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleUpdateTrack(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        long id = parseLongOrMinusOne(ctx.pathParam("id"));
        int version = parseIntOrDefault(ctx.formParam("version"), 1);
        TrackPayload payload = parseTrackPayload(ctx);

        WorkflowResult<Track> res = engine.execute(reqOpt.get(), updateTrack,
                new UpdateTrackWorkflow.Input(id, version, payload));
        switch (res) {
            case WorkflowResult.Success<Track> ignored -> {
                web.setFlashCookie(ctx, "flash.track_updated");
                ctx.redirect("/music/catalog", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<Track> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleDeleteTrack(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        long id = parseLongOrMinusOne(ctx.pathParam("id"));
        WorkflowResult<Void> res = engine.execute(reqOpt.get(), deleteTrack, id);
        switch (res) {
            case WorkflowResult.Success<Void> ignored -> {
                web.setFlashCookie(ctx, "flash.track_deleted");
                ctx.redirect("/music/catalog", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<Void> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleImportCsv(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        UploadedFile file = ctx.uploadedFile("csvFile");
        String content = "";
        String name = "upload.csv";
        if (file != null) {
            name = file.filename();
            try (var in = file.content()) {
                content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                ctx.status(HttpStatus.BAD_REQUEST).result("Failed to read uploaded CSV");
                return;
            }
        }
        WorkflowResult<ImportCsvCatalogWorkflow.ImportSummary> res =
                engine.execute(reqOpt.get(), importCsv, new ImportCsvCatalogWorkflow.Input(content, name));
        switch (res) {
            case WorkflowResult.Success<ImportCsvCatalogWorkflow.ImportSummary> ignored -> {
                web.setFlashCookie(ctx, "flash.csv_imported");
                ctx.redirect("/music/catalog", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<ImportCsvCatalogWorkflow.ImportSummary> failure ->
                    web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleCartPage(Context ctx, WebSupport web) {
        SessionView session = web.requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        Optional<WorkflowRequest> reqOpt = web.authenticatedGetRequest(ctx);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowResult<CartView> res = engine.execute(reqOpt.get(), getCart, null);
        switch (res) {
            case WorkflowResult.Success<CartView> success -> {
                String flashKey = web.consumeFlashKey(ctx);
                Map<String, Object> model = new HashMap<>();
                model.put("session", session);
                model.put("cart", success.value());
                model.put("idempotencyKey", UUID.randomUUID().toString());
                model.put("flashMessage", flashKey == null ? null : I18n.t(session.locale(), flashKey));
                model.put("errorMessage", null);
                web.renderHtml(ctx, HttpStatus.OK, "cart.jte", model);
            }
            case WorkflowResult.Failure<CartView> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleUpsertCartItem(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        long trackId = parseLongOrMinusOne(ctx.formParam("trackId"));
        int cdQty = parseIntOrDefault(ctx.formParam("cdQty"), 0);
        int vinylQty = parseIntOrDefault(ctx.formParam("vinylQty"), 0);
        boolean buyMp3 = "1".equals(ctx.formParam("buyMp3")) || "on".equalsIgnoreCase(ctx.formParam("buyMp3"));

        WorkflowResult<Void> res = engine.execute(reqOpt.get(), upsertCartItem,
                new UpsertCartItemWorkflow.Input(trackId, cdQty, vinylQty, buyMp3));
        switch (res) {
            case WorkflowResult.Success<Void> ignored -> {
                web.setFlashCookie(ctx, "flash.cart_updated");
                ctx.redirect("/music/cart", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<Void> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleRemoveCartItem(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        long trackId = parseLongOrMinusOne(ctx.pathParam("trackId"));
        WorkflowResult<Void> res = engine.execute(reqOpt.get(), removeCartItem, trackId);
        switch (res) {
            case WorkflowResult.Success<Void> ignored -> {
                web.setFlashCookie(ctx, "flash.cart_removed");
                ctx.redirect("/music/cart", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<Void> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handlePlaceOrder(Context ctx, WebSupport web) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, true);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        String customerName = ctx.formParam("customerName");
        String billingAddress = ctx.formParam("billingAddress");

        WorkflowResult<OrderConfirmation> res = engine.execute(reqOpt.get(), placeOrder,
                new PlaceOrderWorkflow.Input(customerName, billingAddress));
        switch (res) {
            case WorkflowResult.Success<OrderConfirmation> success -> {
                web.setFlashCookie(ctx, "flash.order_placed");
                ctx.redirect("/music/orders/" + success.value().orderId() + "/invoice", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<OrderConfirmation> failure ->
                    web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleInvoiceHtml(Context ctx, WebSupport web) {
        SessionView session = web.requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        UUID orderId = parseUuidOrNull(ctx.pathParam("id"));
        Optional<WorkflowRequest> reqOpt = web.authenticatedGetRequest(ctx);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowResult<InvoiceView> res = engine.execute(reqOpt.get(), getInvoice, orderId);
        switch (res) {
            case WorkflowResult.Success<InvoiceView> success -> {
                String flashKey = web.consumeFlashKey(ctx);
                Map<String, Object> model = new HashMap<>();
                model.put("session", session);
                model.put("invoice", success.value());
                model.put("flashMessage", flashKey == null ? null : I18n.t(session.locale(), flashKey));
                web.renderHtml(ctx, HttpStatus.OK, "invoice.jte", model);
            }
            case WorkflowResult.Failure<InvoiceView> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleInvoiceTxt(Context ctx, WebSupport web) {
        UUID orderId = parseUuidOrNull(ctx.pathParam("id"));
        Optional<WorkflowRequest> reqOpt = web.authenticatedGetRequest(ctx);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowResult<InvoiceView> res = engine.execute(reqOpt.get(), getInvoice, orderId);
        switch (res) {
            case WorkflowResult.Success<InvoiceView> success -> {
                ctx.header("Content-Disposition", "attachment; filename=\"invoice-" + orderId + ".txt\"");
                ctx.contentType("text/plain; charset=UTF-8").result(success.value().toPlainText());
            }
            case WorkflowResult.Failure<InvoiceView> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private static TrackFilter parseFilter(Context ctx) {
        boolean filtered = "1".equals(ctx.queryParam("filtered"));
        boolean includeCd = !filtered || "1".equals(ctx.queryParam("cd"));
        boolean includeVinyl = !filtered || "1".equals(ctx.queryParam("vinyl"));
        boolean includeMp3 = !filtered || "1".equals(ctx.queryParam("mp3"));
        return new TrackFilter(
                ctx.queryParam("title"),
                ctx.queryParam("artist"),
                ctx.queryParam("album"),
                ctx.queryParam("genre"),
                includeCd,
                includeVinyl,
                includeMp3,
                parseNullableDecimal(ctx.queryParam("minPrice")),
                parseNullableDecimal(ctx.queryParam("maxPrice")),
                200,
                0
        );
    }

    private static TrackPayload parseTrackPayload(Context ctx) {
        return new TrackPayload(
                ctx.formParam("mbid"),
                ctx.formParam("artist"),
                ctx.formParam("album"),
                ctx.formParam("songTitle"),
                ctx.formParam("genre"),
                ctx.formParam("shelfCd"),
                ctx.formParam("shelfVinyl"),
                parseDecimalOrDefault(ctx.formParam("cdListPrice"), BigDecimal.ZERO),
                parseDecimalOrDefault(ctx.formParam("vinylListPrice"), BigDecimal.ZERO),
                parseDecimalOrDefault(ctx.formParam("mp3ListPrice"), BigDecimal.ZERO),
                parseDecimalOrDefault(ctx.formParam("cdCostPrice"), BigDecimal.ZERO),
                parseDecimalOrDefault(ctx.formParam("vinylCostPrice"), BigDecimal.ZERO),
                parseDecimalOrDefault(ctx.formParam("mp3CostPrice"), BigDecimal.ZERO),
                parseIntOrDefault(ctx.formParam("cdStock"), 0),
                parseIntOrDefault(ctx.formParam("vinylStock"), 0),
                "1".equals(ctx.formParam("mp3Available")) || "on".equalsIgnoreCase(ctx.formParam("mp3Available"))
        );
    }

    private static BigDecimal parseNullableDecimal(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(raw.trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal parseDecimalOrDefault(String raw, BigDecimal fallback) {
        BigDecimal parsed = parseNullableDecimal(raw);
        return parsed != null ? parsed : fallback;
    }

    private static int parseIntOrDefault(String raw, int fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long parseLongOrMinusOne(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static UUID parseUuidOrNull(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
