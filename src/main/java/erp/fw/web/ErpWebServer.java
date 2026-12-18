package erp.fw.web;

import erp.fw.auth.AuthService;
import erp.fw.auth.AuthSessionOutput;
import erp.fw.auth.CreateEmployeeWorkflow;
import erp.fw.auth.RegisterCustomerWorkflow;
import erp.fw.auth.SessionInfoWorkflow.SessionView;
import erp.fw.core.DomainError;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import gg.jte.ContentType;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import io.javalin.http.SameSite;
import io.javalin.http.staticfiles.Location;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Plain HTML5 + CSS3 HTTP edge server running on Javalin 6 / Jetty 12 with Java 21 Virtual Threads.
 */
public final class ErpWebServer implements AutoCloseable {

    public static final String SESSION_COOKIE = "erp_sid";
    public static final String FLASH_COOKIE = "erp_flash";

    private final AuthService authService;
    private final TemplateEngine templateEngine;
    private final boolean secureCookies;
    private final Javalin app;

    public ErpWebServer(AuthService authService, boolean secureCookies) {
        this.authService = Objects.requireNonNull(authService, "authService must not be null");
        this.secureCookies = secureCookies;
        this.templateEngine = TemplateEngine.createPrecompiled(ContentType.Html);
        this.app = createApp();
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

    private Javalin createApp() {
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
        String locale = resolvePublicLocale(ctx);
        String flashKey = consumeFlashKey(ctx);
        Map<String, Object> model = new HashMap<>();
        model.put("locale", locale);
        model.put("username", "");
        model.put("flashMessage", flashKey == null ? null : I18n.t(locale, flashKey));
        model.put("errorMessage", null);
        renderHtml(ctx, HttpStatus.OK, "login.jte", model);
    }

    private void handleLoginSubmit(Context ctx) {
        String locale = I18n.normalizeCode(ctx.formParam("locale"));
        String username = ctx.formParam("username");
        String password = ctx.formParam("password");

        WorkflowResult<AuthSessionOutput> res =
                authService.login(ctx.ip(), username, password, I18n.toLocale(locale));

        switch (res) {
            case WorkflowResult.Success<AuthSessionOutput> success -> {
                setSessionCookie(ctx, success.value().rawSessionToken());
                setFlashCookie(ctx, "flash.logged_in");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<AuthSessionOutput> failure -> {
                HttpStatus status = httpStatusFor(failure.error());
                Map<String, Object> model = new HashMap<>();
                model.put("locale", locale);
                model.put("username", username == null ? "" : username.trim());
                model.put("flashMessage", null);
                model.put("errorMessage", I18n.t(locale, errorMessageKey(failure.error())));
                renderHtml(ctx, status, "login.jte", model);
            }
        }
    }

    private void handleRegisterPage(Context ctx) {
        String locale = resolvePublicLocale(ctx);
        Map<String, Object> model = new HashMap<>();
        model.put("locale", locale);
        model.put("username", "");
        model.put("errorMessage", null);
        model.put("fieldErrors", Map.of());
        renderHtml(ctx, HttpStatus.OK, "register.jte", model);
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
                setSessionCookie(ctx, success.value().rawSessionToken());
                setFlashCookie(ctx, "flash.registered");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<AuthSessionOutput> failure -> {
                HttpStatus status = httpStatusFor(failure.error());
                Map<String, Object> model = new HashMap<>();
                model.put("locale", locale);
                model.put("username", username == null ? "" : username.trim());
                if (failure.error() instanceof DomainError.ValidationFailed vf) {
                    model.put("errorMessage", null);
                    model.put("fieldErrors", vf.fieldErrors());
                } else {
                    model.put("errorMessage", I18n.t(locale, errorMessageKey(failure.error())));
                    model.put("fieldErrors", Map.of());
                }
                renderHtml(ctx, status, "register.jte", model);
            }
        }
    }

    private void handleDashboard(Context ctx) {
        SessionView session = requireSessionOrRedirect(ctx);
        if (session == null) {
            return;
        }
        String flashKey = consumeFlashKey(ctx);
        Map<String, Object> model = new HashMap<>();
        model.put("session", session);
        model.put("flashMessage", flashKey == null ? null : I18n.t(session.locale(), flashKey));
        model.put("errorMessage", null);
        model.put("employeeFieldErrors", Map.of());
        renderHtml(ctx, HttpStatus.OK, "dashboard.jte", model);
    }

    private void handleLogout(Context ctx) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken == null || rawToken.isBlank()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        WorkflowRequest req = WorkflowRequest.authenticatedPost(
                rawToken, ctx.formParam("_csrf"), Optional.empty(), I18n.toLocale(resolvePublicLocale(ctx)));
        WorkflowResult<Void> res = authService.logout(req);
        if (res instanceof WorkflowResult.Failure<Void> failure
                && failure.error() instanceof DomainError.Forbidden) {
            ctx.status(HttpStatus.FORBIDDEN).result(I18n.t("en", errorMessageKey(failure.error())));
            return;
        }
        clearSessionCookie(ctx);
        setFlashCookie(ctx, "flash.logged_out");
        ctx.redirect("/login", HttpStatus.SEE_OTHER);
    }

    private void handleChangeLocale(Context ctx) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken == null || rawToken.isBlank()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        String targetLocale = ctx.formParam("locale");
        WorkflowRequest req = WorkflowRequest.authenticatedPost(
                rawToken, ctx.formParam("_csrf"), Optional.empty(), I18n.toLocale(targetLocale));
        WorkflowResult<String> res = authService.changeLocale(req, targetLocale);

