-- S4.8: repo.index.updated outbox; consumers page by seq and dedup by event_id.
CREATE TABLE outbox_events (
    seq                  INTEGER PRIMARY KEY AUTOINCREMENT,
    event_id             TEXT NOT NULL UNIQUE,
    repo                 TEXT NOT NULL,
    type                 TEXT NOT NULL,
    snapshot_id          TEXT NOT NULL UNIQUE,
    previous_snapshot_id TEXT,
    revision             TEXT NOT NULL,
    previous_revision    TEXT,
    payload              TEXT NOT NULL,
    created_at           INTEGER NOT NULL DEFAULT (CAST(unixepoch('subsec') * 1000 AS INTEGER))
);
CREATE INDEX outbox_events_repo_seq_idx ON outbox_events (repo, seq);
