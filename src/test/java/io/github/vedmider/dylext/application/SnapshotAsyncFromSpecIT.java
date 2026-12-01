package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.4-snapshot-scoped-symbols.md (async capture), with the production default (async on). */
@Testcontainers
@SpringBootTest
class SnapshotAsyncFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;

    private Optional<Snapshot> awaitReady(String repo, String base) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Optional<Snapshot> s = snapshots.latestReady(repo).filter(x -> x.baseRevision().equals(base));
            if (s.isPresent()) {
                return s;
            }
            Thread.sleep(50);
        }
        return Optional.empty();
    }

    @Test
    void withTheProductionDefaultTheSnapshotBecomesReadyInTheBackgroundWithItsSymbols(@TempDir Path dir)
            throws Exception {
        String repo = "snapasync1";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            String head = git.getRepository().resolve("HEAD").name();

            sync.sync(repo, dir.toString());

            Snapshot s = awaitReady(repo, head).orElseThrow();
            assertThat(snapshots.symbols(s.snapshotId())).anyMatch(x -> x.name().equals("a"));
            assertThat(snapshots.files(s.snapshotId())).hasSize(1);
        }
    }
}
