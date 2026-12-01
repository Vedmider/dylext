-- Which parts a snapshot captured (1 files, 2 symbols, 4 edges); only 7 may answer reads (specs/S2.6b).
ALTER TABLE snapshots ADD COLUMN captured INT NOT NULL DEFAULT 0;
UPDATE snapshots s SET captured =
    (CASE WHEN EXISTS (SELECT 1 FROM files f WHERE f.snapshot_id = s.snapshot_id) THEN 1 ELSE 0 END)
  | (CASE WHEN EXISTS (SELECT 1 FROM snapshot_symbols m WHERE m.snapshot_id = s.snapshot_id) THEN 2 ELSE 0 END)
  | (CASE WHEN EXISTS (SELECT 1 FROM snapshot_edge_files e WHERE e.snapshot_id = s.snapshot_id) THEN 4 ELSE 0 END);
