-- specs/S5.31 UC-G31.8: files whose change queued a deferred name (scopes index_partial to the types that changed).
CREATE TABLE edge_reopen_pending_files (repo TEXT NOT NULL, dst_name TEXT NOT NULL, file_path TEXT NOT NULL, PRIMARY KEY (repo, dst_name, file_path));
