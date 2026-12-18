package erp.load;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.auth.AuthService;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.PasswordHasher;
import erp.fw.core.Role;
import erp.fw.core.WorkflowEngine;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.db.PostgresTestSupport;
import erp.fw.web.ErpWebServer;
import erp.pilot.music.web.MusicPilotWebModule;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("load")
class MusicWebE2ETest {

    private static HikariDataSource dataSource;
    private static PasswordHasher passwordHasher;
    private static ErpWebServer server;
    private static String baseUrl;

    @BeforeAll
    static void startServer() throws Exception {
        DatabaseConfig dbConfig = PostgresTestSupport.configWithMaxPool(10);
        dataSource = DataSourceFactory.create(dbConfig);
        try (Connection conn = dataSource.getConnection()) {
            PostgresTestSupport.resetSchemas(conn);
        }
        DatabaseMigrator.migrate(dataSource);

        passwordHasher = new PasswordHasher(2048, 1, 1, 4);
        WorkflowEngine engine = new WorkflowEngine(dataSource, dbConfig, new ConcurrencyGate());
        AuthService authService = new AuthService(engine, passwordHasher);

        server = new ErpWebServer(authService, engine, false, List.of(new MusicPilotWebModule(engine)));
        int port = server.start(0);
        baseUrl = "http://localhost:" + port;
    }

