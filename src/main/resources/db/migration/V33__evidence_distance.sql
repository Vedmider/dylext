-- transitive distance of an evidence row (specs/S5.36); 1 = direct.
ALTER TABLE evidence_items ADD COLUMN distance INTEGER NOT NULL DEFAULT 1;
