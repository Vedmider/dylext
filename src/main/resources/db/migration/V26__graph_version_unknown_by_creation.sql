-- Correction of V25 (it keyed on updated_at, which every begin() touches): mark snapshots CREATED before V24 as unknown.
UPDATE snapshots SET graph_version = NULL
WHERE created_at < (SELECT installed_on FROM flyway_schema_history WHERE version = '24');
