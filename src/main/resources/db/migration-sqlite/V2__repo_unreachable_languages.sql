-- S1.19: languages whose files the last full index skipped because their parser was unreachable (CSV).
ALTER TABLE repo_state ADD COLUMN unreachable_languages TEXT NOT NULL DEFAULT '';
