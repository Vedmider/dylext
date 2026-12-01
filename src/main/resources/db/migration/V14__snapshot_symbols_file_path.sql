-- Denormalised path so incremental capture can copy a parent's membership from one table (specs/S2.4).
ALTER TABLE snapshot_symbols ADD COLUMN file_path TEXT;
UPDATE snapshot_symbols m SET file_path = v.file_path
  FROM symbol_versions v WHERE v.symbol_id = m.symbol_id AND v.version_hash = m.version_hash;
ALTER TABLE snapshot_symbols ALTER COLUMN file_path SET NOT NULL;
