-- finished analyzer SARIF per (change set, analyzer config) (specs/S5.23).
CREATE TABLE diagnostics_cache (cache_key TEXT PRIMARY KEY, sarif TEXT NOT NULL, created_at BIGINT NOT NULL);
