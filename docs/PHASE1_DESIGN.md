# Phase 1 Design Document: Stateless Transactional ERP Workflow Framework

**Status:** Draft (Phase 1 Architecture)  
**Target Stack:** Java 21 (Virtual Threads) · PostgreSQL 16+ · Plain HTML5 & CSS3 · JUnit 5 & Testcontainers  
**Development Roadmap:**
- **Phase 1 (This Document):** Core stateless workflow & transaction engine, plain HTML/CSS web layer, opaque DB-backed session auth + 4-layer concurrency/lock guardrails, comprehensive automated test & concurrency suite, and the **Music Shop** domain migrated as the pilot testbed.
- **Phase 2 (Future):** Light, standard-conformant default ERP data model + user-extensible data model and customizable internal workflows.

---

## 1. Motivation & Core Principles

The legacy project is a stateful single-user Java Swing desktop app backed by flat CSV/binary files (`Songs.csv`, `Changelogs.csv`, `logindata.data`). Phase 1 re-architects it into a **multi-user ERP workflow framework** guided by five strict invariants:

1. **Every Task is a Workflow:** Every operation—whether placing an order, updating stock, logging in, or querying a filtered catalog—is modeled as an explicit, typed `Workflow<I, O>`.
2. **Every Workflow is Transactional:** Every workflow executes inside a managed PostgreSQL transaction (`BEGIN` → execute → audit → `COMMIT`, or full `ROLLBACK` on any error).
3. **Stateless Execution (Upfront Context):** Workflows hold zero mutable instance state and zero server-memory session state. Everything a workflow needs (`WorkflowContext` + immutable input `I`) is assembled and verified *before* the workflow begins.
4. **Virtual Threads + Short DB Leases:** Each HTTP request runs on a lightweight Java 21 Virtual Thread (`Thread.ofVirtual()`). Database connections are leased *only* for the transactional SQL execution window—never held during HTTP parsing, password hashing, or HTML template rendering.
5. **Plain Semantic HTML5 + CSS3 Frontend:** No SPA or JavaScript framework. All interactions use standard HTML `<form>` submissions, links, Post/Redirect/Get (`303 See Other`), and server-rendered templates styled with modern CSS.

### Non-Goals for Phase 1
- Generalized multi-industry ERP schema (deferred to **Phase 2**).
- User-defined custom fields, custom entities, and runtime workflow builder UI (deferred to **Phase 2**).
- Client-side JavaScript state management or JSON REST APIs for SPAs.

---

## 2. High-Level Architecture & Request Lifecycle

```mermaid
flowchart LR
    Browser["Browser (Plain HTML5 + CSS3)"]
    Edge["Stage A: HTTP Edge & Per-User Concurrency Gate (Virtual Thread)"]
    Engine["Stage B: WorkflowEngine (Session + Timeouts + TX + Audit)"]
    Pool["HikariCP Bounded Connection Pool"]
    PG[("PostgreSQL 16+ (fw & music schemas)")]
    Renderer["Stage C: JTE HTML Renderer (Stateless)"]

    Browser -->|"GET / POST + Opaque Cookie (erp_sid)"| Edge
    Edge -->|"TokenHash + Validated Input I"| Engine
    Engine -->|"Lease Connection"| Pool
    Pool -->|"JDBC (pgjdbc)"| PG
    Engine -->|"Immutable Output O / DomainError"| Renderer
    Renderer -->|"200 HTML or 303 Redirect"| Browser
```

### Three-Stage Request Lifecycle (Maximizing User Concurrency)

Virtual threads make blocking cheap, so the bottleneck in a high-concurrency ERP is **PostgreSQL connection & row-lock contention**, not thread count. To support thousands of concurrent users on a small JDBC pool (e.g., 20–32 connections), every request flows through three stages with four coordinated protection mechanisms:

```mermaid
sequenceDiagram
    participant B as Browser (HTML/CSS)
    participant VT as Stage A: Virtual Thread Edge
    participant WE as Stage B: WorkflowEngine
    participant DB as PostgreSQL (HikariCP)
    participant JTE as Stage C: HTML Renderer

    B->>VT: POST /music/orders (Opaque Cookie erp_sid + Form Data)
    Note over VT: No DB Connection Held - Parse & validate Form -> Input I, hash cookie (SHA-256), acquire Per-User Semaphore (max 2 writes)
    VT->>WE: execute(envelope, PlaceOrderWorkflow, input)
    Note over WE,DB: Single Bounded DB Lease & Single ACID Transaction
    WE->>DB: Acquire Connection, BEGIN TX, SET LOCAL lock_timeout & statement_timeout
    WE->>DB: Verify fw.sessions JOIN fw.users (token_hash, active, CSRF, role) -> build WorkflowContext
    WE->>DB: Check fw.idempotency_keys
    WE->>DB: Lock rows in ascending ID order (SELECT ... ORDER BY id FOR UPDATE) & deduct stock
    WE->>DB: Insert music.orders, music.order_lines & fw.workflow_audit_log
    WE->>DB: COMMIT & Release Connection (and release Stage A Semaphore)
    WE-->>VT: WorkflowResult.Success(OrderConfirmation)
    Note over VT,JTE: No DB Connection Held - Render HTML or issue 303 Redirect
    VT->>JTE: Format redirect / flash cookie
    VT-->>B: 303 See Other -> GET /music/orders/{id}/invoice
```

