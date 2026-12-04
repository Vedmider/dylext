-- index activity shared by instances (specs/S5.37 UC-G37.2); heartbeat in epoch ms.
CREATE TABLE index_activity (repo TEXT NOT NULL, holder TEXT NOT NULL, head TEXT, heartbeat BIGINT NOT NULL, PRIMARY KEY (repo, holder));
