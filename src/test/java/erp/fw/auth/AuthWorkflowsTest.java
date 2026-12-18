package erp.fw.auth;

import com.zaxxer.hikari.HikariDataSource;
import erp.fw.core.DomainError;
import erp.fw.core.Role;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import erp.fw.db.DatabaseMigrator;
import erp.fw.db.PostgresTestSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag("db")
class AuthWorkflowsTest {

    private static DatabaseConfig dbConfig;
    private static HikariDataSource dataSource;

    private AuthService authService;
    private PasswordHasher passwordHasher;

    @BeforeAll
    static void setUpPool() throws Exception {
        dbConfig = PostgresTestSupport.configWithMaxPool(8);
        dataSource = DataSourceFactory.create(dbConfig);
        try (Connection conn = dataSource.getConnection()) {
            PostgresTestSupport.resetSchemas(conn);
        }
        DatabaseMigrator.migrate(dataSource);
    }

    @AfterAll
    static void closePool() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @BeforeEach
    void resetAndInit() throws Exception {
        passwordHasher = new PasswordHasher(2048, 1, 1, 4);
        WorkflowEngine engine = new WorkflowEngine(dataSource, dbConfig, new ConcurrencyGate());
        authService = new AuthService(engine, passwordHasher);

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("TRUNCATE music.order_lines, music.orders, music.cart_items, music.tracks, "
                    + "fw.workflow_audit_log, fw.idempotency_keys, fw.sessions, fw.users RESTART IDENTITY CASCADE");
            conn.commit();
        }
    }

    @Test
    void registerLoginLocaleChangeAndZeroMsLogoutFlow() throws Exception {
        // 1) Register customer
        WorkflowResult<AuthSessionOutput> regRes =
                authService.registerCustomer("127.0.0.1", "Alice", "Password123!", "Password123!", "en");
        AuthSessionOutput reg = assertSuccess(regRes);
        assertEquals("Alice", reg.username());
        assertEquals(Role.CUSTOMER, reg.role());
        assertEquals("en", reg.locale());

        // Audit snapshot must NOT contain password hash
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT after_state::text FROM fw.workflow_audit_log");
             ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            String json = rs.getString(1);
            assertTrue(json.contains("Alice"));
            assertFalse(json.contains("argon2id"));
            conn.rollback();
        }

        // 2) Duplicate CITEXT username ("alice") fails with Conflict
        WorkflowResult<AuthSessionOutput> dupRes =
                authService.registerCustomer("127.0.0.1", "alice", "OtherPass99!", "OtherPass99!", "de");
        assertInstanceOf(DomainError.Conflict.class, assertFailure(dupRes));

        // 3) Change locale from en -> fr
        WorkflowRequest localeReq = WorkflowRequest.authenticatedPost(
                reg.rawSessionToken(), reg.csrfSecret(), Optional.empty(), Locale.ENGLISH);
        assertEquals("fr", assertSuccess(authService.changeLocale(localeReq, "fr")));

        SessionInfoWorkflow.SessionView view = assertSuccess(authService.sessionInfo(
                WorkflowRequest.authenticatedGet(reg.rawSessionToken(), Locale.GERMAN)));
        assertEquals("fr", view.locale());
        assertEquals(reg.csrfSecret(), view.csrfSecret());

        // 4) Logout revokes session immediately (0ms lag)
        WorkflowRequest logoutReq = WorkflowRequest.authenticatedPost(
                reg.rawSessionToken(), reg.csrfSecret(), Optional.empty(), Locale.FRENCH);
        assertSuccess(authService.logout(logoutReq));

        WorkflowResult<SessionInfoWorkflow.SessionView> afterLogout = authService.sessionInfo(
                WorkflowRequest.authenticatedGet(reg.rawSessionToken(), Locale.FRENCH));
        assertInstanceOf(DomainError.Unauthorized.class, assertFailure(afterLogout));

        // 5) Login again with valid and invalid passwords
        assertInstanceOf(DomainError.Unauthorized.class,
                assertFailure(authService.login("127.0.0.1", "alice", "WrongPass!", Locale.GERMAN)));
        AuthSessionOutput loggedIn = assertSuccess(
                authService.login("127.0.0.1", "alice", "Password123!", Locale.GERMAN));
        assertEquals("Alice", loggedIn.username());
        assertEquals("fr", loggedIn.locale());
    }

    @Test
    void createEmployeeRequiresEmployeeOrAdminRole() throws Exception {
        AuthSessionOutput customer = assertSuccess(
                authService.registerCustomer("127.0.0.1", "cust_bob", "Password123!", "Password123!", "de"));

        // Customer cannot create an employee
        WorkflowRequest custReq = WorkflowRequest.authenticatedPost(
                customer.rawSessionToken(), customer.csrfSecret(), Optional.empty(), Locale.GERMAN);
        assertInstanceOf(DomainError.Forbidden.class,
                assertFailure(authService.createEmployee(custReq, "new_emp", "EmpSecret99!", "de")));

        // Seed an employee directly, log in, and create a second employee
        UUID empId = UUID.randomUUID();
        try (Connection conn = dataSource.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO fw.users (id, username, password_hash, role, locale) VALUES (?, ?, ?, ?, ?)")) {
            ps.setObject(1, empId);
            ps.setString(2, "mitarbeiter");
            ps.setString(3, passwordHasher.hash("AdminSecret99!"));
            ps.setString(4, Role.EMPLOYEE.name());
            ps.setString(5, "de");
            ps.executeUpdate();
            conn.commit();
        }

        AuthSessionOutput empSession = assertSuccess(
                authService.login("127.0.0.1", "mitarbeiter", "AdminSecret99!", Locale.GERMAN));
        WorkflowRequest empReq = WorkflowRequest.authenticatedPost(
                empSession.rawSessionToken(), empSession.csrfSecret(), Optional.empty(), Locale.GERMAN);

        CreateEmployeeWorkflow.Output created = assertSuccess(
                authService.createEmployee(empReq, "emp_linus", "LinusPass99!", "sv"));
        assertEquals("emp_linus", created.username());
        assertEquals(Role.EMPLOYEE, created.role());
        assertEquals("sv", created.locale());

        // Newly created employee can sign in immediately
        AuthSessionOutput linusLogin = assertSuccess(
                authService.login("127.0.0.1", "emp_linus", "LinusPass99!", Locale.GERMAN));
        assertEquals(Role.EMPLOYEE, linusLogin.role());
    }

    private static <T> T assertSuccess(WorkflowResult<T> result) {
        if (result instanceof WorkflowResult.Success<T> s) {
            return s.value();
        }
        throw new AssertionError("Expected Success but got: " + result);
    }

    private static <T> DomainError assertFailure(WorkflowResult<T> result) {
        if (result instanceof WorkflowResult.Failure<T> f) {
            return f.error();
        }
        throw new AssertionError("Expected Failure but got: " + result);
    }
}