- **Stage A — Edge Validation & Per-User Concurrency Gate (Zero DB lease):** Parse form fields into an immutable Java `record` (invalid forms fail immediately with `422`), compute `SHA-256(erp_sid)` in RAM, and acquire a per-user/per-IP `Semaphore` permit (e.g., max `2` concurrent writes / `8` concurrent reads) so a single user or stolen cookie can never drain HikariCP. Any CPU-heavy crypto (such as Argon2id during login/registration) also runs here *outside* the database transaction.
- **Stage B — Single-Transaction Session Check, Timeouts & Workflow Execution (Short DB lease):** Acquire one JDBC `Connection` from `HikariCP`, apply strict `lock_timeout` / `statement_timeout`, verify `fw.sessions JOIN fw.users` by `token_hash` (`0 ms` revocation window), construct the immutable `WorkflowContext`, run the stateless `Workflow<I, O>` (using optimistic `version` checks or deterministic ascending row-lock order) + idempotency + `JSONB` audit log atomically, `COMMIT`/`ROLLBACK`, and immediately return the connection.
- **Stage C — Stateless View Rendering (Zero DB lease):** Transform the immutable output `record` into UTF-8 HTML using precompiled templates and stream it to the client.

---

## 3. Phase 1 Technology Stack

| Layer | Choice | Rationale |
| :--- | :--- | :--- |
| **Language & Runtime** | **Java 21 LTS** | Native Virtual Threads (Project Loom), `record`s for immutable context/DTOs, `sealed` interfaces for workflow outcomes. |
| **Build Tool** | **Apache Maven** | Replaces legacy NetBeans Ant (`Build.xml` / `nbproject`); standard `src/main/{java,resources}` and `src/test/java`. |
| **HTTP Server** | **Javalin 6** (Jetty 12) | Lightweight (~few MB), zero reflection magic, native `Thread.ofVirtual()` Jetty executor support, simple form/cookie API. |
| **HTML Templates** | **JTE (Java Template Engine)** | Compiles `.jte` templates directly to Java bytecode; fast, type-safe, automatic contextual HTML escaping (XSS protection), zero JS required. |
| **Styling** | **Plain CSS3** | Modern CSS Grid/Flexbox, custom properties, responsive tables/forms, and `@media print` stylesheets for clean printable invoices. |
| **Database** | **PostgreSQL 16+** | Strict ACID transactions, `NUMERIC` exact currency math, row-level locking, `CITEXT`, and `JSONB` (for audit snapshots & Phase 2 extensibility). |
| **DB Access & Pool** | **Plain JDBC (`pgjdbc` 42.7+) + HikariCP** | Explicit SQL transparency; `pgjdbc` 42.7+ uses `ReentrantLock` instead of `synchronized`, preventing virtual-thread carrier pinning. |
| **Schema Migrations** | **Flyway** | Versioned, repeatable SQL migrations (`V1__fw_core.sql`, `V2__music_pilot.sql`) applied automatically on startup and in tests. |
| **Security** | **Argon2id (`bcprov-jdk18on`) + Opaque `SHA-256` Sessions** | Pure-Java memory-hard password hashing (replacing `String.hashCode()`), 256-bit random session cookies hashed into `fw.sessions`, and session-bound CSRF secrets. |
| **Testing Suite** | **JUnit 5, Testcontainers, Jsoup, ArchUnit** | Real PostgreSQL container tests, DOM assertions over rendered HTML, virtual-thread load testing, and compile-time statelessness enforcement. |

---

## 4. Core Workflow Engine Design

### 4.1 Immutable Context & Identity (`WorkflowContext`)

No workflow ever accesses `HttpServletRequest`, `HttpSession`, `ThreadLocal`, or mutable singletons. All context is passed explicitly as immutable `record`s:

