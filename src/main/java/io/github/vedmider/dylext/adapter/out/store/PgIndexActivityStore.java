package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.port.out.IndexActivityStore;
import java.util.Collection;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Postgres and SQLite: one row per (repo, instance) while that instance indexes the repo. */
@Repository
public class PgIndexActivityStore implements IndexActivityStore {

    private final JdbcTemplate jdbc;

    public PgIndexActivityStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void begin(String repo, String holder, String head, long now) {
        jdbc.update("INSERT INTO index_activity (repo, holder, head, heartbeat) VALUES (?,?,?,?) "
                + "ON CONFLICT (repo, holder) DO UPDATE SET head = excluded.head, heartbeat = excluded.heartbeat",
                repo, holder, head, now);
    }

    @Override
    public void end(String repo, String holder) {
        jdbc.update("DELETE FROM index_activity WHERE repo = ? AND holder = ?", repo, holder);
    }

    @Override
    public void heartbeat(String holder, Collection<String> repos, long now) {
        for (String repo : repos) {
            jdbc.update("UPDATE index_activity SET heartbeat = ? WHERE repo = ? AND holder = ?", now, repo, holder);
        }
    }

    @Override
    public Optional<Active> activeElsewhere(String repo, String holder, long since) {
        return jdbc.query("SELECT holder, head FROM index_activity WHERE repo = ? AND holder <> ? AND heartbeat > ? "
                + "ORDER BY heartbeat DESC", (rs, i) -> new Active(rs.getString(1), rs.getString(2)), repo, holder, since)
                .stream().findFirst();
    }
}
