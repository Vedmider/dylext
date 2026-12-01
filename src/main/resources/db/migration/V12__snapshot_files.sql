-- Snapshot-scoped file manifest (specs/S2.3); shadow-written, no reader yet.
CREATE TABLE files (
    snapshot_id  TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    repo_path    TEXT NOT NULL,
    language     TEXT NOT NULL,
    content_hash TEXT NOT NULL,
    parse_status TEXT NOT NULL CHECK (parse_status IN ('parsed','parse_error')),
    PRIMARY KEY (snapshot_id, repo_path)
);
