-- Deferred (hot-name / over-cap) edge reopen, drained in the background (specs/S2.10).
ALTER TABLE edges ADD COLUMN reopen_pending BOOLEAN NOT NULL DEFAULT false;
CREATE INDEX edges_reopen_pending_idx ON edges (repo, dst_name) WHERE reopen_pending;
