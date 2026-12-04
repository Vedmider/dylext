package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S5.35-snapshot-limits.md (UC-G35.5 SN01), not from any implementation. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.snapshots.abandoned-after=PT60S"})
class SnapshotAbandonedFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private DigestStore digests;
    @Autowired
    private SnapshotJanitor janitor;
    @Autowired
    private JdbcTemplate jdbc;

    private void age(String snapshotId) {
        jdbc.update("UPDATE snapshots SET updated_at = ? WHERE snapshot_id = ?",
                Timestamp.from(Instant.now().minusSeconds(600)), snapshotId);
    }

    @Test
    void anAbandonedCaptureOfTheCurrentStateIsFinishedAndAStaleOneIsFailed(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { void t() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync("ab1", dir.toString());
        String cursor = digests.repoCursor("ab1").orElseThrow();
        String fp = digests.worktreeFingerprint("ab1").orElse(null);
        jdbc.update("DELETE FROM snapshots WHERE repo = 'ab1'");
        Snapshot current = snapshots.begin("ab1", cursor, fp);
        Snapshot stale = snapshots.begin("ab1", "0000000000000000000000000000000000000000", null);
        Snapshot fresh = snapshots.begin("ab1", "1111111111111111111111111111111111111111", null);
        age(current.snapshotId());
        age(stale.snapshotId());

        janitor.sweep();

        assertThat(snapshots.find(current.snapshotId()).orElseThrow().status()).isEqualTo(Snapshot.Status.READY);
        assertThat(snapshots.find(stale.snapshotId()).orElseThrow().status()).isEqualTo(Snapshot.Status.FAILED);
        assertThat(snapshots.find(fresh.snapshotId()).orElseThrow().status())
                .as("a capture younger than abandoned-after may still be running").isEqualTo(Snapshot.Status.BUILDING);
    }
}
