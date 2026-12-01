package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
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

/** F-040 (specs/S2.6b, graph version): a snapshot never answers once the live graph changed under the same state. */
@Testcontainers
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.snapshots.read=on"})
class SnapshotGraphVersionFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private IndexUseCase index;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aGraphChangeWithoutAStateChangeRetiresTheSnapshotUntilTheNextIndexRecapturesIt(@TempDir Path dir)
            throws Exception {
        String repo = "gv1";
        Files.writeString(dir.resolve("T.java"), "public class T { public static void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { T.hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        index.index(repo, dir.toString());
        String hot = repo + ":T.java:T#hot()";
        String first = snapshots.latestReady(repo).orElseThrow().snapshotId();
        assertThat(analyze.analyze(hot, 20, 0, Verbosity.COMPACT).snapshotId()).isEqualTo(first);

        digests.reopenEdgesTo(repo, java.util.List.of("hot"));

        AnalysisEnvelope stale = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
        assertThat(stale.snapshotId()).as("the snapshot no longer matches the live graph").isNull();

        index.index(repo, dir.toString());

        String second = snapshots.latestReady(repo).orElseThrow().snapshotId();
        assertThat(second).isNotEqualTo(first);
        AnalysisEnvelope fresh = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
        assertThat(fresh.snapshotId()).isEqualTo(second);
        assertThat(snapshots.callersOf(second, hot)).hasSize(1);
    }

    @Test
    void leftoverUnboundEdgesAreReResolvedByTheStartupBackfill(@TempDir Path dir) throws Exception {
        String repo = "gv2";
        Files.writeString(dir.resolve("T.java"), "public class T { public static void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { T.hot(); } }\n");
        index.index(repo, dir.toString());
        jdbc.update("UPDATE edges SET dst_id = NULL, resolution_status = NULL WHERE repo = ?", repo);

        backfill.run();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND dst_name = 'hot' "
                + "AND dst_id IS NOT NULL", Integer.class, repo)).isEqualTo(1);
    }

    @Autowired
    private SnapshotBackfill backfill;
    @Autowired
    private io.github.vedmider.dylext.domain.port.out.DigestStore digests;

    @Test
    void aSnapshotWithAnUnknownGraphVersionNeverAnswersAndTheNextIndexReplacesIt(@TempDir Path dir) throws Exception {
        String repo = "gv3";
        Files.writeString(dir.resolve("T.java"), "public class T { public static void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { T.hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        index.index(repo, dir.toString());
        String old = snapshots.latestReady(repo).orElseThrow().snapshotId();
        jdbc.update("UPDATE snapshots SET graph_version = NULL WHERE snapshot_id = ?", old);

        assertThat(analyze.analyze(repo + ":T.java:T#hot()", 20, 0, Verbosity.COMPACT).snapshotId()).isNull();
        index.index(repo, dir.toString());

        String replaced = snapshots.latestReady(repo).orElseThrow().snapshotId();
        assertThat(replaced).isNotEqualTo(old);
        assertThat(analyze.analyze(repo + ":T.java:T#hot()", 20, 0, Verbosity.COMPACT).snapshotId()).isEqualTo(replaced);
    }
}