```java
package erp.fw.core;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public enum Role {
    CUSTOMER,
    EMPLOYEE,
    ADMIN
}

public record CallerIdentity(
        UUID userId,
        String username,
        Set<Role> roles
) {
    public CallerIdentity {
        roles = Set.copyOf(roles);
    }

    public boolean hasRole(Role role) {
        return roles.contains(role);
    }
}

public record WorkflowContext(
        UUID correlationId,
        Instant requestedAt,
        Locale locale,
        Optional<CallerIdentity> caller,
        Optional<UUID> idempotencyKey
) {}
```

### 4.2 Workflow Contract & Metadata

Every workflow is a stateless singleton component implementing `Workflow<I, O>`:

```java
package erp.fw.core;

import java.sql.Connection;
import java.util.Set;

public enum TxMode {
    READ_ONLY,          // SET TRANSACTION READ ONLY (can route to replicas later)
    READ_WRITE,         // READ COMMITTED default; explicit SELECT ... FOR UPDATE where needed
    SERIALIZABLE_WRITE  // SERIALIZABLE isolation with automatic 40001 retry
}

public record WorkflowSpec(
        String id,                  // e.g. "music.order.place"
        TxMode txMode,
        boolean requiresAuth,
        Set<Role> allowedRoles,     // empty = any authenticated user
        boolean idempotentMutation, // enforces fw.idempotency_keys check
        int maxRetries              // retries on Postgres 40001 (serialization) / 40P01 (deadlock)
) {}

public interface Workflow<I, O> {
    WorkflowSpec spec();
    O execute(WorkflowContext ctx, TxContext tx, I input) throws DomainException;
}
```

`TxContext` wraps the leased JDBC `Connection` alongside a small helper for parameterized queries and structured audit emission:

```java
public final class TxContext {
    private final Connection connection;
    private final AuditRecorder auditRecorder;

    public Connection conn() { return connection; }

    public void recordAudit(String entityType, String entityId, String action,
                            Object beforeState, Object afterState) {
        auditRecorder.stage(entityType, entityId, action, beforeState, afterState);
    }
}
```

### 4.3 Sealed Outcome & Error Handling (Clean Rollbacks)

Instead of throwing raw exceptions to the browser or swallowing `IOException`s, outcomes are modeled with a sealed hierarchy:

```java
public sealed interface WorkflowResult<O> {
    record Success<O>(O value, boolean replayedFromIdempotency) implements WorkflowResult<O> {}
    record Failure<O>(DomainError error) implements WorkflowResult<O> {}
}

public sealed interface DomainError {
    record ValidationFailed(java.util.Map<String, String> fieldErrors) implements DomainError {}
    record Unauthorized(String messageKey) implements DomainError {}
    record Forbidden(String messageKey) implements DomainError {}
    record NotFound(String entity, String id) implements DomainError {}
    record Conflict(String messageKey) implements DomainError {}    // e.g., insufficient stock, stale version, lock timeout
    record RateLimited(String messageKey) implements DomainError {} // 429 when Stage A per-user concurrency gate rejects a burst
}
```

### 4.4 `WorkflowEngine` Execution Rules & Four-Layer Resource Protection

Every request passes through four complementary mechanisms that keep workflow threads 100% stateless while protecting session security, connection pool capacity, and row-lock availability:

1. **Layer 1 — Per-User Concurrency Gate Before HikariCP (Stage A):**
   - Before touching `HikariCP`, a lightweight keyed `Semaphore` registry (keyed by `SHA-256(erp_sid)` for authenticated calls or client IP for public login/register calls) enforces **max `2` concurrent `READ_WRITE` workflows** and **max `8` concurrent `READ_ONLY` workflows** per user (`tryAcquire` with short timeout; excess bursts immediately return `DomainError.RateLimited` / HTTP `429`).
   - Guarantees one noisy user, script, or stolen token can never drain the 20–32 connection pool or monopolize hot locks.
2. **Layer 2 — Single-Transaction Opaque Session Lookup (`fw.sessions`, Stage B):**
   - Acquires a `Connection` from `HikariCP`, sets `autoCommit = false`, `readOnly = (txMode == READ_ONLY)`, and isolation level.
   - Runs a `< 0.1 ms` primary-key query against `fw.sessions JOIN fw.users` using `token_hash` (no stale local auth cache → **`0 ms` revocation window**): verifies `revoked_at IS NULL`, `expires_at > NOW()`, `is_active = TRUE`, constant-time CSRF match (on `POST`), and `spec.allowedRoles()`.
   - Builds the verified immutable `WorkflowContext` and hands `(ctx, tx, input)` to the stateless `Workflow<I, O>`.
