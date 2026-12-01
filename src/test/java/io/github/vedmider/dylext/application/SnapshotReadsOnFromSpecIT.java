package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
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

/** Authored from specs/S2.6b-snapshot-reads-on.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.snapshots.read=on",
        "dylext.sync.worktree-overlay=true"})
class SnapshotReadsOnFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private DigestStore digests;
    @Autowired
    private ImpactUseCase impact;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ExplainSymbolUseCase explain;
    @Autowired
    private PrepareContextUseCase prepare;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SnapshotBackfill backfill;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private String idOf(String repo, String file, String name) {
        return digests.symbolsInFile(repo, file).stream().filter(s -> s.name().equals(name)).findFirst()
                .orElseThrow().id();
    }

    private Path fixture(Path dir) throws Exception {
        Files.createDirectories(dir.resolve("src/test"));
        Files.writeString(dir.resolve("T.java"), "public class T {\n  public void hot() {}\n"
                + "  public void go(String s) {}\n  public void go(int i) {}\n}\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        Files.writeString(dir.resolve("B.java"), "public class B { void b(T t, Object o) { t.go(o); } }\n");
        Files.writeString(dir.resolve("src/test/TTest.java"), "public class TTest { void t() { new T().hot(); } }\n");
        return dir;
    }

    private static String payload(AnalysisEnvelope e) throws Exception {
        return JSON.writeValueAsString(e.payload());
    }

    @Test
    void globalAndSnapshotReadersAgreeOnMethodsClassesTestsAndAmbiguity(@TempDir Path dir) throws Exception {
        String repo = "readon1";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Snapshot s = snapshots.latestReady(repo).orElseThrow();
            var snap = GraphReaders.snapshot(snapshots, s.snapshotId());
            var global = GraphReaders.global(digests);
            String classId = digests.symbolsInFile(repo, "T.java").stream().filter(x -> x.name().equals("T"))
                    .findFirst().orElseThrow().id();
            for (String id : digests.symbolsInFile(repo, "T.java").stream().map(x -> x.id()).toList()) {
                Impact a = impact.impactOf(id, 0, global);
                Impact b = impact.impactOf(id, 0, snap);
                assertThat(b.callers()).as(id).isEqualTo(a.callers());
                assertThat(b.tests()).as(id).isEqualTo(a.tests());
                assertThat(b.ambiguousOverload()).as(id).isEqualTo(a.ambiguousOverload());
            }
            assertThat(impact.impactOf(classId, 0, snap).callers()).isNotEmpty();
            assertThat(impact.impactOf(idOf(repo, "T.java", "hot"), 0, snap).tests()).isNotEmpty();
        }
    }

    @Test
    void workflowToolsAnswerFromTheSnapshotAndRecordItsId(@TempDir Path dir) throws Exception {
        String repo = "readon2";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();
            String hot = idOf(repo, "T.java", "hot");

            AnalysisEnvelope onA = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
            AnalysisEnvelope onE = explain.explain(hot, 20, 0, Verbosity.COMPACT);
            AnalysisEnvelope onP = prepare.prepare(repo, "hot", 5, 0, Verbosity.COMPACT);
            assertThat(onA.snapshotId()).isEqualTo(sid);
            assertThat(onE.snapshotId()).isEqualTo(sid);
            assertThat(onP.snapshotId()).isEqualTo(sid);
            assertThat(JSON.writeValueAsString(onA)).contains("\"snapshotId\":\"" + sid + "\"");

            Snapshot newer = snapshots.begin(repo, "not-yet", null);
            AnalysisEnvelope globalA = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
            AnalysisEnvelope globalE = explain.explain(hot, 20, 0, Verbosity.COMPACT);
            AnalysisEnvelope globalP = prepare.prepare(repo, "hot", 5, 0, Verbosity.COMPACT);
            assertThat(globalA.snapshotId()).isNull();
            assertThat(JSON.writeValueAsString(globalA)).doesNotContain("snapshotId");
            assertThat(payload(onA)).isEqualTo(payload(globalA));
            assertThat(payload(onE)).isEqualTo(payload(globalE));
            assertThat(payload(onP)).isEqualTo(payload(globalP));
            snapshots.markFailed(newer.snapshotId());
        }
    }

    @Test
    void aCorruptedSnapshotIsWhatTheWorkflowToolSeesWhileTheEngineToolStaysGlobal(@TempDir Path dir)
            throws Exception {
        String repo = "readon3";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            String hot = idOf(repo, "T.java", "hot");
            Snapshot s = snapshots.latestReady(repo).orElseThrow();
            jdbc.update("DELETE FROM snapshot_edge_files WHERE snapshot_id = ? AND file_path = 'A.java'",
                    s.snapshotId());

            String fromSnapshot = payload(analyze.analyze(hot, 20, 0, Verbosity.FULL));

            assertThat(fromSnapshot).doesNotContain("A.java");
            assertThat(impact.impactOf(hot, 0).callers()).anyMatch(c -> c.contains("A.java"));
        }
    }

    @Test
    void aSnapshotCapturedBeforeEdgesExistedNeverAnswersAndBackfillReplacesIt(@TempDir Path dir) throws Exception {
        String repo = "readon4";
        try (Git git = Git.init().setDirectory(fixture(dir).toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Snapshot s = snapshots.latestReady(repo).orElseThrow();
            jdbc.update("DELETE FROM snapshot_edge_files WHERE snapshot_id = ?", s.snapshotId());
            jdbc.update("UPDATE snapshots SET captured = 3 WHERE snapshot_id = ?", s.snapshotId());
            String hot = idOf(repo, "T.java", "hot");

            AnalysisEnvelope e = analyze.analyze(hot, 20, 0, Verbosity.FULL);

            assertThat(e.snapshotId()).isNull();
            assertThat(payload(e)).contains("A.java");
            backfill.run();
            Snapshot repaired = snapshots.latestReady(repo).orElseThrow();
            assertThat(repaired.snapshotId()).isNotEqualTo(s.snapshotId());
            assertThat(snapshots.callersOf(repaired.snapshotId(), hot)).isEqualTo(digests.callersOf(hot));
            assertThat(analyze.analyze(hot, 20, 0, Verbosity.COMPACT).snapshotId()).isEqualTo(repaired.snapshotId());
        }
    }
}
