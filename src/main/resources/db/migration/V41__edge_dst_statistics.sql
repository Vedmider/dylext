-- specs/S5.31 UC-G31.4: dst_id sampled at the default target estimated 7.8k rows per lookup (actual ~200) and picked
-- a parallel gather (10 ms vs 3 ms); a larger sample keeps the plan an index scan.
ALTER TABLE edges ALTER COLUMN dst_id SET STATISTICS 1000;
ALTER TABLE edge_sets ALTER COLUMN dst_id SET STATISTICS 1000;
ANALYZE edges;
ANALYZE edge_sets;