3. **Layer 3 — Strict PostgreSQL Lock & Statement Timeouts (Stage B):**
   - At transaction start, sets `SET LOCAL lock_timeout = '500ms'` and `SET LOCAL statement_timeout = '3000ms'`.
   - If a hot row is contended beyond `500 ms` (SQLState `55P03`) or a query stalls, PostgreSQL aborts cleanly, rolls back, and frees the HikariCP connection instead of hanging resources.
4. **Layer 4 — Optimistic Versioning + Deterministic Lock Ordering + Atomic Commit (Stage B):**
   - **Edit forms** never hold locks across HTTP requests; updates check `WHERE id = ? AND version = ?` and increment `version`.
   - **Multi-item mutations** (such as `music.order.place`) lock rows in strictly ascending ID order (`SELECT ... FROM music.tracks WHERE id = ANY(?) ORDER BY id ASC FOR UPDATE`) so overlapping carts **never deadlock**.
   - **Idempotency & Audit:** Enforces `fw.idempotency_keys` on idempotent `POST` mutations, invokes `workflow.execute(ctx, tx, input)`, flushes staged `JSONB` audit entries into `fw.workflow_audit_log` in the **same** transaction, and calls `conn.commit()`.
   - **Rollback & Transient Retry:** Rolls back on `DomainException`; automatically retries up to `spec.maxRetries()` with brief virtual-thread backoff on SQLState `40001` (serialization failure) or `40P01` (deadlock); always releases the HikariCP connection and Stage A `Semaphore` permit in `finally`.

### 4.5 High-Concurrency & Virtual Thread Safeguards

- **No Carrier Thread Pinning:** Avoid `synchronized` around any I/O; use `ReentrantLock` or immutable structures, and use `pgjdbc >= 42.7`. Tests run with `-Djdk.tracePinnedThreads=full` and JFR `jdk.VirtualThreadPinned` assertions.
- **CPU Limiter for Password Hashing:** Argon2id/BCrypt is intentionally CPU/memory-intensive. Running 500 simultaneous logins directly on virtual threads would saturate CPU carrier threads, so password hashing/verification is gated through a small `Semaphore` (sized to `Runtime.getRuntime().availableProcessors()`) *outside* any database transaction.
- **Pool Sizing Discipline:** Virtual threads scale to `10,000+`, while `HikariCP` `maximumPoolSize` stays small (e.g., `20–32` connections) so PostgreSQL avoids lock/context-switch thrashing. Waiting virtual threads park cheaply in HikariCP's queue.

---

## 5. Stateless Plain HTML5 + CSS3 Frontend Architecture

### 5.1 Opaque Session Authentication & CSRF Protection

- **Opaque Session Cookie (`erp_sid`):**
  - Holds only a 256-bit cryptographically random token (`SecureRandom`, Base64URL-encoded) with zero embedded user claims.
  - Flags: `HttpOnly; SameSite=Lax; Path=/` (plus `Secure` under TLS).
  - PostgreSQL `fw.sessions` stores only `SHA-256(token)` (`BYTEA`), `user_id`, `csrf_secret`, `expires_at`, and `revoked_at`—even a full database dump cannot be used to hijack active sessions.
  - Verified inside Stage B's single transaction (`0 ms` revocation lag when a user logs out, is demoted, or is deactivated) to construct the immutable `WorkflowContext` before the stateless workflow executes.
- **Session-Bound CSRF Token:**
  - Each session generates a random `csrf_secret` stored in `fw.sessions` and embedded as `<input type="hidden" name="_csrf" value="...">` in every HTML `<form method="POST">`, verified in constant time during Stage B's session lookup.

### 5.2 Interaction Patterns Without JavaScript

