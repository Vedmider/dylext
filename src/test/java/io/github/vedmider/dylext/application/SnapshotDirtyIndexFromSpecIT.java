package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.2-worktree-fingerprint.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SnapshotDirtyIndexFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private IndexUseCase index;
    @Autowired
    private JdbcTemplate jdbc;

    private List<String> fingerprints(String repo) {
        return jdbc.queryForList("SELECT worktree_fingerprint FROM snapshots WHERE repo = ? AND status = 'READY' "
                + "ORDER BY created_at", String.class, repo);
    }

    @Test
    void twoDifferentUncommittedEditsAtOneHeadAreTwoSnapshotsAndTheCleanTreeIsAThird(@TempDir Path dir)
            throws Exception {
        String repo = "snapdirty";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();

            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void b() {} }\n");
            index.index(repo, dir.toString());
            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void c() {} }\n");
            index.index(repo, dir.toString());
            assertThat(fingerprints(repo)).hasSize(2).doesNotContainNull().doesNotHaveDuplicates();

            index.index(repo, dir.toString());
            assertThat(fingerprints(repo)).hasSize(2);

            git.checkout().addPath("A.java").call();
            index.index(repo, dir.toString());
            assertThat(fingerprints(repo)).hasSize(3).containsOnlyOnce("");
        }
    }
}
