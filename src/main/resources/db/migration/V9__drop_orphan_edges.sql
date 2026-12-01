-- F-035: edges outlived their source symbol (no FK on src_id), so impact_of listed phantom callers.
-- Edges are derived data; deleting orphans is safe and re-index recreates anything legitimate.
DELETE FROM edges e WHERE NOT EXISTS (SELECT 1 FROM symbols s WHERE s.id = e.src_id);
