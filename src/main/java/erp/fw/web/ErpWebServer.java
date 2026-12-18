package erp.fw.web;

import erp.fw.audit.ListAuditLogWorkflow;
import erp.fw.audit.ListAuditLogWorkflow.AuditLogPage;
import erp.fw.auth.AuthService;
import erp.fw.auth.AuthSessionOutput;
import erp.fw.auth.CreateEmployeeWorkflow;
import erp.fw.auth.SessionInfoWorkflow.SessionView;
import erp.fw.core.DomainError;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.HttpStatus;
import io.javalin.http.staticfiles.Location;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Plain HTML5 + CSS3 HTTP edge server running on Javalin 6 / Jetty 12 with Java 21 Virtual Threads.
 */
public final class ErpWebServer implements AutoCloseable {

    public static final String SESSION_COOKIE = WebSupport.SESSION_COOKIE;
    public static final String FLASH_COOKIE = WebSupport.FLASH_COOKIE;

    private final AuthService authService;
    private final WorkflowEngine engine;
    private final WebSupport web;
    private final ListAuditLogWorkflow listAuditLog = new ListAuditLogWorkflow();
    private final Javalin app;

    public ErpWebServer(AuthService authService, boolean secureCookies) {
        this(authService, null, secureCookies, List.of());
    }

    public ErpWebServer(
            AuthService authService,
            WorkflowEngine engine,
            boolean secureCookies,
            List<WebModule> modules
    ) {
        this.authService = Objects.requireNonNull(authService, "authService must not be null");
        this.engine = engine;
        TemplateEngine templateEngine = TemplateEngine.createPrecompiled(ContentType.Html);
        this.web = new WebSupport(authService, templateEngine, secureCookies);
        this.app = createApp(modules == null ? List.of() : List.copyOf(modules));
    }

    public int start(int port) {
        app.start(port);
        return app.port();
    }

    public int port() {
        return app.port();
    }

    @Override
    public void close() {
        app.stop();
    }

    private Javalin createApp(List<WebModule> modules) {
        Javalin javalin = Javalin.create(config -> {
            config.useVirtualThreads = true;
            config.showJavalinBanner = false;
            config.staticFiles.add("/static", Location.CLASSPATH);
        });

        javalin.before(ctx -> {
            ctx.header("X-Content-Type-Options", "nosniff");
            ctx.header("X-Frame-Options", "DENY");
            ctx.header("Referrer-Policy", "same-origin");
            ctx.header("X-Virtual-Thread", String.valueOf(Thread.currentThread().isVirtual()));
            if (!ctx.path().startsWith("/css/")) {
                ctx.header("Cache-Control", "no-store");
            }
        });

        javalin.get("/health", ctx -> ctx.status(HttpStatus.OK).result("OK"));
        javalin.get("/", this::handleRoot);
        javalin.get("/login", this::handleLoginPage);
        javalin.post("/login", this::handleLoginSubmit);
        javalin.get("/register", this::handleRegisterPage);
        javalin.post("/register", this::handleRegisterSubmit);
        javalin.get("/dashboard", this::handleDashboard);
        javalin.post("/logout", this::handleLogout);
        javalin.post("/settings/locale", this::handleChangeLocale);
        javalin.post("/settings/employees", this::handleCreateEmployee);
        if (engine != null) {
            javalin.get("/audit", this::handleAuditLog);
        }

        for (WebModule module : modules) {
            module.registerRoutes(javalin, web);
        }

        return javalin;
    }

