-- =============================================================================
-- V2: Phase 1 Pilot Testbed Schema (Music Distribution ERP - music)
-- =============================================================================

CREATE SCHEMA IF NOT EXISTS music;

-- 1. Music catalog tracks with exact NUMERIC currency types and optimistic version counter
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
    version             INTEGER NOT NULL DEFAULT 1 CHECK (version >= 1),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_tracks_title ON music.tracks (song_title);
CREATE INDEX idx_tracks_artist ON music.tracks (artist);
CREATE INDEX idx_tracks_album ON music.tracks (album);
CREATE INDEX idx_tracks_genre ON music.tracks (genre);

-- 2. Normalized shopping cart items (replaces legacy parallel ArrayLists in Profil)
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

-- 3. Completed customer orders
CREATE TABLE music.orders (
    id                  UUID PRIMARY KEY,
    user_id             UUID NOT NULL REFERENCES fw.users(id),
    customer_name       TEXT NOT NULL,
    billing_address     TEXT NOT NULL,
    total_amount        NUMERIC(12, 2) NOT NULL CHECK (total_amount >= 0),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_orders_user_created ON music.orders (user_id, created_at DESC);

-- 4. Immutable order line snapshots using retail list prices at checkout time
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

CREATE INDEX idx_order_lines_order_id ON music.order_lines (order_id);
