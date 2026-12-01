-- Deferred reopen is queued per NAME, not per edge: flagging a hot name's edges was itself O(refs) (specs/S2.10).
ALTER TABLE edges DROP COLUMN reopen_pending;
CREATE TABLE edge_reopen_pending (
    repo      TEXT        NOT NULL,
    dst_name  TEXT        NOT NULL,
    queued_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (repo, dst_name)
);