        switch (res) {
            case WorkflowResult.Success<String> ignored -> {
                setFlashCookie(ctx, "flash.locale_changed");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<String> failure -> handleAuthenticatedPostFailure(ctx, failure.error());
        }
    }

    private void handleCreateEmployee(Context ctx) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken == null || rawToken.isBlank()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        String username = ctx.formParam("username");
        String password = ctx.formParam("password");
        String locale = ctx.formParam("locale");
        WorkflowRequest req = WorkflowRequest.authenticatedPost(
                rawToken, ctx.formParam("_csrf"), Optional.empty(), I18n.toLocale(locale));

        WorkflowResult<CreateEmployeeWorkflow.Output> res =
                authService.createEmployee(req, username, password, locale);

        switch (res) {
            case WorkflowResult.Success<CreateEmployeeWorkflow.Output> ignored -> {
                setFlashCookie(ctx, "flash.employee_created");
                ctx.redirect("/dashboard", HttpStatus.SEE_OTHER);
            }
            case WorkflowResult.Failure<CreateEmployeeWorkflow.Output> failure -> {
                if (failure.error() instanceof DomainError.ValidationFailed
                        || failure.error() instanceof DomainError.Conflict) {
                    SessionView session = requireSessionOrRedirect(ctx);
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
                        model.put("errorMessage", I18n.t(session.locale(), errorMessageKey(failure.error())));
                        model.put("employeeFieldErrors", Map.of());
                    }
                    renderHtml(ctx, httpStatusFor(failure.error()), "dashboard.jte", model);
                } else {
                    handleAuthenticatedPostFailure(ctx, failure.error());
                }
            }
        }
    }

    private SessionView requireSessionOrRedirect(Context ctx) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken == null || rawToken.isBlank()) {
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return null;
        }
        WorkflowRequest req = WorkflowRequest.authenticatedGet(rawToken, I18n.toLocale(resolvePublicLocale(ctx)));
        WorkflowResult<SessionView> res = authService.sessionInfo(req);
        if (res instanceof WorkflowResult.Success<SessionView> success) {
            return success.value();
        }
        clearSessionCookie(ctx);
        ctx.redirect("/login", HttpStatus.SEE_OTHER);
        return null;
    }

    private void handleAuthenticatedPostFailure(Context ctx, DomainError error) {
        if (error instanceof DomainError.Unauthorized) {
            clearSessionCookie(ctx);
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        ctx.status(httpStatusFor(error)).result(I18n.t(resolvePublicLocale(ctx), errorMessageKey(error)));
    }

    private void renderHtml(Context ctx, HttpStatus status, String templateName, Map<String, Object> model) {
        StringOutput output = new StringOutput();
        templateEngine.render(templateName, model, output);
        ctx.status(status).html(output.toString());
    }

    private void setSessionCookie(Context ctx, String rawToken) {
        Cookie cookie = new Cookie(
                SESSION_COOKIE,
                rawToken,
                "/",
                (int) RegisterCustomerWorkflow.SESSION_TTL.toSeconds(),
                secureCookies,
                0,
                true,
                null,
                null,
                SameSite.LAX
        );
        ctx.cookie(cookie);
    }

    private void clearSessionCookie(Context ctx) {
        Cookie expired = new Cookie(
                SESSION_COOKIE,
                "",
                "/",
                0,
                secureCookies,
                0,
                true,
                null,
                null,
                SameSite.LAX
        );
        ctx.cookie(expired);
    }

    private void setFlashCookie(Context ctx, String messageKey) {
        Cookie flash = new Cookie(
                FLASH_COOKIE,
                messageKey,
                "/",
                15,
                secureCookies,
                0,
                true,
                null,
                null,
                SameSite.LAX
        );
        ctx.cookie(flash);
    }

    private String consumeFlashKey(Context ctx) {
        String flashKey = ctx.cookie(FLASH_COOKIE);
        if (flashKey != null && !flashKey.isBlank()) {
            ctx.cookie(new Cookie(FLASH_COOKIE, "", "/", 0, secureCookies, 0, true, null, null, SameSite.LAX));
            return flashKey;
        }
        return null;
    }

    private String resolvePublicLocale(Context ctx) {
        String langParam = ctx.queryParam("lang");
        if (langParam != null && !langParam.isBlank()) {
            return I18n.normalizeCode(langParam);
        }
        String acceptLang = ctx.header("Accept-Language");
        if (acceptLang != null && !acceptLang.isBlank()) {
            return I18n.normalizeCode(acceptLang.split(",")[0]);
        }
        return "de";
    }

    private static HttpStatus httpStatusFor(DomainError error) {
        return switch (error) {
            case DomainError.ValidationFailed ignored -> HttpStatus.UNPROCESSABLE_CONTENT;
            case DomainError.Unauthorized ignored -> HttpStatus.UNAUTHORIZED;
            case DomainError.Forbidden ignored -> HttpStatus.FORBIDDEN;
            case DomainError.NotFound ignored -> HttpStatus.NOT_FOUND;
            case DomainError.Conflict ignored -> HttpStatus.CONFLICT;
            case DomainError.RateLimited ignored -> HttpStatus.TOO_MANY_REQUESTS;
        };
    }

    private static String errorMessageKey(DomainError error) {
        return switch (error) {
            case DomainError.ValidationFailed vf -> vf.fieldErrors().values().stream().findFirst().orElse("error.validation.invalid");
            case DomainError.Unauthorized u -> u.messageKey();
            case DomainError.Forbidden f -> f.messageKey();
            case DomainError.NotFound ignored -> "error.not_found";
            case DomainError.Conflict c -> c.messageKey();
            case DomainError.RateLimited r -> r.messageKey();
        };
    }
}