| UX Need | Plain HTML + CSS Pattern |
| :--- | :--- |
| **Mutations (Add/Edit/Order)** | `<form method="POST">` → `WorkflowEngine` → **Post/Redirect/Get (`303 See Other`)** + short-lived signed `erp_flash` cookie to render a localized success banner on the next `GET`. |
| **Validation Errors** | Re-render the HTML form (`422 Unprocessable Entity`) with submitted values pre-filled and `<span class="field-error">` messages under invalid inputs. |
| **Double-Submit Protection** | Server embeds a fresh UUID `<input type="hidden" name="_idempotencyKey" value="...">` on every rendered mutation form, enforced by `fw.idempotency_keys`. |
| **Filtering, Search & Sorting** | `<form method="GET" action="/music/catalog">` with text inputs, `<datalist>` autocomplete options (native HTML5 replacement for Swing's editable `JComboBox`!), checkboxes for CD/Vinyl/MP3, min/max price `<input type="number" step="0.01">`, and pagination links. Every filter state is a stateless, shareable URL. |
| **Role-Based Views** | JTE templates receive `WorkflowContext`; Employee views render purchase prices, shelf codes, edit forms, and audit log tabs, while Customer views omit restricted columns entirely from the generated HTML. |
| **Invoices** | Dedicated `/music/orders/{id}/invoice` HTML page with a clean `@media print` CSS stylesheet (Print / Save as PDF in any browser) plus an optional `.txt` download endpoint for backwards compatibility. |
| **Runtime Language Switch** | `<form method="POST" action="/settings/locale">` updates `fw.users.locale` (`de`, `en`, `fr`, `sv`), immediately reflected on the next request's session lookup. |

---

## 6. Phase 1 PostgreSQL Schema Design

Schemas are explicitly split into **`fw`** (reusable ERP framework core) and **`music`** (Phase 1 pilot domain), keeping the seam clean for Phase 2.

### 6.1 Framework Schema (`fw`)

```sql
CREATE EXTENSION IF NOT EXISTS citext;

CREATE SCHEMA IF NOT EXISTS fw;

CREATE TABLE fw.users (
    id              UUID PRIMARY KEY,
    username        CITEXT NOT NULL UNIQUE,
    password_hash   TEXT NOT NULL,
    role            TEXT NOT NULL CHECK (role IN ('CUSTOMER', 'EMPLOYEE', 'ADMIN')),
    locale          TEXT NOT NULL DEFAULT 'de' CHECK (locale IN ('de', 'en', 'fr', 'sv')),
    is_active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE fw.sessions (
    token_hash      BYTEA PRIMARY KEY CHECK (octet_length(token_hash) = 32),
    user_id         UUID NOT NULL REFERENCES fw.users(id) ON DELETE CASCADE,
    csrf_secret     TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at      TIMESTAMPTZ NOT NULL,
    revoked_at      TIMESTAMPTZ
);

CREATE INDEX idx_sessions_user_id ON fw.sessions (user_id);

CREATE TABLE fw.idempotency_keys (
    user_id         UUID NOT NULL REFERENCES fw.users(id) ON DELETE CASCADE,
    idempotency_key UUID NOT NULL,
    workflow_id     TEXT NOT NULL,
    result_ref      TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, idempotency_key)
);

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
```

### 6.2 Pilot Testbed Schema (`music`) — Fixing Legacy Data Bugs

Replaces `Songs.csv`, `Changelogs.csv`, and `Profil`'s parallel `ArrayList`s with normalized relational constraints and exact `NUMERIC(10,2)` currency types:

```sql
CREATE SCHEMA IF NOT EXISTS music;

CREATE TABLE music.tracks (
    id                  BIGSERIAL PRIMARY KEY,
    mbid                TEXT UNIQUE,
    artist              TEXT NOT NULL,
    album               TEXT NOT NULL,
    song_title          TEXT NOT NULL,
    genre               TEXT NOT NULL DEFAULT '',
    shelf_cd            TEXT NOT NULL DEFAULT '',
    shelf_vinyl         TEXT NOT NULL DEFAULT '',
    cd_list_price       NUMERIC(10, 2) NOT NULL CHECK (cd_list_price >= 0),
    vinyl_list_price    NUMERIC(10, 2) NOT NULL CHECK (vinyl_list_price >= 0),
    mp3_list_price      NUMERIC(10, 2) NOT NULL CHECK (mp3_list_price >= 0),
    cd_cost_price       NUMERIC(10, 2) NOT NULL CHECK (cd_cost_price >= 0),
    vinyl_cost_price    NUMERIC(10, 2) NOT NULL CHECK (vinyl_cost_price >= 0),
    mp3_cost_price      NUMERIC(10, 2) NOT NULL CHECK (mp3_cost_price >= 0),
    cd_stock            INTEGER NOT NULL DEFAULT 0 CHECK (cd_stock >= 0),
    vinyl_stock         INTEGER NOT NULL DEFAULT 0 CHECK (vinyl_stock >= 0),
    mp3_available       BOOLEAN NOT NULL DEFAULT FALSE,
    version             INTEGER NOT NULL DEFAULT 1,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_tracks_title ON music.tracks (song_title);
CREATE INDEX idx_tracks_artist ON music.tracks (artist);
CREATE INDEX idx_tracks_genre ON music.tracks (genre);

CREATE TABLE music.cart_items (
    user_id             UUID NOT NULL REFERENCES fw.users(id) ON DELETE CASCADE,
    track_id            BIGINT NOT NULL REFERENCES music.tracks(id) ON DELETE CASCADE,
    cd_qty              INTEGER NOT NULL DEFAULT 0 CHECK (cd_qty >= 0),
    vinyl_qty           INTEGER NOT NULL DEFAULT 0 CHECK (vinyl_qty >= 0),
    buy_mp3             BOOLEAN NOT NULL DEFAULT FALSE,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, track_id),
    CHECK (cd_qty > 0 OR vinyl_qty > 0 OR buy_mp3 = TRUE)
);

CREATE TABLE music.orders (
    id                  UUID PRIMARY KEY,
    user_id             UUID NOT NULL REFERENCES fw.users(id),
    customer_name       TEXT NOT NULL,
    billing_address     TEXT NOT NULL,
    total_amount        NUMERIC(12, 2) NOT NULL CHECK (total_amount >= 0),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE music.order_lines (
    id                  BIGSERIAL PRIMARY KEY,
    order_id            UUID NOT NULL REFERENCES music.orders(id) ON DELETE CASCADE,
    track_id            BIGINT NOT NULL REFERENCES music.tracks(id),
    song_title_snapshot TEXT NOT NULL,
    artist_snapshot     TEXT NOT NULL,
    format              TEXT NOT NULL CHECK (format IN ('CD', 'VINYL', 'MP3')),
    quantity            INTEGER NOT NULL CHECK (quantity > 0),
    unit_list_price     NUMERIC(10, 2) NOT NULL CHECK (unit_list_price >= 0),
    line_total          NUMERIC(12, 2) NOT NULL CHECK (line_total >= 0)
);
```

---

## 7. Phase 1 Workflow Catalog (Legacy Swing → Transactional Workflows)

| Workflow ID | TxMode | Roles | Replaces Legacy Class | Transactional Behavior |
| :--- | :--- | :--- | :--- | :--- |
| `fw.auth.register` | `READ_WRITE` | Public | `NewUserListener` | Inserts `fw.users` (`CUSTOMER`) with unique `CITEXT` username check + Argon2id hash (computed pre-TX). |
| `fw.auth.login` | `READ_WRITE` | Public | `LoginListener` | Verifies Argon2id hash outside DB lease; generates 256-bit token, stores `SHA-256(token)` + `csrf_secret` in `fw.sessions`, and sets `erp_sid` cookie. |
| `fw.auth.logout` | `READ_WRITE` | Any Auth | `AbmeldeListener` | Sets `revoked_at = NOW()` in `fw.sessions` for `token_hash` (`0 ms` revocation) and clears `erp_sid` cookie. |
| `fw.user.createEmployee` | `READ_WRITE` | `EMPLOYEE`, `ADMIN` | `NewMitarbeiterListener` | Creates employee user + writes `fw.workflow_audit_log`. |
| `fw.user.changeLocale` | `READ_WRITE` | Any Auth | `ChangeLanguageListener` | Updates `fw.users.locale` (`de`, `en`, `fr`, `sv`). |
| `music.catalog.search` | `READ_ONLY` | Any Auth | `FilterListener`, `MusikMap` | Parameterized SQL filter (title, artist, album, genre, format flags, min/max retail price) ordered deterministically by `(song_title, id)` so duplicate titles are never dropped. |
| `music.track.create` | `READ_WRITE` | `EMPLOYEE`, `ADMIN` | `HinzufuegenListener` | Inserts `music.tracks`, validates `0+` stock and prices, logs `CREATE` audit snapshot. |
| `music.track.update` | `READ_WRITE` | `EMPLOYEE`, `ADMIN` | `BearbeitenListener` | Optimistic version check (`WHERE id = ? AND version = ?`), updates row, logs single `UPDATE` audit with JSONB before/after states. |
| `music.track.delete` | `READ_WRITE` | `EMPLOYEE`, `ADMIN` | `BearbeitenListener` | Deletes track (or rejects on existing order references), logs `DELETE` audit snapshot. |
| `music.catalog.importCsv` | `READ_WRITE` | `EMPLOYEE`, `ADMIN` | `FileOpenAction`, `MusikCsvListDAO` | Parses uploaded UTF-8 `Songs.csv` and upserts rows atomically (bad CSV rolls back entire batch). |
| `music.cart.upsertItem` | `READ_WRITE` | `CUSTOMER` | `AddToShoppingCartListener` | Validates requested quantities against current `music.tracks` availability and upserts `music.cart_items`. |
| `music.cart.removeItem` | `READ_WRITE` | `CUSTOMER` | `ShoppingCartListner` | Deletes line from `music.cart_items`. |
| `music.order.place` | `READ_WRITE` (Idempotent) | `CUSTOMER` | `ShoppingCartListner`, `TextWriting` | Locks cart tracks in `track_id` order (`SELECT ... FOR UPDATE`), verifies stock, deducts `cd_stock` / `vinyl_stock`, creates `music.orders` + `music.order_lines` using **list prices** (`mp3_list_price`, fixing the legacy cost-price bug), clears cart, and logs `ORDER` audit—all in one transaction. |
| `music.order.getInvoice` | `READ_ONLY` | `CUSTOMER` (owner), `EMPLOYEE` | `TextWriting` | Loads order + lines for printable HTML/CSS invoice or `.txt` export. |
| `fw.audit.list` | `READ_ONLY` | `EMPLOYEE`, `ADMIN` | `ChangeLogTableModel` | Paginated query over `fw.workflow_audit_log` with JSONB diff view. |

---

## 8. Comprehensive Automated Testing Suite

Because the Music Shop acts as the testing suite for the ERP framework, Phase 1 includes a four-tier automated test harness run via `mvn verify`:

### 8.1 Tier 1 — Architecture & Statelessness Guardrails (ArchUnit)
- **Stateless Workflows Rule:** Fails the build if any class implementing `Workflow` declares non-`final` fields or holds mutable collections.
- **Layer Isolation Rule:** `erp.fw.core` and workflow classes must not import `io.javalin.*`, `jakarta.servlet.*`, or HTML template classes.
- **Module Seam Rule:** `erp.fw.*` must have zero dependencies on `erp.pilot.music.*` (ensuring the framework core is 100% domain-agnostic for Phase 2).

### 8.2 Tier 2 — Unit & Domain Contract Tests (JUnit 5)
- Input parser & validator tests (decimal prices, `0` stock edge cases, empty/invalid fields).
- Opaque token `SHA-256` hashing, constant-time CSRF secret verification, and Stage A per-user `Semaphore` concurrency gate tests (`429 RateLimited` on bursts above limit).
- Exact `BigDecimal` invoice calculation tests (CD + Vinyl + MP3 list prices).

### 8.3 Tier 3 — Transactional & Fault-Injection Integration Tests (Testcontainers PostgreSQL)
- **Atomicity / Rollback Proof:** Inject a fault mid-way through `music.order.place` and `music.catalog.importCsv`; assert that `music.tracks` stock, `music.orders`, `fw.idempotency_keys`, and `fw.workflow_audit_log` have **zero** partial writes committed.
- **Instant Session Revocation & User Ban (`0 ms` Lag):** Revoke a session in `fw.sessions` or set `fw.users.is_active = FALSE` and assert the very next workflow fails with `Unauthorized` before executing any domain SQL.
- **Lock Timeout, Optimistic Versioning & Deadlock-Free Ordering:** Verify `SET LOCAL lock_timeout = '500ms'` aborts cleanly when a row is artificially held; verify `version` conflicts return `Conflict`; verify ascending `ORDER BY id FOR UPDATE` across overlapping multi-item carts produces zero deadlocks.
- **Idempotency Replay:** Submitting `music.order.place` twice with the same `_idempotencyKey` deducts stock and creates an order **exactly once**.
- **Legacy CSV Migration Test:** Imports the repository's existing 107-row `Songs.csv` into PostgreSQL and verifies row counts, prices, stock, and UTF-8 handling.

### 8.4 Tier 4 — Full HTTP/HTML E2E & Virtual-Thread Load Suite
- **HTML & CSS Contract Tests (`HttpClient` + `Jsoup`):**
  - Verifies full customer journey (register → login cookie → filter catalog → add to cart → checkout → `303` redirect → render printable HTML invoice).
  - Asserts role security at the DOM level: customer catalog HTML never contains `cd_cost_price`, `vinyl_cost_price`, `mp3_cost_price`, or shelf locations.
  - Verifies all 4 locales (`de`, `en`, `fr`, `sv`) render with zero missing i18n keys.
- **Virtual-Thread Concurrency & Oversell Stress Suite:**
  - Spawns **1,000+ concurrent virtual threads** against the embedded server + PostgreSQL Testcontainer:
    1. *Flash-Sale Contention Test:* 500 concurrent customers attempt to buy 1 unit of a track with `cd_stock = 25`. Asserts **exactly 25 orders succeed**, **475 receive a clean `Conflict` response**, `cd_stock == 0`, and zero SQL unhandled exceptions occur.
    2. *Mixed ERP Workload Benchmark:* Concurrent catalog searches (`READ_ONLY`), employee price updates, and checkouts over a bounded 20-connection HikariCP pool, asserting p95 latency targets and **zero virtual-thread carrier pinning events** via JFR (`jdk.VirtualThreadPinned`).

---

## 9. Forward-Compatibility Seam for Phase 2

Phase 1 deliberately lays the groundwork so Phase 2 (*light, conformant default ERP model* + *user-expandable data model & internal workflows*) slots in without rewriting the server, thread model, or transaction engine:

1. **Domain-Agnostic Engine:** `WorkflowEngine`, `WorkflowContext`, `TxContext`, `fw.users`, `fw.sessions`, `fw.idempotency_keys`, and `fw.workflow_audit_log` (already storing `JSONB` snapshots) have zero coupling to `music.*`.
2. **Path to Light Conformant ERP Model (Phase 2a):** A new `erp_core` schema (`parties`, `items`, `inventory_movements`, `sales_orders`, `invoices`) will be introduced as standard `Workflow<I, O>` modules alongside or replacing `music.*`.
3. **Path to User-Expandable Schema & Workflows (Phase 2b):**
   - Custom user-defined attributes can attach to core ERP tables via a metadata registry (`fw.entity_definitions`, `fw.field_definitions`) backed by validated PostgreSQL `JSONB` columns (with GIN/expression indexes) or DDL-managed extension tables.
   - Because JTE views and form parsers sit at the stateless edge (Stages A & C), dynamic form inputs can be validated against `fw.field_definitions` into an immutable `Map<String, TypedValue>` inside the input `record` before entering the exact same transactional `WorkflowEngine`.

---

## 10. Proposed Project Layout & Implementation Milestones

### Proposed Directory Structure

```text
erp-framework/
├── pom.xml
├── docs/
│   └── PHASE1_DESIGN.md
└── src/
    ├── main/
    │   ├── java/erp/
    │   │   ├── ErpServerApp.java
    │   │   ├── fw/                  # Reusable Stateless Workflow Framework
    │   │   │   ├── auth/            # Opaque fw.sessions tokens, CSRF, per-user concurrency gate, Argon2id
    │   │   │   ├── core/            # Workflow, WorkflowContext, WorkflowEngine, TxContext
    │   │   │   ├── audit/           # AuditRecorder & fw.workflow_audit_log queries
    │   │   │   └── web/             # Javalin virtual-thread adapter, flash cookies, i18n
    │   │   └── pilot/music/         # Phase 1 Pilot Testbed (Music Distribution ERP)
    │   │       ├── model/           # Immutable records (Track, CartItem, Order, Invoice)
    │   │       ├── workflows/       # Transactional Workflow<I, O> implementations
    │   │       └── web/             # Form parsers & route bindings
    │   └── resources/
    │       ├── db/migration/        # Flyway V1__fw_core.sql, V2__music_pilot.sql
    │       ├── i18n/                # UTF-8 messages_{de,en,fr,sv}.properties
    │       ├── templates/           # JTE HTML5 templates (layout, catalog, cart, invoice, audit)
    │       └── static/css/          # app.css, print-invoice.css
    └── test/
        └── java/erp/
            ├── arch/                # ArchUnit statelessness & boundary tests
            ├── fw/                  # Engine rollback, retry, idempotency, auth tests
            ├── pilot/music/         # Music workflow & CSV migration tests (Testcontainers)
            └── load/                # Virtual-thread concurrency, oversell & JFR pinning suite
```

### Phase 1 Implementation Milestones

1. **M1 — Foundation & Database:** Set up Maven Java 21 build, HikariCP, Flyway migrations (`V1__fw_core.sql`, `V2__music_pilot.sql`), and Testcontainers PostgreSQL harness.
2. **M2 — Stateless Workflow Engine:** Implement `WorkflowContext`, `Workflow<I, O>`, `WorkflowEngine` (transactions, `lock_timeout`/`statement_timeout`, `40001`/`40P01` retry, idempotency, atomic `JSONB` audit logging), plus ArchUnit statelessness tests.
3. **M3 — Auth, Concurrency Gate & Plain HTML/CSS Shell:** Implement Argon2id hashing, opaque `fw.sessions` (`SHA-256`) tokens, session-bound CSRF, Stage A per-user `Semaphore` limiter, UTF-8 i18n bundles (`de`/`en`/`fr`/`sv`), base CSS stylesheet, and login/registration pages.
4. **M4 — Music Shop Pilot Workflows & Views:** Implement catalog search/filter, employee CRUD + CSV import, customer cart, row-locked checkout, printable HTML/CSS invoice, and audit log viewer.
5. **M5 — Full Testing & Concurrency Suite:** Complete Jsoup HTML E2E tests, fault-injection rollback tests, and the 1,000-virtual-thread oversell & JFR pinning load suite.
