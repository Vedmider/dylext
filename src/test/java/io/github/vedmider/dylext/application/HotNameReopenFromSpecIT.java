package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S2.10-hot-name-reopen-bound.md, not from any implementation. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.edges.hot-name-threshold=3",
        "dylext.edges.max-sync-reopen=100", "dylext.edges.reopen-interval-ms=3600000"})
class HotNameReopenFromSpecIT extends SharedPostgresTestBase {


    @Autowired
    private IndexUseCase index;
    @Autowired
    private SyncUseCase sync;
    @Autowired
    private DigestStore digests;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private DeferredReopenWorker worker;
    @Autowired
    private ImpactUseCase impact;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    /** 4 callers of the hot name `run`, 1 caller of the cold name `cool`. */
    private void fixture(Path dir) throws Exception {
        Files.writeString(dir.resolve("Hot.java"), "public class Hot { public static void run() {} "
                + "public static void cool() {} }\n");
        for (int i = 0; i < 4; i++) {
            Files.writeString(dir.resolve("C" + i + ".java"), "public class C" + i + " { void c() { Hot.run(); } }\n");
        }
        Files.writeString(dir.resolve("K.java"), "public class K { void k() { Hot.cool(); } }\n");
    }

    private int pending(String repo) {
        return jdbc.queryForObject("SELECT count(*) FROM edge_reopen_pending WHERE repo = ?", Integer.class, repo);
    }

    @Test
    void aHotNameIsDeferredKeepingItsBindingsWhileAColdNameIsReopenedAtOnce(@TempDir Path dir) throws Exception {
        String repo = "hot1";
        fixture(dir);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
        }
        index.index(repo, dir.toString());
        String run = repo + ":Hot.java:Hot#run()";

        digests.reopenEdgesTo(repo, List.of("run", "cool"));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND dst_name = 'run' AND dst_id = ?",
                Integer.class, repo, run)).isEqualTo(4);
        assertThat(jdbc.queryForList("SELECT dst_name FROM edge_reopen_pending WHERE repo = ?", String.class, repo))
                .containsExactly("run");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND dst_name = 'cool' "
                + "AND dst_id IS NULL", Integer.class, repo)).isEqualTo(1);

        AnalysisEnvelope e = analyze.analyze(run, 20, 0, Verbosity.COMPACT);
        AnalyzeImpactPayload p = (AnalyzeImpactPayload) e.payload();
        assertThat(p.evidence()).hasSize(4);
        assertThat(p.effectiveCertainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.limitations()).contains(Limitation.INDEX_PARTIAL);

        assertThat(worker.drainOnce()).isGreaterThan(0);
        assertThat(pending(repo)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND dst_name = 'run' AND dst_id = ? "
                + "AND impact_certainty = 'direct'", Integer.class, repo, run)).isEqualTo(4);
        assertThat(((AnalyzeImpactPayload) analyze.analyze(run, 20, 0, Verbosity.COMPACT).payload())
                .effectiveCertainty()).isEqualTo(ImpactCertainty.CONFIRMED);
    }

    @Test
    void unrelatedSameNamedSymbolsInOtherTypesStayComplete(@TempDir Path dir) throws Exception {
        String repo = "hot8";
        Files.writeString(dir.resolve("Hot.java"), "public class Hot { public static void run() {} }\n");
        Files.writeString(dir.resolve("Other.java"), "public class Other { public static void run() {} }\n");
        for (int i = 0; i < 4; i++) {
            Files.writeString(dir.resolve("C" + i + ".java"), "public class C" + i + " { void c() { Hot.run(); } }\n");
            Files.writeString(dir.resolve("D" + i + ".java"), "public class D" + i + " { void d() { Other.run(); } }\n");
        }
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
        }
        index.index(repo, dir.toString());
        Files.writeString(dir.resolve("Hot.java"), "public class Hot { public static void run() {} "
                + "public static void run(int n) {} }\n");
        index.indexFiles(repo, dir.toString(), List.of("Hot.java"));   // no snapshot publish, so nothing drains
        assertThat(pending(repo)).as("run is hot (8 edges > 3): deferred").isEqualTo(1);

        // reads would sync the dirty worktree and drain the queue first, so ask the pending check itself
        assertThat(impact.pendingReopen(repo + ":Hot.java:Hot#run()")).as("the changed type").isTrue();
        assertThat(impact.pendingReopen(repo + ":Other.java:Other#run()"))
                .as("same name, untouched type, receiver-typed callers").isFalse();
    }

    @Test
    void theSyncCapDefersTheNamesThatWouldOverflowItSmallestFirst(@TempDir Path dir) throws Exception {
        String repo = "hot2";
        Files.writeString(dir.resolve("T.java"), "public class T { public static void a() {} public static void b() {} }\n");
        Files.writeString(dir.resolve("U.java"), "public class U { void u() { T.a(); T.b(); T.b(); } }\n");
        Files.writeString(dir.resolve("V.java"), "public class V { void v() { T.b(); } }\n");
        index.index(repo, dir.toString());
        int aEdges = jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND dst_name = 'a'", Integer.class, repo);

        ((io.github.vedmider.dylext.adapter.out.store.PgDigestStore) digests).reopenEdgesTo(repo, List.of("a", "b"),
                100, aEdges);

        assertThat(jdbc.queryForList("SELECT dst_name FROM edge_reopen_pending WHERE repo = ?", String.class, repo))
                .containsExactly("b");
    }

    @Test
    void aBetterCandidateAppearingForAHotNameWinsAfterTheDrainAndTheSnapshotIsPublishedWithoutPending(@TempDir Path dir)
            throws Exception {
        String repo = "hot3";
        fixture(dir);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Files.writeString(dir.resolve("Other.java"), "public class Other { public static void run() {} }\n");
            commit(git, "two");

            sync.sync(repo, dir.toString());

            assertThat(pending(repo)).as("synchronous capture drains pending before publishing").isZero();
            String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();
            assertThat(snapshots.isComplete(sid)).isTrue();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = ? AND dst_id = ?", Integer.class,
                    repo, repo + ":Hot.java:Hot#run()")).isEqualTo(4);
        }
    }

    @Test
    void reopeningResetsTheDimensionsSoAReboundEdgeIsReclassified(@TempDir Path dir) throws Exception {
        String repo = "hot4";
        fixture(dir);
        index.index(repo, dir.toString());
        jdbc.update("UPDATE edges SET resolution_status = 'resolved_interface', impact_certainty = 'potential' "
                + "WHERE repo = ? AND dst_name = 'cool'", repo);

        digests.reopenEdgesTo(repo, List.of("cool"));
        digests.resolvePendingEdges(repo);

        assertThat(jdbc.queryForObject("SELECT resolution_status FROM edges WHERE repo = ? AND dst_name = 'cool'",
                String.class, repo)).isEqualTo("resolved_concrete");
    }
}
