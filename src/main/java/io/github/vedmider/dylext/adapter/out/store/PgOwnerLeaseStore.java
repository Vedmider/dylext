package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.port.out.OwnerLeaseStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Postgres and SQLite (same upsert syntax): one {@code owner_lease} row per store. */
@Repository
public class PgOwnerLeaseStore implements OwnerLeaseStore {

    private final JdbcTemplate jdbc;

    public PgOwnerLeaseStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Lease tryAcquire(String holder, long now, long ttlMs) {
        jdbc.update("""
                INSERT INTO owner_lease (scope, holder, token, expires_at) VALUES ('store', ?, 1, ?)
                ON CONFLICT (scope) DO UPDATE SET
                    token = CASE WHEN owner_lease.holder = excluded.holder THEN owner_lease.token
                                 ELSE owner_lease.token + 1 END,
                    holder = excluded.holder, expires_at = excluded.expires_at
                WHERE owner_lease.holder = excluded.holder OR owner_lease.expires_at < ?
                """, holder, now + ttlMs, now);
        return jdbc.queryForObject("SELECT holder, token, expires_at FROM owner_lease WHERE scope = 'store'",
                (rs, i) -> new Lease(rs.getString(1), rs.getLong(2), rs.getLong(3)));
    }

    @Override
    public boolean valid(String holder, long token, long now) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM owner_lease WHERE scope = 'store' AND holder = ? "
                + "AND token = ? AND expires_at > ?", Integer.class, holder, token, now);
        return n != null && n > 0;
    }
}
