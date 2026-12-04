package io.github.vedmider.dylext.adapter.out.store;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.port.out.ChangeSetStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.Optional;

/** ChangeSets as JSON with an expiry (specs/S5.21); Postgres and SQLite share the SQL. */
@Repository
public class PgChangeSetStore implements ChangeSetStore {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public PgChangeSetStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void save(ChangeSet cs, Duration ttl) {
        long now = System.currentTimeMillis();
        String payload;
        try {
            payload = json.writeValueAsString(cs);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize change set " + cs.changesetId(), e);
        }
        jdbc.update("DELETE FROM change_sets WHERE expires_at < ?", now);
        jdbc.update("""
                INSERT INTO change_sets (changeset_id, repo, payload, expires_at, principal) VALUES (?,?,?,?,?)
                ON CONFLICT (changeset_id) DO UPDATE SET repo = EXCLUDED.repo, payload = EXCLUDED.payload,
                    expires_at = EXCLUDED.expires_at WHERE change_sets.principal = EXCLUDED.principal""",
                cs.changesetId(), cs.repo(), payload, now + ttl.toMillis(), Principals.current());
    }

    @Override
    public Optional<ChangeSet> find(String changesetId) {
        return jdbc.query("SELECT payload FROM change_sets WHERE changeset_id = ? AND expires_at >= ? AND principal = ?",
                (rs, i) -> rs.getString(1), changesetId, System.currentTimeMillis(), Principals.current()).stream().findFirst().map(p -> {
                    try {
                        return json.readValue(p, ChangeSet.class);
                    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                        throw new IllegalStateException("unreadable change set " + changesetId, e);
                    }
                });
    }
}
