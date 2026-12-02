package io.github.vedmider.dylext.adapter.out.store;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.model.IndexEvent;
import io.github.vedmider.dylext.domain.port.out.OutboxStore;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class PgOutboxStore implements OutboxStore {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String COLS = "seq, event_id, repo, type, snapshot_id, previous_snapshot_id, revision, "
            + "previous_revision, payload";

    private final JdbcTemplate jdbc;

    public PgOutboxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private record Payload(List<IndexEvent.Rename> renamed, List<String> removed, List<String> changed,
                           boolean truncated) {
    }

    private static final RowMapper<IndexEvent> MAPPER = (rs, i) -> {
        Payload p;
        try {
            p = JSON.readValue(rs.getString("payload"), Payload.class);
        } catch (JsonProcessingException e) {
            p = new Payload(List.of(), List.of(), List.of(), true);
        }
        return new IndexEvent(rs.getLong("seq"), rs.getString("event_id"), rs.getString("type"), rs.getString("repo"),
                rs.getString("snapshot_id"), rs.getString("previous_snapshot_id"), rs.getString("revision"),
                rs.getString("previous_revision"), p.renamed(), p.removed(), p.changed(), p.truncated());
    };

    @Override
    public IndexEvent append(IndexEvent e) {
        Optional<IndexEvent> existing = bySnapshot(e.snapshotId());
        if (existing.isPresent()) {
            return existing.get();
        }
        String payload;
        try {
            payload = JSON.writeValueAsString(Map.of("renamed", e.renamed(), "removed", e.removed(),
                    "changed", e.changed(), "truncated", e.truncated()));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
        try {
            jdbc.update("INSERT INTO outbox_events (event_id, repo, type, snapshot_id, previous_snapshot_id, revision, "
                    + "previous_revision, payload) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", e.eventId(), e.repoId(), e.type(),
                    e.snapshotId(), e.previousSnapshotId(), e.revision(), e.previousRevision(), payload);
        } catch (org.springframework.dao.DuplicateKeyException race) {
            // a concurrent publish of the same snapshot won; return its row
        }
        return bySnapshot(e.snapshotId()).orElseThrow();
    }

    private Optional<IndexEvent> bySnapshot(String snapshotId) {
        return jdbc.query("SELECT " + COLS + " FROM outbox_events WHERE snapshot_id = ?", MAPPER, snapshotId).stream()
                .findFirst();
    }

    @Override
    public Optional<IndexEvent> lastFor(String repo) {
        return jdbc.query("SELECT " + COLS + " FROM outbox_events WHERE repo = ? ORDER BY seq DESC LIMIT 1", MAPPER,
                repo).stream().findFirst();
    }

    @Override
    public List<IndexEvent> after(long seq, int limit) {
        return jdbc.query("SELECT " + COLS + " FROM outbox_events WHERE seq > ? ORDER BY seq LIMIT ?", MAPPER, seq,
                limit);
    }

    @Override
    public int prune(int keep) {
        Long cut = jdbc.query("SELECT seq FROM outbox_events ORDER BY seq DESC LIMIT 1 OFFSET ?",
                (rs, i) -> rs.getLong(1), keep).stream().findFirst().orElse(null);
        return cut == null ? 0 : jdbc.update("DELETE FROM outbox_events WHERE seq <= ?", cut);
    }
}
