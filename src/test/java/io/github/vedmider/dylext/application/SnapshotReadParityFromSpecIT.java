package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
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

/** Authored from specs/S2.6-snapshot-read-parity.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.snapshots.read=shadow"})
class SnapshotReadParityFromSpecIT {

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
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private Map<String, Object> awaitParity(String symbolId) throws InterruptedException {
        return awaitParity(symbolId, 1);
    }

    private Map<String, Object> awaitParity(String symbolId, int nth) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            var rows = jdbc.queryForList("SELECT outcome, global_count, snapshot_count, missing_sample FROM "
                    + "snapshot_parity WHERE symbol_id = ? ORDER BY id", symbolId);
            if (rows.size() >= nth) {
                return rows.get(nth - 1);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no parity row for " + symbolId);
    }

    @Test
    void snapshotCallersMatchGlobalAndOldSnapshotsStayFrozenAndShadowRecordsAMatch(@TempDir Path dir)
            throws Exception {
        String repo = "snapread1";
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            String hot = digests.symbolsInFile(repo, "T.java").stream().filter(s -> s.name().equals("hot"))
                    .findFirst().orElseThrow().id();
            Snapshot s1 = snapshots.latestReady(repo).orElseThrow();
            assertThat(snapshots.callersOf(s1.snapshotId(), hot)).isEqualTo(digests.callersOf(hot)).hasSize(1);

            Files.writeString(dir.resolve("B.java"), "public class B { void b() { new T().hot(); } }\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());
            Snapshot s2 = snapshots.latestReady(repo).orElseThrow();
            assertThat(snapshots.callersOf(s1.snapshotId(), hot)).hasSize(1);
            assertThat(snapshots.callersOf(s2.snapshotId(), hot)).isEqualTo(digests.callersOf(hot)).hasSize(2);

            var env = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
            assertThat(env.snapshotId()).isNull();
            Map<String, Object> row = awaitParity(hot);
            assertThat(row.get("outcome")).isEqualTo("match");
            assertThat(row.get("global_count")).isEqualTo(2);
            assertThat(row.get("snapshot_count")).isEqualTo(2);
        }
    }

    @Test
    void aCorruptedSnapshotEdgeSetIsRecordedAsMismatchAndTheResponseIsUnchanged(@TempDir Path dir)
            throws Exception {
        String repo = "snapread2";
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            String hot = digests.symbolsInFile(repo, "T.java").stream().filter(s -> s.name().equals("hot"))
                    .findFirst().orElseThrow().id();
            ObjectMapper json = new ObjectMapper().findAndRegisterModules();
            String before = json.writeValueAsString(analyze.analyze(hot, 20, 0, Verbosity.COMPACT).payload());
            awaitParity(hot);
            Snapshot s = snapshots.latestReady(repo).orElseThrow();
            jdbc.update("DELETE FROM snapshot_edge_files WHERE snapshot_id = ? AND file_path = 'A.java'",
                    s.snapshotId());

            String after = json.writeValueAsString(analyze.analyze(hot, 20, 0, Verbosity.COMPACT).payload());
            Map<String, Object> row = awaitParity(hot, 2);

            assertThat(after).isEqualTo(before);
            assertThat(row.get("outcome")).isEqualTo("mismatch");
            assertThat(row.get("missing_sample").toString()).contains("A.java");
        }
    }

    @Test
    void parityComparesTheRolledUpImpactSoAMissingMemberCallerOfAClassIsAMismatch(@TempDir Path dir)
            throws Exception {
        String repo = "snapread3";
        Files.writeString(dir.resolve("T.java"), "public class T { public static void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { T.hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            String classId = digests.symbolsInFile(repo, "T.java").stream().filter(s -> s.name().equals("T"))
                    .findFirst().orElseThrow().id();
            Snapshot s = snapshots.latestReady(repo).orElseThrow();
            jdbc.update("DELETE FROM snapshot_edge_files WHERE snapshot_id = ? AND file_path = 'A.java'",
                    s.snapshotId());

            analyze.analyze(classId, 20, 0, Verbosity.COMPACT);

            Map<String, Object> row = awaitParity(classId);
            assertThat(row.get("outcome")).isEqualTo("mismatch");
            assertThat(row.get("missing_sample").toString()).contains("A.java");
        }
    }
}
