package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.ExplainSymbolUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S2.11-partial-ready-cold-start.md, not from any implementation. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.index.partial-wait-ms=1500"})
class PartialReadyColdStartFromSpecIT extends SharedPostgresTestBase {


    private static final int FILES = 1600;   // the walk must outlast three workflow calls, also on SQLite

    @Autowired
    private IndexUseCase index;
    @Autowired
    private IndexActivity activity;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private ExplainSymbolUseCase explain;
    @Autowired
    private PrepareContextUseCase prepare;
    @Autowired
    private JdbcTemplate jdbc;

    /** Target in the LAST file of the walk (zz/), callers spread over the rest. */
    private String fixture(Path dir) throws Exception {
        for (int i = 0; i < FILES; i++) {
            Path d = dir.resolve(String.format("a%03d", i / 100));
            Files.createDirectories(d);
            Files.writeString(d.resolve("C" + i + ".java"), "public class C" + i + " { void m() { Zed.hot(); } }\n");
        }
        Files.createDirectories(dir.resolve("zz"));
        Files.writeString(dir.resolve("zz/Zed.java"), "public class Zed { public static void hot() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            return git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call().getName();
        }
    }

    private void awaitBuilding(String repo) throws InterruptedException {
        for (int i = 0; i < 200 && !activity.isBuilding(repo); i++) {
            Thread.sleep(10);
        }
        assertThat(activity.isBuilding(repo)).as("index started").isTrue();
    }

    @Test
    void aTargetLateInTheWalkIsServedPartialBeforeTheIndexFinishesThenCompleteAfter(@TempDir Path dir)
            throws Exception {
        String repo = "cold1";
        String head = fixture(dir);
        String hot = repo + ":zz/Zed.java:Zed#hot()";
        CompletableFuture<?> run = CompletableFuture.runAsync(() -> index.index(repo, dir.toString()));
        awaitBuilding(repo);

        AnalysisEnvelope during = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
        boolean stillBuilding = activity.isBuilding(repo);

        assertThat(during.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(during.limitations()).contains(Limitation.INDEX_PARTIAL);
        assertThat(during.repoRevision()).isEqualTo(head);
        assertThat(stillBuilding).as("answered before the index finished (target-first)").isTrue();
        assertThat(explain.explain(hot, 20, 0, Verbosity.COMPACT).limitations()).contains(Limitation.INDEX_PARTIAL);
        assertThat(prepare.prepare(repo, "hot", 5, 0, Verbosity.COMPACT).status()).isEqualTo(AnalysisStatus.PARTIAL);

        run.get(120, TimeUnit.SECONDS);
        AnalysisEnvelope after = analyze.analyze(hot, 200, 0, Verbosity.COMPACT);
        assertThat(after.limitations()).doesNotContain(Limitation.INDEX_PARTIAL);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM symbols WHERE repo = ? AND file_path = 'zz/Zed.java' "
                + "AND symbol_path = '<module>'", Integer.class, repo)).as("indexed exactly once").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE dst_id = ?", Integer.class, hot))
                .isEqualTo(FILES);
    }

    /** Authored from specs/S5.27-cold-index-callers.md (UC-G27.1). */
    @Test
    void aPartialAnswerAlreadyHasTheCallersIndexedSoFar(@TempDir Path dir) throws Exception {
        String repo = "cold3";
        fixture(dir);
        String hot = repo + ":zz/Zed.java:Zed#hot()";
        CompletableFuture<?> run = CompletableFuture.runAsync(() -> index.index(repo, dir.toString()));
        awaitBuilding(repo);
        for (int i = 0; i < 500 && jdbc.queryForObject("SELECT count(*) FROM symbols WHERE repo = ? AND kind = 'CLASS'",
                Integer.class, repo) < 100; i++) {
            Thread.sleep(10);
        }

        AnalysisEnvelope during = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
        boolean stillBuilding = activity.isBuilding(repo);
        run.get(120, TimeUnit.SECONDS);

        assertThat(stillBuilding).as("answered mid-index").isTrue();
        assertThat(during.limitations()).contains(Limitation.INDEX_PARTIAL);
        assertThat(((io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload) during.payload()).evidence())
                .as("callers in files indexed before the answer are bound for the target's name").isNotEmpty();
    }

    @Test
    void anUnknownSymbolWhileBuildingIsIndexNotReadyAfterTheBoundedWait(@TempDir Path dir) throws Exception {
        String repo = "cold2";
        fixture(dir);
        CompletableFuture<?> run = CompletableFuture.runAsync(() -> index.index(repo, dir.toString()));
        awaitBuilding(repo);

        long t0 = System.nanoTime();
        assertThatThrownBy(() -> analyze.analyze(repo + ":nope/X.java:X#x()", 20, 0, Verbosity.COMPACT))
                .isInstanceOf(DylextToolException.class)
                .satisfies(e -> assertThat(((DylextToolException) e).errorCode()).isEqualTo(ErrorCode.INDEX_NOT_READY));
        assertThat((System.nanoTime() - t0) / 1_000_000).isGreaterThanOrEqualTo(1400);
        run.get(120, TimeUnit.SECONDS);
    }
}
