-- per-caller agent data (specs/S5.30 UC-G30.3); '' = local/stdio caller.
ALTER TABLE session ADD COLUMN principal TEXT NOT NULL DEFAULT '';
ALTER TABLE ledger ADD COLUMN principal TEXT NOT NULL DEFAULT '';
ALTER TABLE analysis_results ADD COLUMN principal TEXT NOT NULL DEFAULT '';
ALTER TABLE change_sets ADD COLUMN principal TEXT NOT NULL DEFAULT '';
