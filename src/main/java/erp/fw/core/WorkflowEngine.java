package erp.fw.core;

import erp.fw.audit.AuditEntry;
import erp.fw.audit.AuditJsonSerializer;
import erp.fw.audit.AuditRecorder;
import erp.fw.auth.ConcurrencyGate;
import erp.fw.auth.TokenCrypto;
import erp.fw.db.DataSourceFactory;
import erp.fw.db.DatabaseConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Stateless transactional execution engine for all ERP workflows.
 * <p>
 * Enforces:
 * - Layer 1: Pre-HikariCP per-user / per-IP ConcurrencyGate (Stage A)
 * - Layer 2: Single-transaction opaque SHA-256 session & CSRF & role verification (0ms revocation lag)
 * - Layer 3: Strict PostgreSQL SET LOCAL lock_timeout & statement_timeout
 * - Layer 4: Advisory-locked idempotency replay, JSONB audit flushing, and 40001/40P01 contention retries
 */
public final class WorkflowEngine {

    private static final Logger LOG = LoggerFactory.getLogger(WorkflowEngine.class);

    private static final String SQL_STATE_SERIALIZATION_FAILURE = "40001";
    private static final String SQL_STATE_DEADLOCK_DETECTED = "40P01";
    private static final String SQL_STATE_LOCK_NOT_AVAILABLE = "55P03";
    private static final String SQL_STATE_QUERY_CANCELED = "57014";

    private static final String SESSION_LOOKUP_SQL = """
            SELECT u.id, u.username, u.role, u.locale, u.is_active,
                   s.csrf_secret, s.expires_at, s.revoked_at
            FROM fw.sessions s
            JOIN fw.users u ON u.id = s.user_id
            WHERE s.token_hash = ?
            """;

    private static final String IDEMPOTENCY_SELECT_SQL = """
            SELECT workflow_id, result_ref
            FROM fw.idempotency_keys
            WHERE user_id = ? AND idempotency_key = ?
            """;

    private static final String IDEMPOTENCY_INSERT_SQL = """
            INSERT INTO fw.idempotency_keys (user_id, idempotency_key, workflow_id, result_ref)
            VALUES (?, ?, ?, ?)
            """;

    private static final String AUDIT_INSERT_SQL = """
            INSERT INTO fw.workflow_audit_log
                (correlation_id, workflow_id, actor_user_id, entity_type, entity_id, action, before_state, after_state)
            VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb)
            """;

    private final DataSource dataSource;
    private final DatabaseConfig dbConfig;
    private final ConcurrencyGate concurrencyGate;

