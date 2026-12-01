-- Content-addressed per-file edge sets + per-snapshot file -> set membership (specs/S2.5); shadow-written.
CREATE TABLE edge_sets (
    set_hash        TEXT    NOT NULL,
    ord             INT     NOT NULL,
    src_id          TEXT    NOT NULL,
    dst_name        TEXT    NOT NULL,
    kind            TEXT    NOT NULL,
    dst_id          TEXT,
    dst_arity       INT,
    dst_recv        TEXT,
    dst_param_types TEXT,
    ambiguous       BOOLEAN NOT NULL,
    PRIMARY KEY (set_hash, ord)
);

CREATE TABLE snapshot_edge_files (
    snapshot_id TEXT NOT NULL REFERENCES snapshots (snapshot_id) ON DELETE CASCADE,
    file_path   TEXT NOT NULL,
    set_hash    TEXT NOT NULL,
    PRIMARY KEY (snapshot_id, file_path)
);
CREATE INDEX snapshot_edge_files_set_idx ON snapshot_edge_files (set_hash);
