-- S5.21: built ChangeSets, kept for a TTL so review_change can reuse one by id.
CREATE TABLE change_sets (
    changeset_id TEXT    PRIMARY KEY,
    repo         TEXT    NOT NULL,
    payload      TEXT    NOT NULL,
    expires_at   INTEGER NOT NULL
);
CREATE INDEX change_sets_expires_idx ON change_sets (expires_at);
