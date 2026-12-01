-- Immutable symbol versions + per-snapshot membership (specs/S2.4); shadow-written, no reader yet.
CREATE TABLE symbol_versions (
    symbol_id      TEXT NOT NULL,
    version_hash   TEXT NOT NULL,
    repo           TEXT NOT NULL,
    file_path      TEXT NOT NULL,
    language       TEXT NOT NULL,
    kind           TEXT NOT NULL,
    name           TEXT NOT NULL,
    symbol_path    TEXT NOT NULL,
    signature      TEXT NOT NULL,
    doc_first_line TEXT NOT NULL,
    start_line     INT  NOT NULL,
    end_line       INT  NOT NULL,
    content_hash   TEXT NOT NULL,
    arity          INT,
    skeleton_text  TEXT NOT NULL DEFAULT '',
    token_count    INT  NOT NULL DEFAULT 0,
    PRIMARY KEY (symbol_id, version_hash)
);
CREATE INDEX symbol_versions_repo_idx ON symbol_versions (repo);

CREATE TABLE snapshot_symbols (
    snapshot_id  TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    symbol_id    TEXT NOT NULL,
    version_hash TEXT NOT NULL,
    PRIMARY KEY (snapshot_id, symbol_id),
    FOREIGN KEY (symbol_id, version_hash) REFERENCES symbol_versions (symbol_id, version_hash)
);
CREATE INDEX snapshot_symbols_version_idx ON snapshot_symbols (symbol_id, version_hash);
