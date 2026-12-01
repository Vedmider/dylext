package io.github.vedmider.dylext.adapter.out.store;

import io.github.vedmider.dylext.domain.analysis.UuidV7;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.Snapshot.Status;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** Postgres snapshot store; a clean snapshot keeps '' as its fingerprint so the identity key stays unique. */
@Repository
public class PgSnapshotStore implements SnapshotStore {

    private static final String COLS = "snapshot_id, repo, base_revision, parent_revision, worktree_fingerprint, "
            + "status, created_at, updated_at";
    private static final RowMapper<Snapshot> MAPPER = PgSnapshotStore::map;

    private final JdbcTemplate jdbc;

    public PgSnapshotStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Snapshot begin(String repo, String baseRevision, String worktreeFingerprint) {
        Objects.requireNonNull(repo, "repo");
        Objects.requireNonNull(baseRevision, "baseRevision");
        return jdbc.queryForObject("""
                INSERT INTO snapshots (snapshot_id, repo, base_revision, parent_revision, worktree_fingerprint, status)
                VALUES (?,?,?,
                        (SELECT base_revision FROM snapshots WHERE repo = ? AND status = 'READY'
                           AND base_revision <> ? ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1),
                        ?,'BUILDING')
                ON CONFLICT (repo, base_revision, worktree_fingerprint) DO UPDATE
                SET updated_at = clock_timestamp(),
                    status = CASE WHEN snapshots.status = 'FAILED' THEN 'BUILDING' ELSE snapshots.status END
                RETURNING """ + " " + COLS, MAPPER, UuidV7.generate().toString(), repo, baseRevision, repo, baseRevision,
                fingerprintColumn(worktreeFingerprint));
    }

    @Override
    public int prune(String repo, int keep) {
        if (keep < 1) {
            return 0;
        }
        return jdbc.update("""
                DELETE FROM snapshots WHERE repo = ? AND status <> 'BUILDING'
                  AND snapshot_id NOT IN (SELECT snapshot_id FROM snapshots WHERE repo = ?
                                          ORDER BY updated_at DESC, snapshot_id DESC LIMIT ?)
                  AND snapshot_id <> COALESCE((SELECT snapshot_id FROM snapshots WHERE repo = ? AND status = 'READY'
                                          ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1), '')
                """, repo, repo, keep, repo);
    }

    @Override
    public void markReady(String snapshotId) {
        transition(snapshotId, Status.READY);
    }

    @Override
    public void markFailed(String snapshotId) {
        transition(snapshotId, Status.FAILED);
    }

    private void transition(String snapshotId, Status to) {
        int rows = jdbc.update("UPDATE snapshots SET status = ?, updated_at = clock_timestamp() "
                + "WHERE snapshot_id = ? AND status = 'BUILDING'", to.name(), snapshotId);
        if (rows == 0) {
            Snapshot s = find(snapshotId).orElseThrow(() -> new NoSuchElementException("snapshot " + snapshotId));
            throw new IllegalStateException("snapshot " + snapshotId + " is " + s.status() + ", not BUILDING");
        }
    }

    @Override
    public Optional<Snapshot> find(String snapshotId) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE snapshot_id = ?", MAPPER, snapshotId)
                .stream().findFirst();
    }

    @Override
    public Optional<Snapshot> findByIdentity(String repo, String baseRevision, String worktreeFingerprint) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE repo = ? AND base_revision = ? "
                        + "AND worktree_fingerprint = ?", MAPPER, repo, baseRevision,
                fingerprintColumn(worktreeFingerprint)).stream().findFirst();
    }

    @Override
    public Optional<Snapshot> latestReady(String repo) {
        return jdbc.query("SELECT " + COLS + " FROM snapshots WHERE repo = ? AND status = 'READY' "
                + "ORDER BY updated_at DESC, snapshot_id DESC LIMIT 1", MAPPER, repo).stream().findFirst();
    }

    private static String fingerprintColumn(String fingerprint) {
        return fingerprint == null ? "" : fingerprint;
    }

    private static Snapshot map(ResultSet rs, int row) throws SQLException {
        String fp = rs.getString("worktree_fingerprint");
        return new Snapshot(rs.getString("snapshot_id"), rs.getString("repo"), rs.getString("base_revision"),
                rs.getString("parent_revision"), fp == null || fp.isEmpty() ? null : fp,
                Status.valueOf(rs.getString("status")), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
