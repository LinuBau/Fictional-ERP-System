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
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("load")
class AuthWebE2ETest {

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

        server = new ErpWebServer(authService, false);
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
    void servesHealthOnVirtualThreadsAndStaticCssWithoutJs() throws Exception {
        HttpClient client = newClient();

        HttpResponse<String> health = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode());
        assertEquals("OK", health.body());
        assertEquals("true", health.headers().firstValue("X-Virtual-Thread").orElse("false"),
                "Javalin/Jetty must dispatch requests on Java 21 Virtual Threads");

        HttpResponse<String> css = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/css/app.css")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, css.statusCode());
        assertTrue(css.body().contains("--primary"));
    }

    @Test
    void fullCustomerHtmlJourneyCsrfProtectionLocaleSwitchAndInstantLogout() throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient client = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        // 1) Register via HTML form POST -> 303 See Other to /dashboard + HttpOnly erp_sid cookie
        HttpResponse<String> regPost = postForm(client, "/register", Map.of(
                "username", "clara_music",
                "password", "SecretPass123!",
                "confirmPassword", "SecretPass123!",
                "locale", "en"
        ));
        assertEquals(303, regPost.statusCode());
        assertEquals("/dashboard", regPost.headers().firstValue("Location").orElse(""));
        String setCookie = String.join("; ", regPost.headers().allValues("Set-Cookie"));
        assertTrue(setCookie.contains("erp_sid="));
        assertTrue(setCookie.toLowerCase().contains("httponly"));

        // Save raw cookie value to test replay after logout
        String savedSessionCookie = cookies.getCookieStore().getCookies().stream()
                .filter(c -> ErpWebServer.SESSION_COOKIE.equals(c.getName()))
                .findFirst().orElseThrow().getValue();

        // 2) GET /dashboard renders plain HTML5 with zero <script> tags and hides employee admin panel
        HttpResponse<String> dash = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/dashboard")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, dash.statusCode());
        Document doc = Jsoup.parse(dash.body());
        assertEquals("en", doc.selectFirst("html").attr("lang"));
        assertTrue(doc.select("script").isEmpty(), "Frontend must be pure HTML + CSS with zero <script> tags");
        assertTrue(doc.text().contains("Welcome, clara_music"));
        assertNull(doc.selectFirst("#employee-admin-panel"), "Customer must never see Employee admin panel");

        String csrfToken = doc.selectFirst("form[action=/settings/locale] input[name=_csrf]").attr("value");
        assertFalse(csrfToken.isBlank());

        // 3) CSRF rejection when _csrf is missing or wrong
        HttpResponse<String> badCsrf = postForm(client, "/settings/locale", Map.of(
                "_csrf", "tampered-csrf-value",
                "locale", "sv"
        ));
        assertEquals(403, badCsrf.statusCode());

        // 4) Valid _csrf switches language to Swedish (sv) via PRG 303 redirect
        HttpResponse<String> switchLocale = postForm(client, "/settings/locale", Map.of(
                "_csrf", csrfToken,
                "locale", "sv"
        ));
        assertEquals(303, switchLocale.statusCode());

        HttpResponse<String> svDash = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/dashboard")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Document svDoc = Jsoup.parse(svDash.body());
        assertEquals("sv", svDoc.selectFirst("html").attr("lang"));
        assertTrue(svDoc.text().contains("Välkommen, clara_music"));

        // 5) Customer attempting employee-only POST /settings/employees gets 403 Forbidden
        HttpResponse<String> forbiddenEmp = postForm(client, "/settings/employees", Map.of(
                "_csrf", csrfToken,
                "username", "hacker_emp",
                "password", "SecretPass123!"
        ));
        assertEquals(403, forbiddenEmp.statusCode());

        // 6) Logout revokes session in fw.sessions; replaying old erp_sid cookie redirects to /login
        HttpResponse<String> logoutRes = postForm(client, "/logout", Map.of("_csrf", csrfToken));
        assertEquals(303, logoutRes.statusCode());
        assertEquals("/login", logoutRes.headers().firstValue("Location").orElse(""));

        HttpClient replayClient = newClient();
        HttpResponse<String> replay = replayClient.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/dashboard"))
                        .header("Cookie", ErpWebServer.SESSION_COOKIE + "=" + savedSessionCookie)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(303, replay.statusCode());
        assertEquals("/login", replay.headers().firstValue("Location").orElse(""));
    }

    @Test
    void employeeLoginSeesAdminPanelAndCanCreateAnotherEmployee() throws Exception {
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, UUID.randomUUID());
            ps.setString(2, "mitarbeiter");
            ps.setString(3, passwordHasher.hash("Mitarbeiter123!"));
            ps.setString(4, Role.EMPLOYEE.name());
            ps.setString(5, "de");
            ps.executeUpdate();
            conn.commit();
        }

        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient client = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> loginRes = postForm(client, "/login", Map.of(
                "username", "mitarbeiter",
                "password", "Mitarbeiter123!",
                "locale", "de"
        ));
        assertEquals(303, loginRes.statusCode());

        HttpResponse<String> dash = client.send(
                HttpRequest.newBuilder(URI.create(baseUrl + "/dashboard")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, dash.statusCode());
        Document doc = Jsoup.parse(dash.body());
        assertNotNull(doc.selectFirst("#employee-admin-panel"), "Employee must see Add Employee form");

        String csrf = doc.selectFirst("form[action=/settings/employees] input[name=_csrf]").attr("value");
        HttpResponse<String> createEmp = postForm(client, "/settings/employees", Map.of(
                "_csrf", csrf,
                "username", "new_staff",
                "password", "StaffPass123!"
        ));
        assertEquals(303, createEmp.statusCode());
        assertEquals("/dashboard", createEmp.headers().firstValue("Location").orElse(""));
    }

    private static HttpClient newClient() {
        return HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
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
