-- per-item certainty of an evidence row (specs/S5.29 UC-G29.4); null = not applicable.
ALTER TABLE evidence_items ADD COLUMN certainty TEXT;
