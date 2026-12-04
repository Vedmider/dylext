package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.port.out.DiagnosticsCacheStore;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Postgres and SQLite: one row per (change set, analyzer config); a re-run overwrites it. */
@Repository
public class PgDiagnosticsCacheStore implements DiagnosticsCacheStore {

    private final JdbcTemplate jdbc;

    public PgDiagnosticsCacheStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<String> find(String key) {
        return jdbc.query("SELECT sarif FROM diagnostics_cache WHERE cache_key = ?", (rs, i) -> rs.getString(1), key)
                .stream().findFirst();
    }

    @Override
    public void save(String key, String sarif) {
        jdbc.update("INSERT INTO diagnostics_cache (cache_key, sarif, created_at) VALUES (?,?,?) "
                + "ON CONFLICT (cache_key) DO UPDATE SET sarif = excluded.sarif, created_at = excluded.created_at",
                key, sarif, System.currentTimeMillis());
    }
}
