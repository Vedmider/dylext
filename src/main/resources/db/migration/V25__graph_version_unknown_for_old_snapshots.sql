-- Correction of V24: snapshots captured before graph versions existed must count as UNKNOWN (null), not version 0,
-- otherwise a snapshot that is already stale is accepted as current (found live on rw-sec-certm, F-040).
UPDATE snapshots SET graph_version = NULL
WHERE updated_at < (SELECT installed_on FROM flyway_schema_history WHERE version = '24');
