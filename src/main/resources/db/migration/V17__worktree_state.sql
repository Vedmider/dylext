-- Dirty overlay state of the index (specs/S2.9): which uncommitted paths were indexed and their fingerprint.
ALTER TABLE repo_state ADD COLUMN dirty_paths TEXT[] NOT NULL DEFAULT '{}';
ALTER TABLE repo_state ADD COLUMN worktree_fingerprint TEXT;
