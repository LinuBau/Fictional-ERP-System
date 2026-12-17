-- =============================================================================
-- V1: Reusable ERP Workflow Framework Core Schema (fw)
-- =============================================================================

CREATE EXTENSION IF NOT EXISTS citext;

CREATE SCHEMA IF NOT EXISTS fw;

-- 1. Authenticated users & roles
CREATE TABLE fw.users (
    id              UUID PRIMARY KEY,
    username        CITEXT NOT NULL UNIQUE,
    password_hash   TEXT NOT NULL,
    role            TEXT NOT NULL CHECK (role IN ('CUSTOMER', 'EMPLOYEE', 'ADMIN')),
    locale          TEXT NOT NULL DEFAULT 'de' CHECK (locale IN ('de', 'en', 'fr', 'sv')),
    is_active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. Opaque SHA-256 hashed browser sessions (0ms in-transaction revocation, DB-dump safe)
CREATE TABLE fw.sessions (
    token_hash      BYTEA PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    user_id         UUID NOT NULL REFERENCES fw.users(id) ON DELETE CASCADE,
    csrf_secret     TEXT NOT NULL CHECK (char_length(csrf_secret) >= 32),
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ NOT NULL,
    revoked_at      TIMESTAMPTZ
);

CREATE INDEX idx_sessions_user_id ON fw.sessions (user_id);

-- 3. Idempotency registry for stateless HTML form POST double-submit protection
CREATE TABLE fw.idempotency_keys (
    user_id         UUID NOT NULL REFERENCES fw.users(id) ON DELETE CASCADE,
    idempotency_key UUID NOT NULL,
    workflow_id     TEXT NOT NULL,
    result_ref      TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, idempotency_key)
);

-- 4. Transactional workflow audit log with JSONB state snapshots
CREATE TABLE fw.workflow_audit_log (
    id              BIGSERIAL PRIMARY KEY,
    correlation_id  UUID NOT NULL,
    workflow_id     TEXT NOT NULL,
    actor_user_id   UUID REFERENCES fw.users(id),
    entity_type     TEXT NOT NULL,
    entity_id       TEXT NOT NULL,
    action          TEXT NOT NULL CHECK (action IN ('CREATE', 'UPDATE', 'DELETE', 'ORDER', 'IMPORT')),
    before_state    JSONB,
    after_state     JSONB,
    executed_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_executed_at ON fw.workflow_audit_log (executed_at DESC);
CREATE INDEX idx_audit_entity ON fw.workflow_audit_log (entity_type, entity_id);
