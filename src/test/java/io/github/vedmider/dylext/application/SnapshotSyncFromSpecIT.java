package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.Snapshot.Status;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.1-snapshot-entity-and-store.md (shadow-write rules), not from any implementation. */
@Testcontainers
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.sync.worktree-overlay=false"})
class SnapshotSyncFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private IndexUseCase index;
    @MockitoSpyBean
    private SnapshotStore snapshots;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private int count(String repo) {
        return jdbc.queryForObject("SELECT count(*) FROM snapshots WHERE repo = ?", Integer.class, repo);
    }

    @Test
    void indexSyncAndRepeatSyncMaintainOneReadySnapshotPerCommitWithParentLinks(@TempDir Path dir) throws Exception {
        String repo = "snapsync1";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            String first = git.getRepository().resolve("HEAD").name();

            sync.sync(repo, dir.toString());
            Snapshot s1 = snapshots.latestReady(repo).orElseThrow();
            assertThat(s1.baseRevision()).isEqualTo(first);
            assertThat(s1.status()).isEqualTo(Status.READY);
            assertThat(count(repo)).isEqualTo(1);

            Files.writeString(dir.resolve("B.java"), "public class B { void b() {} }\n");
            commit(git, "two");
            String second = git.getRepository().resolve("HEAD").name();
            sync.sync(repo, dir.toString());
            Snapshot s2 = snapshots.latestReady(repo).orElseThrow();
            assertThat(s2.baseRevision()).isEqualTo(second);
            assertThat(s2.parentRevision()).isEqualTo(first);
            assertThat(count(repo)).isEqualTo(2);

            sync.sync(repo, dir.toString());
            assertThat(count(repo)).isEqualTo(2);
            assertThat(snapshots.latestReady(repo).orElseThrow().snapshotId()).isEqualTo(s2.snapshotId());
        }
    }

    @Test
    void aMovingSyncRecordsItsSnapshotThroughTheIncrementalPathWithTheChangedPaths(@TempDir Path dir) throws Exception {
        String repo = "snapsyncinc";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        Files.writeString(dir.resolve("B.java"), "public class B { void b() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void a2() {} }\n");
            commit(git, "two");

            sync.sync(repo, dir.toString());

            verify(snapshots, atLeastOnce()).captureIncremental(anyString(), org.mockito.ArgumentMatchers.argThat(
                    paths -> paths != null && paths.contains("A.java") && !paths.contains("B.java")));
            Snapshot s2 = snapshots.latestReady(repo).orElseThrow();
            assertThat(snapshots.symbols(s2.snapshotId())).anyMatch(x -> x.signature().contains("a2"));
            assertThat(snapshots.files(s2.snapshotId())).extracting(f -> f.repoPath()).containsExactly("A.java", "B.java");
        }
    }

    @Test
    void aSyncWhileTheTreeIsDirtyRecordsNoSnapshotBecauseItDoesNotIndexUncommittedFiles(@TempDir Path dir)
            throws Exception {
        String repo = "snapsyncdirty";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            assertThat(count(repo)).isEqualTo(1);

            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void dirty() {} }\n");
            Files.writeString(dir.resolve("B.java"), "public class B { void b() {} }\n");
            git.add().addFilepattern("B.java").call();
            git.commit().setMessage("two").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());

            assertThat(count(repo)).isEqualTo(1);
        }
    }

    @Test
    void aNonGitDirectoryRecordsNoSnapshot(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");

        index.index("snapnogit", dir.toString());

        assertThat(count("snapnogit")).isZero();
    }
}
