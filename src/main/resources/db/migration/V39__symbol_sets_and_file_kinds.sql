-- specs/S5.35b: snapshot symbol membership stored once per file content (like edge_sets), manifest kinds.
CREATE TABLE symbol_sets (
    set_hash     TEXT NOT NULL,
    symbol_id    TEXT NOT NULL,
    version_hash TEXT NOT NULL,
    PRIMARY KEY (set_hash, symbol_id),
    FOREIGN KEY (symbol_id, version_hash) REFERENCES symbol_versions (symbol_id, version_hash)
);
CREATE INDEX symbol_sets_version_idx ON symbol_sets (symbol_id, version_hash);

ALTER TABLE files ADD COLUMN symbol_set TEXT;
ALTER TABLE files ADD COLUMN kind TEXT NOT NULL DEFAULT 'source';
ALTER TABLE files DROP CONSTRAINT IF EXISTS files_parse_status_check;
ALTER TABLE files ADD CONSTRAINT files_parse_status_check CHECK (parse_status IN ('parsed', 'parse_error', 'skipped'));
UPDATE files SET kind = 'parse_failed' WHERE parse_status = 'parse_error';

WITH s AS (
    SELECT snapshot_id, file_path,
           md5(string_agg(symbol_id || E'\x1f' || version_hash, E'\x1e' ORDER BY symbol_id COLLATE "C")) AS sh
    FROM snapshot_symbols GROUP BY snapshot_id, file_path),
ins AS (
    INSERT INTO symbol_sets (set_hash, symbol_id, version_hash)
    SELECT s.sh, m.symbol_id, m.version_hash FROM snapshot_symbols m
    JOIN s ON s.snapshot_id = m.snapshot_id AND s.file_path = m.file_path
    ON CONFLICT (set_hash, symbol_id) DO NOTHING)
UPDATE files f SET symbol_set = s.sh FROM s WHERE f.snapshot_id = s.snapshot_id AND f.repo_path = s.file_path;

CREATE INDEX files_symbol_set_idx ON files (symbol_set);
DROP TABLE snapshot_symbols;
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
