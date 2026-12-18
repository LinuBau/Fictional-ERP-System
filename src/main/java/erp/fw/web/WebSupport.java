package erp.fw.web;

import erp.fw.auth.AuthService;
import erp.fw.auth.RegisterCustomerWorkflow;
import erp.fw.auth.SessionInfoWorkflow.SessionView;
import erp.fw.core.DomainError;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;
import gg.jte.TemplateEngine;
import gg.jte.output.StringOutput;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpStatus;
import io.javalin.http.SameSite;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared stateless HTTP edge helpers (cookie auth, flash banners, JTE rendering, error status mapping)
 * passed to both framework routes and pluggable WebModule route registrars.
 */
public final class WebSupport {

    public static final String SESSION_COOKIE = "erp_sid";
    public static final String FLASH_COOKIE = "erp_flash";

    private final AuthService authService;
    private final TemplateEngine templateEngine;
    private final boolean secureCookies;

    public WebSupport(AuthService authService, TemplateEngine templateEngine, boolean secureCookies) {
        this.authService = Objects.requireNonNull(authService, "authService must not be null");
        this.templateEngine = Objects.requireNonNull(templateEngine, "templateEngine must not be null");
        this.secureCookies = secureCookies;
    }

    public SessionView requireSessionOrRedirect(Context ctx) {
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

    public Optional<WorkflowRequest> authenticatedGetRequest(Context ctx) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        return Optional.of(WorkflowRequest.authenticatedGet(rawToken, I18n.toLocale(resolvePublicLocale(ctx))));
    }

    public Optional<WorkflowRequest> authenticatedPostRequest(Context ctx, boolean withIdempotencyKey) {
        String rawToken = ctx.cookie(SESSION_COOKIE);
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }
        Optional<UUID> idemKey = Optional.empty();
        if (withIdempotencyKey) {
            String rawIdem = ctx.formParam("_idempotencyKey");
            if (rawIdem != null && !rawIdem.isBlank()) {
                try {
                    idemKey = Optional.of(UUID.fromString(rawIdem.trim()));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return Optional.of(WorkflowRequest.authenticatedPost(
                rawToken,
                ctx.formParam("_csrf"),
                idemKey,
                I18n.toLocale(resolvePublicLocale(ctx))
        ));
    }

    public void renderHtml(Context ctx, HttpStatus status, String templateName, Map<String, Object> model) {
        StringOutput output = new StringOutput();
        templateEngine.render(templateName, model, output);
        ctx.status(status).html(output.toString());
    }

    public void setSessionCookie(Context ctx, String rawToken) {
        ctx.cookie(new Cookie(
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
        ));
    }

    public void clearSessionCookie(Context ctx) {
        ctx.cookie(new Cookie(SESSION_COOKIE, "", "/", 0, secureCookies, 0, true, null, null, SameSite.LAX));
    }

    public void setFlashCookie(Context ctx, String messageKey) {
        ctx.cookie(new Cookie(FLASH_COOKIE, messageKey, "/", 15, secureCookies, 0, true, null, null, SameSite.LAX));
    }

    public String consumeFlashKey(Context ctx) {
        String flashKey = ctx.cookie(FLASH_COOKIE);
        if (flashKey != null && !flashKey.isBlank()) {
            ctx.cookie(new Cookie(FLASH_COOKIE, "", "/", 0, secureCookies, 0, true, null, null, SameSite.LAX));
            return flashKey;
        }
        return null;
    }

    public void handleAuthenticatedFailure(Context ctx, DomainError error) {
        if (error instanceof DomainError.Unauthorized) {
            clearSessionCookie(ctx);
            ctx.redirect("/login", HttpStatus.SEE_OTHER);
            return;
        }
        ctx.status(httpStatusFor(error)).result(I18n.t(resolvePublicLocale(ctx), errorMessageKey(error)));
    }

    public String resolvePublicLocale(Context ctx) {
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

    public static HttpStatus httpStatusFor(DomainError error) {
        return switch (error) {
            case DomainError.ValidationFailed ignored -> HttpStatus.UNPROCESSABLE_CONTENT;
            case DomainError.Unauthorized ignored -> HttpStatus.UNAUTHORIZED;
            case DomainError.Forbidden ignored -> HttpStatus.FORBIDDEN;
            case DomainError.NotFound ignored -> HttpStatus.NOT_FOUND;
            case DomainError.Conflict ignored -> HttpStatus.CONFLICT;
            case DomainError.RateLimited ignored -> HttpStatus.TOO_MANY_REQUESTS;
        };
    }

    public static String errorMessageKey(DomainError error) {
        return switch (error) {
            case DomainError.ValidationFailed vf ->
                    vf.fieldErrors().values().stream().findFirst().orElse("error.validation.invalid");
            case DomainError.Unauthorized u -> u.messageKey();
            case DomainError.Forbidden f -> f.messageKey();
            case DomainError.NotFound ignored -> "error.not_found";
            case DomainError.Conflict c -> c.messageKey();
            case DomainError.RateLimited r -> r.messageKey();
        };
    }
}
