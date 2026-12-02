-- SQLite equivalent of the Postgres V1-V26 end state (specs/S3.2); arrays/jsonb are JSON text, timestamps epoch millis.
CREATE TABLE symbols (
    id             TEXT    PRIMARY KEY,
    repo           TEXT    NOT NULL,
    file_path      TEXT    NOT NULL,
    language       TEXT    NOT NULL,
    kind           TEXT    NOT NULL,
    name           TEXT    NOT NULL,
    symbol_path    TEXT    NOT NULL,
    signature      TEXT    NOT NULL DEFAULT '',
    doc_first_line TEXT    NOT NULL DEFAULT '',
    start_line     INTEGER NOT NULL,
    end_line       INTEGER NOT NULL,
    content_hash   TEXT    NOT NULL,
    arity          INTEGER,
    symbol_uri     TEXT    GENERATED ALWAYS AS ('repo://' || repo || '/' || file_path || '#' || symbol_path) STORED
);
CREATE INDEX idx_symbols_repo_name ON symbols (repo, name);
CREATE INDEX symbols_name_idx ON symbols (name);
CREATE INDEX symbols_repo_file_idx ON symbols (repo, file_path);
CREATE UNIQUE INDEX symbols_symbol_uri_idx ON symbols (symbol_uri);

CREATE TABLE skeletons (
    symbol_id     TEXT    PRIMARY KEY REFERENCES symbols (id) ON DELETE CASCADE,
    content_hash  TEXT    NOT NULL,
    skeleton_text TEXT    NOT NULL,
    token_count   INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE summaries (
    symbol_id    TEXT    PRIMARY KEY REFERENCES symbols (id) ON DELETE CASCADE,
    content_hash TEXT    NOT NULL,
    summary_text TEXT    NOT NULL,
    build_tokens INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE edges (
    id                INTEGER PRIMARY KEY AUTOINCREMENT,
    repo              TEXT    NOT NULL,
    src_id            TEXT    NOT NULL,
    dst_id            TEXT,
    dst_name          TEXT    NOT NULL,
    kind              TEXT    NOT NULL,
    dst_arity         INTEGER,
    dst_recv          TEXT,
    dst_param_types   TEXT,
    ambiguous         BOOLEAN NOT NULL DEFAULT 0,
    edge_type         TEXT    NOT NULL DEFAULT 'CALLS',
    resolution_status TEXT,
    impact_certainty  TEXT,
    provider          TEXT    NOT NULL DEFAULT 'dylext_ast',
    provider_version  TEXT,
    confidence        REAL
);
CREATE INDEX edges_dst_idx ON edges (dst_id);
CREATE INDEX edges_repo_dst_name_idx ON edges (repo, dst_name);
CREATE INDEX edges_repo_unclassified_idx ON edges (repo) WHERE resolution_status IS NULL;
CREATE INDEX edges_src_idx ON edges (src_id);

CREATE TABLE edge_reopen_pending (
    repo      TEXT NOT NULL,
    dst_name  TEXT NOT NULL,
    queued_at INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    PRIMARY KEY (repo, dst_name)
);

CREATE TABLE repo_state (
    repo                 TEXT    PRIMARY KEY,
    root                 TEXT    NOT NULL,
    git_cursor           TEXT,
    updated_at           INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    index_generation     INTEGER NOT NULL DEFAULT 0,
    dirty_paths          TEXT    NOT NULL DEFAULT '[]',
    worktree_fingerprint TEXT,
    graph_version        INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE ledger (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    task_id         TEXT    NOT NULL DEFAULT '',
    tool            TEXT    NOT NULL,
    tokens_served   INTEGER NOT NULL,
    baseline_tokens INTEGER NOT NULL,
    created_at      INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);

CREATE TABLE session (
    id         TEXT PRIMARY KEY,
    task       TEXT NOT NULL,
    status     TEXT NOT NULL DEFAULT 'ACTIVE',
    repos      TEXT NOT NULL DEFAULT '[]',
    decisions  TEXT NOT NULL DEFAULT '[]',
    facts      TEXT NOT NULL DEFAULT '[]',
    updated_at INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);
CREATE INDEX session_status_idx ON session (status);
CREATE INDEX session_updated_idx ON session (updated_at);

CREATE TABLE symbol_signal (
    repo      TEXT NOT NULL,
    symbol_id TEXT NOT NULL,
    coverage  REAL NOT NULL DEFAULT 0,
    call_freq REAL NOT NULL DEFAULT 0,
    weight    REAL NOT NULL DEFAULT 0,
    PRIMARY KEY (repo, symbol_id)
);

CREATE TABLE analysis_results (
    analysis_id   TEXT    PRIMARY KEY,
    seq           INTEGER NOT NULL DEFAULT 0,
    repo_id       TEXT    NOT NULL,
    repo_revision TEXT    NOT NULL,
    workflow      TEXT    NOT NULL,
    token_budget  INTEGER NOT NULL,
    tokens_used   INTEGER NOT NULL,
    omitted       TEXT    NOT NULL DEFAULT '[]',
    limitations   TEXT    NOT NULL DEFAULT '[]',
    created_at    INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    expires_at    INTEGER NOT NULL
);
CREATE INDEX analysis_results_expires_idx ON analysis_results (expires_at);
CREATE INDEX analysis_results_seq_idx ON analysis_results (seq);
CREATE TRIGGER analysis_results_seq AFTER INSERT ON analysis_results
BEGIN
    UPDATE analysis_results SET seq = (SELECT coalesce(max(seq), 0) + 1 FROM analysis_results)
    WHERE analysis_id = NEW.analysis_id;
END;

CREATE TABLE evidence_items (
    analysis_id      TEXT    NOT NULL REFERENCES analysis_results (analysis_id) ON DELETE CASCADE,
    evidence_id      TEXT    NOT NULL,
    seq              INTEGER NOT NULL,
    category         TEXT    NOT NULL,
    subject_uri      TEXT    NOT NULL,
    repo_path        TEXT    NOT NULL,
    start_line       INTEGER NOT NULL,
    end_line         INTEGER NOT NULL,
    revision         TEXT    NOT NULL,
    source_provider  TEXT    NOT NULL,
    freshness        TEXT    NOT NULL,
    content          TEXT    NOT NULL,
    token_cost       INTEGER NOT NULL,
    included_initial BOOLEAN NOT NULL,
    PRIMARY KEY (analysis_id, evidence_id)
);
CREATE INDEX evidence_items_analysis_idx ON evidence_items (analysis_id);

CREATE TABLE analysis_metrics (
    analysis_id    TEXT    PRIMARY KEY,
    workflow       TEXT    NOT NULL,
    tokens_used    INTEGER NOT NULL,
    content_tokens INTEGER NOT NULL,
    overhead       REAL    NOT NULL,
    rows_included  INTEGER NOT NULL,
    rows_omitted   INTEGER NOT NULL,
    followups      INTEGER NOT NULL DEFAULT 0,
    created_at     INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);
CREATE INDEX analysis_metrics_created_idx ON analysis_metrics (created_at);

CREATE TABLE snapshots (
    snapshot_id          TEXT    PRIMARY KEY,
    repo                 TEXT    NOT NULL,
    base_revision        TEXT    NOT NULL,
    parent_revision      TEXT,
    worktree_fingerprint TEXT    NOT NULL DEFAULT '',
    status               TEXT    NOT NULL CHECK (status IN ('BUILDING', 'READY', 'FAILED')),
    created_at           INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    updated_at           INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER)),
    captured             INTEGER NOT NULL DEFAULT 0,
    graph_version        INTEGER,
    CONSTRAINT snapshots_identity UNIQUE (repo, base_revision, worktree_fingerprint)
);
CREATE INDEX snapshots_repo_ready_idx ON snapshots (repo, status, updated_at DESC);

CREATE TABLE files (
    snapshot_id  TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    repo_path    TEXT NOT NULL,
    language     TEXT NOT NULL,
    content_hash TEXT NOT NULL,
    parse_status TEXT NOT NULL CHECK (parse_status IN ('parsed', 'parse_error')),
    PRIMARY KEY (snapshot_id, repo_path)
);

CREATE TABLE symbol_versions (
    symbol_id      TEXT    NOT NULL,
    version_hash   TEXT    NOT NULL,
    repo           TEXT    NOT NULL,
    file_path      TEXT    NOT NULL,
    language       TEXT    NOT NULL,
    kind           TEXT    NOT NULL,
    name           TEXT    NOT NULL,
    symbol_path    TEXT    NOT NULL,
    signature      TEXT    NOT NULL,
    doc_first_line TEXT    NOT NULL,
    start_line     INTEGER NOT NULL,
    end_line       INTEGER NOT NULL,
    content_hash   TEXT    NOT NULL,
    arity          INTEGER,
    skeleton_text  TEXT    NOT NULL DEFAULT '',
    token_count    INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (symbol_id, version_hash)
);
CREATE INDEX symbol_versions_repo_idx ON symbol_versions (repo);

CREATE TABLE snapshot_symbols (
    snapshot_id  TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    symbol_id    TEXT NOT NULL,
    version_hash TEXT NOT NULL,
    file_path    TEXT NOT NULL,
    PRIMARY KEY (snapshot_id, symbol_id),
    FOREIGN KEY (symbol_id, version_hash) REFERENCES symbol_versions (symbol_id, version_hash)
);
CREATE INDEX snapshot_symbols_version_idx ON snapshot_symbols (symbol_id, version_hash);

CREATE TABLE edge_sets (
    set_hash          TEXT    NOT NULL,
    ord               INTEGER NOT NULL,
    src_id            TEXT    NOT NULL,
    dst_name          TEXT    NOT NULL,
    kind              TEXT    NOT NULL,
    dst_id            TEXT,
    dst_arity         INTEGER,
    dst_recv          TEXT,
    dst_param_types   TEXT,
    ambiguous         BOOLEAN NOT NULL,
    edge_type         TEXT,
    resolution_status TEXT,
    impact_certainty  TEXT,
    provider          TEXT,
    provider_version  TEXT,
    confidence        REAL,
    PRIMARY KEY (set_hash, ord)
);
CREATE INDEX edge_sets_dst_idx ON edge_sets (dst_id);

CREATE TABLE snapshot_edge_files (
    snapshot_id TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    file_path   TEXT NOT NULL,
    set_hash    TEXT NOT NULL,
    PRIMARY KEY (snapshot_id, file_path)
);
CREATE INDEX snapshot_edge_files_set_idx ON snapshot_edge_files (set_hash);

CREATE TABLE snapshot_parity (
    id             INTEGER PRIMARY KEY AUTOINCREMENT,
    analysis_id    TEXT,
    repo           TEXT    NOT NULL,
    symbol_id      TEXT    NOT NULL,
    snapshot_id    TEXT,
    outcome        TEXT    NOT NULL CHECK (outcome IN ('match', 'mismatch', 'lag', 'error')),
    global_count   INTEGER NOT NULL,
    snapshot_count INTEGER NOT NULL,
    missing_sample TEXT    NOT NULL DEFAULT '[]',
    extra_sample   TEXT    NOT NULL DEFAULT '[]',
    at             INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);
CREATE INDEX snapshot_parity_outcome_idx ON snapshot_parity (outcome, at);

CREATE TABLE provider_mappings (
    provider    TEXT NOT NULL,
    external_id TEXT NOT NULL,
    symbol_uri  TEXT NOT NULL REFERENCES symbols (symbol_uri) ON DELETE CASCADE,
    PRIMARY KEY (provider, external_id)
);
CREATE INDEX provider_mappings_uri_idx ON provider_mappings (symbol_uri);
