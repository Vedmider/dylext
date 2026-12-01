-- Live-graph version per repo and the version a snapshot captured (F-040): a snapshot answers only while they match.
ALTER TABLE repo_state ADD COLUMN graph_version BIGINT NOT NULL DEFAULT 0;
ALTER TABLE snapshots ADD COLUMN graph_version BIGINT;
UPDATE snapshots SET graph_version = 0;
