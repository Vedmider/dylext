-- the store's single write lease (specs/S5.30 part 1); expires_at in epoch ms.
CREATE TABLE owner_lease (scope TEXT PRIMARY KEY, holder TEXT NOT NULL, token INTEGER NOT NULL, expires_at INTEGER NOT NULL);
