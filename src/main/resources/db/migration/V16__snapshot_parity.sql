-- Dual-read parity results (specs/S2.6); no FK: parity evidence must outlive analyses and snapshots.
CREATE TABLE snapshot_parity (
    id             BIGSERIAL PRIMARY KEY,
    analysis_id    TEXT,
    repo           TEXT        NOT NULL,
    symbol_id      TEXT        NOT NULL,
    snapshot_id    TEXT,
    outcome        TEXT        NOT NULL CHECK (outcome IN ('match','mismatch','lag','error')),
    global_count   INT         NOT NULL,
    snapshot_count INT         NOT NULL,
    missing_sample TEXT[]      NOT NULL DEFAULT '{}',
    extra_sample   TEXT[]      NOT NULL DEFAULT '{}',
    at             TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX snapshot_parity_outcome_idx ON snapshot_parity (outcome, at);
CREATE INDEX edge_sets_dst_idx ON edge_sets (dst_id);