    private void handleRoot(Context ctx) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken != null && !rawToken.isBlank()) {
            ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
        } else {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
        }
    }

    private void handleLoginPage(Context ctx) {
        String locale = web.resolvePublicLocale(ctx);
        String flashKey = web.consumeFlashKey(ctx);
        Map<String, Object> model = new HashMap<>();
        model.put("locale", locale);
        model.put("username", "");
        model.put("flashMessage", flashKey == null ? null : I18n.t(locale, flashKey));
        model.put("errorMessage", null);
        web.renderHtml(ctx, HttpStatus.OK, "login.jte", model);
    }

    private void handleLoginSubmit(Context ctx) {
        String locale = I18n.normalizeCode(ctx.formParam("locale"));
        String username = ctx.formParam("username");
        String password = ctx.formParam("password");

        WorkflowResult<AuthSessionOutput> res =
                authService.login(ctx.ip(), username, password, I18n.toLocale(locale));

        switch (res) {
            case WorkflowResult.Success<AuthSessionOutput> success -> {
                web.setSessionCookie(ctx, success.value().rawSessionToken());
                web.setFlashCookie(ctx, "flash.logged_in");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<AuthSessionOutput> failure -> {
                Map<String, Object> model = new HashMap<>();
                model.put("locale", locale);
                model.put("username", username == null ? "" : username.trim());
                model.put("flashMessage", null);
                model.put("errorMessage", I18n.t(locale, WebSupport.errorMessageKey(failure.error())));
                web.renderHtml(ctx, WebSupport.httpStatusFor(failure.error()), "login.jte", model);
            }
        }
    }

    private void handleRegisterPage(Context ctx) {
        String locale = web.resolvePublicLocale(ctx);
        Map<String, Object> model = new HashMap<>();
        model.put("locale", locale);
        model.put("username", "");
        model.put("errorMessage", null);
        model.put("fieldErrors", Map.of());
        web.renderHtml(ctx, HttpStatus.OK, "register.jte", model);
    }

    private void handleRegisterSubmit(Context ctx) {
        String locale = I18n.normalizeCode(ctx.formParam("locale"));
        String username = ctx.formParam("username");
        String password = ctx.formParam("password");
        String confirmPassword = ctx.formParam("confirmPassword");

        WorkflowResult<AuthSessionOutput> res =
                authService.registerCustomer(ctx.ip(), username, password, confirmPassword, locale);

        switch (res) {
            case WorkflowResult.Success<AuthSessionOutput> success -> {
                web.setSessionCookie(ctx, success.value().rawSessionToken());
                web.setFlashCookie(ctx, "flash.registered");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<AuthSessionOutput> failure -> {
                Map<String, Object> model = new HashMap<>();
                model.put("locale", locale);
                model.put("username", username == null ? "" : username.trim());
                if (failure.error() instanceof DomainError.ValidationFailed vf) {
                    model.put("errorMessage", null);
                    model.put("fieldErrors", vf.fieldErrors());
                } else {
                    model.put("errorMessage", I18n.t(locale, WebSupport.errorMessageKey(failure.error())));
                    model.put("fieldErrors", Map.of());
                }
                web.renderHtml(ctx, WebSupport.httpStatusFor(failure.error()), "register.jte", model);
            }
        }
    }

    private void handleDashboard(Context ctx) {
        SessionView session = web.requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        String flashKey = web.consumeFlashKey(ctx);
        Map<String, Object> model = new HashMap<>();
        model.put("session", session);
        model.put("flashMessage", flashKey == null ? null : I18n.t(session.locale(), flashKey));
        model.put("errorMessage", null);
        model.put("employeeFieldErrors", Map.of());
        web.renderHtml(ctx, HttpStatus.OK, "dashboard.jte", model);
    }

    private void handleAuditLog(Context ctx) {
        SessionView session = web.requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        Optional<WorkflowRequest> reqOpt = web.authenticatedGetRequest(ctx);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowResult<AuditLogPage> res =
                engine.execute(reqOpt.get(), listAuditLog, new ListAuditLogWorkflow.Input(50, 0));
        switch (res) {
            case WorkflowResult.Success<AuditLogPage> success -> {
                Map<String, Object> model = new HashMap<>();
                model.put("session", session);
                model.put("auditPage", success.value());
                web.renderHtml(ctx, HttpStatus.OK, "audit.jte", model);
            }
            case WorkflowResult.Failure<AuditLogPage> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleLogout(Context ctx) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowResult<Void> res = authService.logout(reqOpt.get());
        if (res instanceof WorkflowResult.Failure<Void> failure
                && failure.error() instanceof DomainError.Forbidden) {
            ctx.status(HttpStatus.FORBIDDEN).result(I18n.t("en", WebSupport.errorMessageKey(failure.error())));
            return;
        }
        web.clearSessionCookie(ctx);
        web.setFlashCookie(ctx, "flash.logged_out");
        ctx.redirect("/login", HttpStatus.SEE_OTHER);
    }

    private void handleChangeLocale(Context ctx) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        String targetLocale = ctx.formParam("locale");
        WorkflowResult<String> res = authService.changeLocale(reqOpt.get(), targetLocale);
        switch (res) {
            case WorkflowResult.Success<String> ignored -> {
                web.setFlashCookie(ctx, "flash.locale_changed");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<String> failure -> web.handleAuthenticatedFailure(ctx, failure.error());
        }
    }

    private void handleCreateEmployee(Context ctx) {
        Optional<WorkflowRequest> reqOpt = web.authenticatedPostRequest(ctx, false);
        if (reqOpt.isEmpty()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        String username = ctx.formParam("username");
        String password = ctx.formParam("password");
        String locale = ctx.formParam("locale");

        WorkflowResult<CreateEmployeeWorkflow.Output> res =
                authService.createEmployee(reqOpt.get(), username, password, locale);

        switch (res) {
            case WorkflowResult.Success<CreateEmployeeWorkflow.Output> ignored -> {
                web.setFlashCookie(ctx, "flash.employee_created");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<CreateEmployeeWorkflow.Output> failure -> {
                if (failure.error() instanceof DomainError.ValidationFailed
                        || failure.error() instanceof DomainError.Conflict) {
                    SessionView session = web.requireSessionOrRedirect(ctx);
                    if (session == null) {
                        return;
                    }
                    Map<String, Object> model = new HashMap<>();
                    model.put("session", session);
                    model.put("flashMessage", null);
                    if (failure.error() instanceof DomainError.ValidationFailed vf) {
                        model.put("errorMessage", null);
                        model.put("employeeFieldErrors", vf.fieldErrors());
                    } else {
                        model.put("errorMessage", I18n.t(session.locale(), WebSupport.errorMessageKey(failure.error())));
                        model.put("employeeFieldErrors", Map.of());
                    }
                    web.renderHtml(ctx, WebSupport.httpStatusFor(failure.error()), "dashboard.jte", model);
                } else {
                    web.handleAuthenticatedFailure(ctx, failure.error());
                }
            }
        }
    }
}
