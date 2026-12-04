-- specs/S5.35b (mirrors Postgres V39). Snapshots are derived data: dropped here, recaptured by the next sync.
DELETE FROM snapshots;
DROP TABLE snapshot_symbols;
DROP TABLE files;

CREATE TABLE files (
    snapshot_id  TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    repo_path    TEXT NOT NULL,
    language     TEXT NOT NULL,
    content_hash TEXT NOT NULL,
    parse_status TEXT NOT NULL CHECK (parse_status IN ('parsed', 'parse_error', 'skipped')),
    symbol_set   TEXT,
    kind         TEXT NOT NULL DEFAULT 'source',
    PRIMARY KEY (snapshot_id, repo_path)
);

CREATE TABLE symbol_sets (
    set_hash     TEXT NOT NULL,
    symbol_id    TEXT NOT NULL,
    version_hash TEXT NOT NULL,
    PRIMARY KEY (set_hash, symbol_id),
    FOREIGN KEY (symbol_id, version_hash) REFERENCES symbol_versions (symbol_id, version_hash)
);
CREATE INDEX symbol_sets_version_idx ON symbol_sets (symbol_id, version_hash);

CREATE INDEX files_symbol_set_idx ON files (symbol_set);
CREATE VIEW snapshot_symbols AS
    SELECT f.snapshot_id, x.symbol_id, x.version_hash, f.repo_path AS file_path
    FROM files f JOIN symbol_sets x ON x.set_hash = f.symbol_set;

CREATE TABLE repo_skipped_files (
    repo      TEXT NOT NULL,
    file_path TEXT NOT NULL,
    language  TEXT NOT NULL,
    kind      TEXT NOT NULL CHECK (kind IN ('generated', 'binary', 'unsupported')),
    PRIMARY KEY (repo, file_path)
);