    @AfterAll
    static void stopServer() {
        if (server != null) {
            server.close();
        }
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void cleanDb() throws Exception {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE music.order_lines, music.orders, music.cart_items, music.tracks, "
                    + "fw.workflow_audit_log, fw.idempotency_keys, fw.sessions, fw.users RESTART IDENTITY CASCADE");
            conn.commit();
        }
    }

    @Test
    void fullEmployeeAndCustomerMusicShopJourneyWithRoleIsolationAndInvoiceExport() throws Exception {
        // Seed Employee
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, "mitarbeiter");
            ps.setString(3, passwordHasher.hash("EmpSecret123!"));
            ps.setString(4, Role.EMPLOYEE.name());
            ps.setString(5, "en");
            ps.executeUpdate();
            conn.commit();
        }

        // 1) Employee logs in and creates a track via plain HTML form POST
        HttpClient empClient = newCookieClient();
        assertEquals(303, postForm(empClient, "/login", Map.of(
                "username", "mitarbeiter",
                "password", "EmpSecret123!",
                "locale", "en"
        )).statusCode());

        HttpResponse<String> empCatalogRes = get(empClient, "/music/catalog");
        assertEquals(200, empCatalogRes.statusCode());
        Document empCatalogDoc = Jsoup.parse(empCatalogRes.body());
        assertNotNull(empCatalogDoc.selectFirst("#employee-catalog-tools"));
        String empCsrf = empCatalogDoc.selectFirst("form[action=/music/tracks] input[name=_csrf]").attr("value");

        Map<String, String> trackForm = new LinkedHashMap<>();
        trackForm.put("_csrf", empCsrf);
        trackForm.put("mbid", "mbid-e2e-1");
        trackForm.put("artist", "The Beatles");
        trackForm.put("album", "Abbey Road");
        trackForm.put("songTitle", "Come Together");
        trackForm.put("genre", "Rock");
        trackForm.put("shelfCd", "SECRET-SHELF-A1");
        trackForm.put("shelfVinyl", "SECRET-SHELF-B1");
        trackForm.put("cdListPrice", "10.99");
        trackForm.put("vinylListPrice", "19.99");
        trackForm.put("mp3ListPrice", "0.99");
        trackForm.put("cdCostPrice", "6.42");
        trackForm.put("vinylCostPrice", "12.84");
        trackForm.put("mp3CostPrice", "0.37");
        trackForm.put("cdStock", "10");
        trackForm.put("vinylStock", "5");
        trackForm.put("mp3Available", "1");

        HttpResponse<String> createRes = postForm(empClient, "/music/tracks", trackForm);
        assertEquals(303, createRes.statusCode());
        assertEquals("/music/catalog", createRes.headers().firstValue("Location").orElse(""));

        // Employee sees shelf codes, cost prices, and /audit log
        HttpResponse<String> empCatalogAfter = get(empClient, "/music/catalog");
        assertTrue(empCatalogAfter.body().contains("SECRET-SHELF-A1"));
        assertTrue(empCatalogAfter.body().contains("6.42"));

        HttpResponse<String> auditRes = get(empClient, "/audit");
        assertEquals(200, auditRes.statusCode());
        assertTrue(auditRes.body().contains("music.track.create"));
        assertTrue(auditRes.body().contains("Come Together"));

        // 2) Customer registers, filters catalog, verifies ZERO cost prices or shelf codes leak in HTML
        HttpClient custClient = newCookieClient();
        assertEquals(303, postForm(custClient, "/register", Map.of(
                "username", "buyer_lisa",
                "password", "BuyerPass123!",
                "confirmPassword", "BuyerPass123!",
                "locale", "en"
        )).statusCode());

        // Customer blocked from /audit
        assertEquals(403, get(custClient, "/audit").statusCode());

        HttpResponse<String> custCatalogRes = get(custClient, "/music/catalog?filtered=1&title=Come&cd=1&vinyl=1&mp3=1");
        assertEquals(200, custCatalogRes.statusCode());
        Document custCatalogDoc = Jsoup.parse(custCatalogRes.body());
        assertTrue(custCatalogDoc.select("script").isEmpty(), "Zero <script> tags allowed in plain HTML UI");
        assertNull(custCatalogDoc.selectFirst("#employee-catalog-tools"));
        assertTrue(custCatalogDoc.text().contains("Come Together"));
        assertFalse(custCatalogRes.body().contains("SECRET-SHELF-A1"), "Shelf codes must never leak to customers");
        assertFalse(custCatalogRes.body().contains("6.42"), "CD cost price must never leak to customers");
        assertFalse(custCatalogRes.body().contains("0.37"), "MP3 cost price must never leak to customers");

        // 3) Customer adds 2 CDs + 1 MP3 to cart -> 2*10.99 + 0.99 = 22.97
        String custCsrf = custCatalogDoc.selectFirst("form[action=/music/cart/items] input[name=_csrf]").attr("value");
        String trackId = custCatalogDoc.selectFirst("form[action=/music/cart/items] input[name=trackId]").attr("value");

        HttpResponse<String> addCartRes = postForm(custClient, "/music/cart/items", Map.of(
                "_csrf", custCsrf,
                "trackId", trackId,
                "cdQty", "2",
                "vinylQty", "0",
                "buyMp3", "1"
        ));
        assertEquals(303, addCartRes.statusCode());
        assertEquals("/music/cart", addCartRes.headers().firstValue("Location").orElse(""));

        HttpResponse<String> cartPage = get(custClient, "/music/cart");
        assertEquals(200, cartPage.statusCode());
        Document cartDoc = Jsoup.parse(cartPage.body());
        assertTrue(cartDoc.text().contains("22.97"));

        String idemKey = cartDoc.selectFirst("form[action=/music/orders] input[name=_idempotencyKey]").attr("value");
        assertFalse(idemKey.isBlank());

        // 4) Checkout via POST /music/orders -> 303 redirect to /music/orders/{id}/invoice
        HttpResponse<String> orderRes = postForm(custClient, "/music/orders", Map.of(
                "_csrf", custCsrf,
                "_idempotencyKey", idemKey,
                "customerName", "Lisa Customer",
                "billingAddress", "Hauptstrasse 7, 10115 Berlin"
        ));
        assertEquals(303, orderRes.statusCode());
        String invoiceLocation = orderRes.headers().firstValue("Location").orElse("");
        assertTrue(invoiceLocation.startsWith("/music/orders/") && invoiceLocation.endsWith("/invoice"));

        // 5) Render printable HTML invoice & download .txt invoice
        HttpResponse<String> invoiceHtml = get(custClient, invoiceLocation);
        assertEquals(200, invoiceHtml.statusCode());
        Document invDoc = Jsoup.parse(invoiceHtml.body());
        assertTrue(invDoc.text().contains("Lisa Customer"));
        assertTrue(invDoc.text().contains("Hauptstrasse 7, 10115 Berlin"));
        assertTrue(invDoc.text().contains("22.97"));

        HttpResponse<String> invoiceTxt = get(custClient, invoiceLocation + ".txt");
        assertEquals(200, invoiceTxt.statusCode());
        assertTrue(invoiceTxt.body().contains("TOTAL    : 22.97 EUR"));
    }

    private static HttpClient newCookieClient() {
        return HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    private static HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> postForm(HttpClient client, String path, Map<String, String> params)
            throws Exception {
        String encoded = params.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                        + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encoded))
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
