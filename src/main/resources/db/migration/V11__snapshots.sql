-- Shadow-written snapshot identity + lifecycle (specs/S2.1); no reader consults it yet.
CREATE TABLE snapshots (
    snapshot_id          TEXT PRIMARY KEY,
    repo                 TEXT        NOT NULL,
    base_revision        TEXT        NOT NULL,
    parent_revision      TEXT,
    worktree_fingerprint TEXT        NOT NULL DEFAULT '',
    status               TEXT        NOT NULL CHECK (status IN ('BUILDING','READY','FAILED')),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT snapshots_identity UNIQUE (repo, base_revision, worktree_fingerprint)
);
CREATE INDEX snapshots_repo_ready_idx ON snapshots (repo, status, updated_at DESC);
