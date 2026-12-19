-- WZH 2 APK Store -- D1 tables. Cloudflare > Storage & databases > D1 > wzh-store > Console: paste ALL of this, Execute.

CREATE TABLE IF NOT EXISTS store_apps (
  id            TEXT PRIMARY KEY,
  owner         TEXT NOT NULL,
  name          TEXT NOT NULL,
  about         TEXT NOT NULL DEFAULT '',
  cat           TEXT NOT NULL DEFAULT 'Other',
  pkg           TEXT NOT NULL DEFAULT '',
  version       TEXT NOT NULL DEFAULT '',
  version_code  INTEGER NOT NULL DEFAULT 0,
  size_bytes    INTEGER NOT NULL DEFAULT 0,
  apk_path      TEXT NOT NULL,
  logo_path     TEXT NOT NULL DEFAULT '',
  shots         TEXT NOT NULL DEFAULT '[]',
  status        TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','approved','rejected')),
  downloads     INTEGER NOT NULL DEFAULT 0,
  rating_avg    REAL NOT NULL DEFAULT 0,
  rating_count  INTEGER NOT NULL DEFAULT 0,
  created_at    TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  updated_at    TEXT
);
CREATE INDEX IF NOT EXISTS store_apps_status_idx ON store_apps (status, created_at);
CREATE INDEX IF NOT EXISTS store_apps_owner_idx ON store_apps (owner);

CREATE TABLE IF NOT EXISTS store_reviews (
  id          TEXT PRIMARY KEY,
  app_id      TEXT NOT NULL REFERENCES store_apps(id) ON DELETE CASCADE,
  owner       TEXT NOT NULL,
  name        TEXT NOT NULL DEFAULT 'WZH user',
  stars       INTEGER NOT NULL CHECK (stars BETWEEN 1 AND 5),
  body        TEXT NOT NULL DEFAULT '',
  created_at  TEXT NOT NULL DEFAULT (strftime('%Y-%m-%dT%H:%M:%fZ','now')),
  reply       TEXT,
  reply_at    TEXT,
  UNIQUE (app_id, owner)
);
CREATE INDEX IF NOT EXISTS store_reviews_app_idx ON store_reviews (app_id, created_at);

CREATE TABLE IF NOT EXISTS store_profiles (
  owner       TEXT PRIMARY KEY,
  avatar_ts   INTEGER,
  avatar_b64  TEXT,
  updated_at  TEXT
);

-- Only for moving old apps over from Supabase (old Supabase user id -> Google email). Safe to leave empty.
CREATE TABLE IF NOT EXISTS legacy_owners (
  old_id TEXT PRIMARY KEY,
  email  TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS legacy_owners_email_idx ON legacy_owners (email);

CREATE TABLE IF NOT EXISTS signing_keys (
  uid        TEXT PRIMARY KEY,
  key_b64    TEXT NOT NULL,
  cert_b64   TEXT NOT NULL,
  updated_at TEXT
);
