-- supertype lookups by (repo, symbol_path) seq-scanned every symbol of every repo (F-065).
CREATE INDEX IF NOT EXISTS symbols_repo_symbol_path_idx ON symbols (repo, symbol_path);