    public WorkflowEngine(DataSource dataSource, DatabaseConfig dbConfig, ConcurrencyGate concurrencyGate) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource must not be null");
        this.dbConfig = Objects.requireNonNull(dbConfig, "dbConfig must not be null");
        this.concurrencyGate = Objects.requireNonNull(concurrencyGate, "concurrencyGate must not be null");
    }

    public <I, O> WorkflowResult<O> execute(WorkflowRequest request, Workflow<I, O> workflow, I input) {
        Objects.requireNonNull(request, "request must not be null");
        Objects.requireNonNull(workflow, "workflow must not be null");
        WorkflowSpec spec = Objects.requireNonNull(workflow.spec(), "workflow.spec() must not be null");
        Class<O> outputType = Objects.requireNonNull(workflow.outputType(), "workflow.outputType() must not be null");

        MDC.put("correlationId", request.correlationId().toString());
        try {
            // Stage A pre-DB checks (zero HikariCP connection leased)
            if (spec.requiresAuth() && request.sessionTokenHash().isEmpty()) {
                return new WorkflowResult.Failure<>(new DomainError.Unauthorized("error.auth.required"));
            }
            if (spec.idempotentMutation() && request.idempotencyKey().isEmpty()) {
                return new WorkflowResult.Failure<>(
                        new DomainError.ValidationFailed(Map.of("_idempotencyKey", "error.idempotency.required")));
            }

            // Layer 1: Per-User / Per-IP Concurrency Gate before HikariCP
            Optional<ConcurrencyGate.Permit> permitOpt =
                    concurrencyGate.tryAcquire(request.actorRateLimitKey(), spec.txMode().isWrite());
            if (permitOpt.isEmpty()) {
                LOG.warn("Concurrency gate rejected burst for workflow={} actor={}",
                        spec.id(), request.actorRateLimitKey());
                return new WorkflowResult.Failure<>(new DomainError.RateLimited("error.rate_limited"));
            }

            try (ConcurrencyGate.Permit ignored = permitOpt.get()) {
                return executeWithRetries(request, workflow, spec, outputType, input);
            }
        } finally {
            MDC.remove("correlationId");
        }
    }

    private <I, O> WorkflowResult<O> executeWithRetries(
            WorkflowRequest request,
            Workflow<I, O> workflow,
            WorkflowSpec spec,
            Class<O> outputType,
            I input
    ) {
        int attempt = 0;
        while (true) {
            attempt++;
            long retryBackoffMs = -1L;

            Connection conn = null;
            try {
                conn = dataSource.getConnection();
                if (conn.getAutoCommit()) {
                    conn.setAutoCommit(false);
                }

                // Configure isolation & read-only BEFORE the first SQL statement starts the PG transaction
                int isolation = (spec.txMode() == TxMode.SERIALIZABLE_WRITE)
                        ? Connection.TRANSACTION_SERIALIZABLE
                        : Connection.TRANSACTION_READ_COMMITTED;
                conn.setTransactionIsolation(isolation);
                conn.setReadOnly(spec.txMode() == TxMode.READ_ONLY);

                // Layer 3: Strict transaction-scoped lock & statement timeouts
                DataSourceFactory.applyTransactionTimeouts(conn, dbConfig);

                // Layer 2: In-transaction opaque session, active user, CSRF & role check (0ms revocation lag)
                SessionResolution resolution = resolveSession(conn, request, spec);
                if (resolution.failure() != null) {
                    safeRollback(conn);
                    return new WorkflowResult.Failure<>(resolution.failure());
                }

                WorkflowContext ctx = new WorkflowContext(
                        request.correlationId(),
                        request.requestedAt(),
                        resolution.locale(),
                        resolution.caller(),
                        request.idempotencyKey()
                );

                // Layer 4a: Idempotency check under transaction-scoped advisory lock
                if (spec.idempotentMutation()) {
                    UUID userId = ctx.requireCaller().userId();
                    UUID idemKey = request.idempotencyKey().orElseThrow();
                    acquireIdempotencyAdvisoryLock(conn, userId, idemKey);

                    Optional<IdempotencyRecord> existing = findIdempotencyRecord(conn, userId, idemKey);
                    if (existing.isPresent()) {
                        IdempotencyRecord rec = existing.get();
                        if (!rec.workflowId().equals(spec.id())) {
                            safeRollback(conn);
                            return new WorkflowResult.Failure<>(
                                    new DomainError.Conflict("error.idempotency.workflow_mismatch"));
                        }
                        O replayed = "null".equals(rec.resultRef())
                                ? null
                                : AuditJsonSerializer.fromJson(rec.resultRef(), outputType);
                        conn.commit();
                        return new WorkflowResult.Success<>(replayed, true);
                    }
                }

                // Execute stateless workflow
                AuditRecorder auditRecorder = new AuditRecorder();
                TxContext txContext = new TxContext(conn, auditRecorder);
                O output = workflow.execute(ctx, txContext, input);

                // Layer 4b: Persist idempotency key & flush staged JSONB audit entries in the same TX
                if (spec.idempotentMutation()) {
                    insertIdempotencyRecord(
                            conn,
                            ctx.requireCaller().userId(),
                            request.idempotencyKey().orElseThrow(),
                            spec.id(),
                            output
                    );
                }
                if (!auditRecorder.isEmpty()) {
                    flushAuditEntries(conn, ctx, spec.id(), auditRecorder);
                }

                conn.commit();
                return new WorkflowResult.Success<>(output, false);

            } catch (DomainException domainEx) {
                safeRollback(conn);
                return new WorkflowResult.Failure<>(domainEx.error());

            } catch (SQLException sqlEx) {
                safeRollback(conn);
                String sqlState = sqlEx.getSQLState();

                if (SQL_STATE_SERIALIZATION_FAILURE.equals(sqlState)
                        || SQL_STATE_DEADLOCK_DETECTED.equals(sqlState)) {
                    if (attempt <= spec.maxRetries()) {
                        retryBackoffMs = (15L * attempt) + ThreadLocalRandom.current().nextLong(15L);
                        LOG.info("Transient SQL contention (SQLState={}) in workflow={}, retrying attempt {}/{} after {}ms",
                                sqlState, spec.id(), attempt, spec.maxRetries(), retryBackoffMs);
                    } else {
                        LOG.warn("Exhausted {} retries on SQLState={} in workflow={}",
                                spec.maxRetries(), sqlState, spec.id());
                        return new WorkflowResult.Failure<>(new DomainError.Conflict("error.tx.contention"));
                    }
                } else if (SQL_STATE_LOCK_NOT_AVAILABLE.equals(sqlState)
                        || SQL_STATE_QUERY_CANCELED.equals(sqlState)) {
                    LOG.warn("Transaction timeout (SQLState={}) in workflow={}", sqlState, spec.id());
                    return new WorkflowResult.Failure<>(new DomainError.Conflict("error.tx.timeout"));
                } else {
                    throw new WorkflowExecutionException(
                            spec.id(),
                            request.correlationId(),
                            "Database error (SQLState=" + sqlState + ")",
                            sqlEx
                    );
                }

            } catch (RuntimeException runtimeEx) {
                safeRollback(conn);
                throw new WorkflowExecutionException(
                        spec.id(),
                        request.correlationId(),
                        runtimeEx.getMessage(),
                        runtimeEx
                );

            } finally {
                resetAndCloseConnection(conn);
            }

            // Sleep OUTSIDE the connection scope so HikariCP is never held during backoff
            if (retryBackoffMs >= 0L) {
                try {
                    Thread.sleep(retryBackoffMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return new WorkflowResult.Failure<>(new DomainError.Conflict("error.tx.interrupted"));
                }
            }
        }
    }

    private SessionResolution resolveSession(Connection conn, WorkflowRequest request, WorkflowSpec spec)
            throws SQLException {
        Optional<byte[]> tokenHashOpt = request.sessionTokenHashCopy();
        if (tokenHashOpt.isEmpty()) {
            return new SessionResolution(Optional.empty(), request.fallbackLocale(), null);
        }

        try (PreparedStatement ps = conn.prepareStatement(SESSION_LOOKUP_SQL)) {
            ps.setBytes(1, tokenHashOpt.get());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return invalidSessionOutcome(request, spec);
                }

                boolean isActive = rs.getBoolean("is_active");
                Timestamp revokedAt = rs.getTimestamp("revoked_at");
                Timestamp expiresAt = rs.getTimestamp("expires_at");
                if (!isActive || revokedAt != null || expiresAt == null
                        || !expiresAt.toInstant().isAfter(Instant.now())) {
                    return invalidSessionOutcome(request, spec);
                }

                if (request.enforceCsrf()) {
                    String expectedCsrf = rs.getString("csrf_secret");
                    String providedCsrf = request.csrfToken().orElse(null);
                    if (!TokenCrypto.constantTimeEquals(expectedCsrf, providedCsrf)) {
                        return new SessionResolution(Optional.empty(), request.fallbackLocale(),
                                new DomainError.Forbidden("error.auth.csrf_invalid"));
                    }
                }

                UUID userId = rs.getObject("id", UUID.class);
                String username = rs.getString("username");
                Role role = Role.valueOf(rs.getString("role"));
                String localeTag = rs.getString("locale");
                Locale locale = (localeTag == null || localeTag.isBlank())
                        ? request.fallbackLocale()
                        : Locale.forLanguageTag(localeTag);

                CallerIdentity caller = new CallerIdentity(userId, username, Set.of(role));
                if (spec.requiresAuth() && !caller.hasAnyRole(spec.allowedRoles())) {
                    return new SessionResolution(Optional.empty(), locale,
                            new DomainError.Forbidden("error.auth.forbidden"));
                }

                return new SessionResolution(Optional.of(caller), locale, null);
            }
        }
    }

    private SessionResolution invalidSessionOutcome(WorkflowRequest request, WorkflowSpec spec) {
        if (spec.requiresAuth()) {
            return new SessionResolution(Optional.empty(), request.fallbackLocale(),
                    new DomainError.Unauthorized("error.auth.invalid_session"));
        }
        return new SessionResolution(Optional.empty(), request.fallbackLocale(), null);
    }

    private void acquireIdempotencyAdvisoryLock(Connection conn, UUID userId, UUID idempotencyKey)
            throws SQLException {
        int key1 = (int) (userId.getMostSignificantBits() ^ (userId.getMostSignificantBits() >>> 32));
        int key2 = (int) (idempotencyKey.getLeastSignificantBits() ^ (idempotencyKey.getLeastSignificantBits() >>> 32));
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_advisory_xact_lock(?, ?)")) {
            ps.setInt(1, key1);
            ps.setInt(2, key2);
            ps.execute();
        }
    }

    private Optional<IdempotencyRecord> findIdempotencyRecord(Connection conn, UUID userId, UUID idempotencyKey)
            throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(IDEMPOTENCY_SELECT_SQL)) {
            ps.setObject(1, userId);
            ps.setObject(2, idempotencyKey);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(new IdempotencyRecord(
                            rs.getString("workflow_id"),
                            rs.getString("result_ref")
                    ));
                }
                return Optional.empty();
            }
        }
    }

    private void insertIdempotencyRecord(
            Connection conn,
            UUID userId,
            UUID idempotencyKey,
            String workflowId,
            Object output
    ) throws SQLException {
        String serialized = (output == null) ? "null" : AuditJsonSerializer.toJsonOrNull(output);
        try (PreparedStatement ps = conn.prepareStatement(IDEMPOTENCY_INSERT_SQL)) {
            ps.setObject(1, userId);
            ps.setObject(2, idempotencyKey);
            ps.setString(3, workflowId);
            ps.setString(4, serialized);
            ps.executeUpdate();
        }
    }

    private void flushAuditEntries(
            Connection conn,
            WorkflowContext ctx,
            String workflowId,
            AuditRecorder auditRecorder
    ) throws SQLException {
        UUID actorUserId = ctx.caller().map(CallerIdentity::userId).orElse(null);
        try (PreparedStatement ps = conn.prepareStatement(AUDIT_INSERT_SQL)) {
            for (AuditEntry entry : auditRecorder.entries()) {
                ps.setObject(1, ctx.correlationId());
                ps.setString(2, workflowId);
                if (actorUserId != null) {
                    ps.setObject(3, actorUserId);
                } else {
                    ps.setNull(3, Types.OTHER);
                }
                ps.setString(4, entry.entityType());
                ps.setString(5, entry.entityId());
                ps.setString(6, entry.action().name());

                String beforeJson = AuditJsonSerializer.toJsonOrNull(entry.beforeState());
                if (beforeJson != null) {
                    ps.setString(7, beforeJson);
                } else {
                    ps.setNull(7, Types.VARCHAR);
                }

                String afterJson = AuditJsonSerializer.toJsonOrNull(entry.afterState());
                if (afterJson != null) {
                    ps.setString(8, afterJson);
                } else {
                    ps.setNull(8, Types.VARCHAR);
                }
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void safeRollback(Connection conn) {
        if (conn != null) {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
            }
        }
    }

    private static void resetAndCloseConnection(Connection conn) {
        if (conn != null) {
            try {
                conn.setReadOnly(false);
            } catch (SQLException ignored) {
            }
            try {
                conn.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            } catch (SQLException ignored) {
            }
            try {
                conn.close();
            } catch (SQLException ignored) {
            }
        }
    }

    private record SessionResolution(
            Optional<CallerIdentity> caller,
            Locale locale,
            DomainError failure
    ) {
    }

    private record IdempotencyRecord(
            String workflowId,
            String resultRef
    ) {
    }
}
