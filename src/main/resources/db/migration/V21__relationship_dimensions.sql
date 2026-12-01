-- Four orthogonal relationship dimensions on live edges and snapshot edge sets (specs/S2.8).
ALTER TABLE edges ADD COLUMN edge_type         TEXT NOT NULL DEFAULT 'CALLS';
ALTER TABLE edges ADD COLUMN resolution_status TEXT;
ALTER TABLE edges ADD COLUMN impact_certainty  TEXT;
ALTER TABLE edges ADD COLUMN provider          TEXT NOT NULL DEFAULT 'dylext_ast';
ALTER TABLE edges ADD COLUMN provider_version  TEXT;
ALTER TABLE edges ADD COLUMN confidence        REAL;
CREATE INDEX edges_repo_unclassified_idx ON edges (repo) WHERE resolution_status IS NULL;

ALTER TABLE edge_sets ADD COLUMN edge_type         TEXT;
ALTER TABLE edge_sets ADD COLUMN resolution_status TEXT;
ALTER TABLE edge_sets ADD COLUMN impact_certainty  TEXT;
ALTER TABLE edge_sets ADD COLUMN provider          TEXT;
ALTER TABLE edge_sets ADD COLUMN provider_version  TEXT;
ALTER TABLE edge_sets ADD COLUMN confidence        REAL;

-- Snapshots captured before the dimensions existed lack them: they stay incomplete (bit 8) and are re-adopted by backfill.
COMMENT ON COLUMN snapshots.captured IS '1 files | 2 symbols | 4 edges | 8 edge dimensions; only 15 may answer reads';
