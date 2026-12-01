package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.model.FileRow;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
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

/** Authored from specs/S2.3-snapshot-scoped-files.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SnapshotFilesFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private DigestStore digests;
    @Autowired
    private SnapshotBackfill backfill;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private void moduleSymbol(String repo, String path, String hash) {
        jdbc.update("INSERT INTO symbols (id, repo, file_path, language, kind, name, symbol_path, start_line, end_line,"
                + " content_hash) VALUES (?,?,?,?,?,?,?,?,?,?)", repo + ":" + path + ":<module>", repo, path, "java",
                "MODULE", path, "<module>", 1, 1, hash);
    }

    @Test
    void manifestsAreImmutablePerSnapshotAndTrackEditsAndDeletes(@TempDir Path dir) throws Exception {
        String repo = "snapfiles1";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        Files.writeString(dir.resolve("B.java"), "public class B { void b() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Snapshot s1 = snapshots.latestReady(repo).orElseThrow();
            List<FileRow> first = snapshots.files(s1.snapshotId());
            assertThat(first).extracting(FileRow::repoPath).containsExactly("A.java", "B.java");
            assertThat(first).allSatisfy(f -> {
                assertThat(f.contentHash()).isEqualTo(digests.fileContentHash(repo, f.repoPath()).orElseThrow());
                assertThat(f.parseStatus()).isEqualTo("parsed");
                assertThat(f.language()).isEqualTo("java");
            });

            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void a2() {} }\n");
            Files.delete(dir.resolve("B.java"));
            commit(git, "two");
            sync.sync(repo, dir.toString());
            Snapshot s2 = snapshots.latestReady(repo).orElseThrow();

            assertThat(s2.snapshotId()).isNotEqualTo(s1.snapshotId());
            assertThat(snapshots.files(s2.snapshotId())).extracting(FileRow::repoPath).containsExactly("A.java");
            assertThat(snapshots.file(s2.snapshotId(), "A.java").orElseThrow().contentHash())
                    .isNotEqualTo(first.get(0).contentHash());
            assertThat(snapshots.files(s1.snapshotId())).isEqualTo(first);
        }
    }

    @Test
    void aDegradedFileIsParseErrorAndCaptureIsGuardedAndIdempotent() {
        String repo = "snapfiles2-" + UUID.randomUUID();
        moduleSymbol(repo, "ok/A.java", "h1");
        moduleSymbol(repo, "bad/B.java", "unparsed:h2");
        Snapshot s = snapshots.begin(repo, "aaa111", null);

        snapshots.captureFiles(s.snapshotId());
        snapshots.captureFiles(s.snapshotId());

        assertThat(snapshots.files(s.snapshotId())).hasSize(2);
        assertThat(snapshots.file(s.snapshotId(), "bad/B.java").orElseThrow().parseStatus()).isEqualTo("parse_error");
        assertThat(snapshots.file(s.snapshotId(), "ok/A.java").orElseThrow().parseStatus()).isEqualTo("parsed");
        snapshots.markReady(s.snapshotId());
        assertThatThrownBy(() -> snapshots.captureFiles(s.snapshotId())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> snapshots.captureFiles("no-such")).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void pruningASnapshotRemovesItsFileRows() {
        String repo = "snapfiles3-" + UUID.randomUUID();
        moduleSymbol(repo, "A.java", "h1");
        Snapshot old = snapshots.begin(repo, "aaa111", null);
        snapshots.captureFiles(old.snapshotId());
        snapshots.markReady(old.snapshotId());
        Snapshot recent = snapshots.begin(repo, "bbb222", null);
        snapshots.captureFiles(recent.snapshotId());
        snapshots.markReady(recent.snapshotId());

        assertThat(snapshots.prune(repo, 1)).isEqualTo(1);

        assertThat(snapshots.files(old.snapshotId())).isEmpty();
        assertThat(snapshots.files(recent.snapshotId())).hasSize(1);
    }

    @Test
    void backfillAdoptsAnIndexedRepoWithACursorOnceAndSkipsRepoWithoutOne() {
        String withCursor = "snapbf1-" + UUID.randomUUID();
        String noCursor = "snapbf2-" + UUID.randomUUID();
        moduleSymbol(withCursor, "A.java", "h1");
        moduleSymbol(noCursor, "A.java", "h1");
        jdbc.update("INSERT INTO repo_state (repo, root, git_cursor) VALUES (?,?,?)", withCursor, "/x", "abc999");
        jdbc.update("INSERT INTO repo_state (repo, root, git_cursor) VALUES (?,?,NULL)", noCursor, "/y");

        backfill.run();
        backfill.run();

        Snapshot s = snapshots.latestReady(withCursor).orElseThrow();
        assertThat(s.baseRevision()).isEqualTo("abc999");
        assertThat(s.snapshotId()).startsWith("bf-");
        assertThat(snapshots.files(s.snapshotId())).extracting(FileRow::repoPath).containsExactly("A.java");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM snapshots WHERE repo = ?", Integer.class, withCursor))
                .isEqualTo(1);
        assertThat(snapshots.latestReady(noCursor)).isEmpty();
    }
}
