package erp.fw.auth;

import erp.fw.core.DomainError;
import erp.fw.core.WorkflowEngine;
import erp.fw.core.WorkflowRequest;
import erp.fw.core.WorkflowResult;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Stateless Stage A authentication coordinator that keeps Argon2id hashing outside DB transactions
 * while delegating every SQL read/write to transactional Workflows.
 */
public final class AuthService {

    public static final int MIN_PASSWORD_LENGTH = 8;

    private final WorkflowEngine engine;
    private final PasswordHasher passwordHasher;
    private final RegisterCustomerWorkflow registerWorkflow = new RegisterCustomerWorkflow();
    private final LookupUserForLoginWorkflow lookupWorkflow = new LookupUserForLoginWorkflow();
    private final CreateSessionWorkflow createSessionWorkflow = new CreateSessionWorkflow();
    private final LogoutWorkflow logoutWorkflow = new LogoutWorkflow();
    private final CreateEmployeeWorkflow createEmployeeWorkflow = new CreateEmployeeWorkflow();
    private final ChangeLocaleWorkflow changeLocaleWorkflow = new ChangeLocaleWorkflow();
    private final SessionInfoWorkflow sessionInfoWorkflow = new SessionInfoWorkflow();

    public AuthService(WorkflowEngine engine, PasswordHasher passwordHasher) {
        this.engine = Objects.requireNonNull(engine, "engine must not be null");
        this.passwordHasher = Objects.requireNonNull(passwordHasher, "passwordHasher must not be null");
    }

    public WorkflowResult<AuthSessionOutput> registerCustomer(
            String clientIp,
            String username,
            String password,
            String confirmPassword,
            String locale
    ) {
        String cleanUser = username == null ? "" : username.trim();
        if (cleanUser.length() < 3 || cleanUser.length() > 50) {
            return new WorkflowResult.Failure<>(new DomainError.ValidationFailed(
                    Map.of("username", "error.validation.username_length")));
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            return new WorkflowResult.Failure<>(new DomainError.ValidationFailed(
                    Map.of("password", "error.validation.password_too_short")));
        }
        if (confirmPassword != null && !password.equals(confirmPassword)) {
            return new WorkflowResult.Failure<>(new DomainError.ValidationFailed(
                    Map.of("confirmPassword", "error.validation.password_mismatch")));
        }

        // Stage A: compute Argon2id OUTSIDE any PostgreSQL transaction
        String hash = passwordHasher.hash(password);
        WorkflowRequest req = WorkflowRequest.anonymous(clientIp, Locale.forLanguageTag(locale == null ? "de" : locale));
        return engine.execute(req, registerWorkflow, new RegisterCustomerWorkflow.Input(cleanUser, hash, locale));
    }

    public WorkflowResult<AuthSessionOutput> login(String clientIp, String username, String password, Locale fallbackLocale) {
        if (username == null || username.isBlank() || password == null || password.isEmpty()) {
            return new WorkflowResult.Failure<>(new DomainError.Unauthorized("error.auth.invalid_credentials"));
        }

        // Stage B1 (READ_ONLY ~1ms): fetch user record
        WorkflowRequest lookupReq = WorkflowRequest.anonymous(clientIp, fallbackLocale);
        WorkflowResult<LookupUserForLoginWorkflow.Output> lookupRes =
                engine.execute(lookupReq, lookupWorkflow, new LookupUserForLoginWorkflow.Input(username));

        if (lookupRes instanceof WorkflowResult.Failure<LookupUserForLoginWorkflow.Output> failure) {
            return new WorkflowResult.Failure<>(failure.error());
        }
        LookupUserForLoginWorkflow.Output user =
                ((WorkflowResult.Success<LookupUserForLoginWorkflow.Output>) lookupRes).value();

        // Stage A (zero DB connection held): verify Argon2id with constant-time dummy fallback
        if (!user.found() || !user.active()) {
            passwordHasher.verifyDummy(password);
            return new WorkflowResult.Failure<>(new DomainError.Unauthorized("error.auth.invalid_credentials"));
        }
        if (!passwordHasher.verify(password, user.passwordHash())) {
            return new WorkflowResult.Failure<>(new DomainError.Unauthorized("error.auth.invalid_credentials"));
        }

        // Stage B2 (READ_WRITE ~1ms): persist new opaque session in fw.sessions
        WorkflowRequest sessionReq = WorkflowRequest.anonymous(clientIp, fallbackLocale);
        return engine.execute(sessionReq, createSessionWorkflow, new CreateSessionWorkflow.Input(user.userId()));
    }

    public WorkflowResult<Void> logout(WorkflowRequest authenticatedPostRequest) {
        byte[] hash = authenticatedPostRequest.sessionTokenHashCopy().orElse(null);
        return engine.execute(authenticatedPostRequest, logoutWorkflow, new LogoutWorkflow.Input(hash));
    }

    public WorkflowResult<CreateEmployeeWorkflow.Output> createEmployee(
            WorkflowRequest authenticatedPostRequest,
            String username,
            String password,
            String locale
    ) {
        String cleanUser = username == null ? "" : username.trim();
        if (cleanUser.length() < 3 || cleanUser.length() > 50) {
            return new WorkflowResult.Failure<>(new DomainError.ValidationFailed(
                    Map.of("username", "error.validation.username_length")));
        }
        if (password == null || password.length() < MIN_PASSWORD_LENGTH) {
            return new WorkflowResult.Failure<>(new DomainError.ValidationFailed(
                    Map.of("password", "error.validation.password_too_short")));
        }
        // Stage A: compute Argon2id OUTSIDE any PostgreSQL transaction
        String hash = passwordHasher.hash(password);
        return engine.execute(
                authenticatedPostRequest,
                createEmployeeWorkflow,
                new CreateEmployeeWorkflow.Input(cleanUser, hash, locale)
        );
    }

    public WorkflowResult<String> changeLocale(WorkflowRequest authenticatedPostRequest, String locale) {
        return engine.execute(authenticatedPostRequest, changeLocaleWorkflow, new ChangeLocaleWorkflow.Input(locale));
    }

    public WorkflowResult<SessionInfoWorkflow.SessionView> sessionInfo(WorkflowRequest authenticatedGetRequest) {
        byte[] hash = authenticatedGetRequest.sessionTokenHashCopy().orElse(null);
        return engine.execute(authenticatedGetRequest, sessionInfoWorkflow, new SessionInfoWorkflow.Input(hash));
    }
}
