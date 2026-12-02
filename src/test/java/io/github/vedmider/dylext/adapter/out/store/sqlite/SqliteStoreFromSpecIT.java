package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalyzeImpactPayload;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Authored from specs/S3.2-sqlite-adapter.md: the app runs end to end on a local SQLite file, no Postgres. */
@SpringBootTest(properties = {"spring.profiles.active=sqlite", "dylext.snapshots.async=false"})
class SqliteStoreFromSpecIT {

    @TempDir
    static Path db;

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry r) {
        r.add("dylext.sqlite.path", () -> db.resolve("nested/dir/dylext.db").toString());
    }

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private RetrieveUseCase retrieve;
    @Autowired
    private ImpactUseCase impact;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private GetEvidenceUseCase evidence;

    @Test
    void indexSearchImpactAnalyzeAndDrillDownWorkOnSqlite(@TempDir Path dir) throws Exception {
        String repo = "lite1";
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T { public void hot() {} }\n");
        for (int i = 0; i < 25; i++) {
            Files.writeString(dir.resolve("p/C" + i + ".java"), "package p;\npublic class C" + i
                    + " { void c(T t) { t.hot(); } }\n");
        }
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
        assertThat(Files.exists(db.resolve("nested/dir/dylext.db"))).isTrue();
        assertThat(retrieve.searchSymbols(repo, "hot", 5)).extracting(RetrieveUseCase.SymbolDigest::name).contains("hot");
        assertThat(retrieve.outline(repo, "p/T.java")).isNotEmpty();
        String hot = repo + ":p/T.java:p.T#hot()";
        assertThat(impact.impactOf(hot).callers()).hasSize(25);

        AnalysisEnvelope env = analyze.analyze(hot, 20, 0, Verbosity.COMPACT);
        AnalyzeImpactPayload p = (AnalyzeImpactPayload) env.payload();
        assertThat(p.evidence()).hasSize(20);
        List<String> omitted = env.omitted().stream().flatMap(o -> o.evidenceIds().stream()).toList();
        assertThat(omitted).hasSize(5);

        GetEvidencePayload drilled = (GetEvidencePayload) evidence.getEvidence(env.analysisId(), omitted, 0).payload();
        assertThat(drilled.evidence()).hasSize(5).allMatch(e -> !e.content().isEmpty());
        assertThat(impact.impactOf(repo + ":p/T.java:p.T").callers()).isNotEmpty();
    }

    private static Path repo(Path dir, int files) throws Exception {
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/T.java"), "package p;\npublic class T { public void hot() {} }\n");
        for (int i = 0; i < files; i++) {
            Files.writeString(dir.resolve("p/C" + i + ".java"), "package p;\npublic class C" + i
                    + " { void c(T t) { t.hot(); } }\n");
        }
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        return dir;
    }

    @Test
    void readersRunDuringAnIndexAndTwoWritersWaitForEachOtherInsteadOfFailing(@TempDir Path a, @TempDir Path b)
            throws Exception {
        sync.sync("conc0", repo(a, 5).toString());
        repo(b, 300);
        Path c = Files.createTempDirectory("tester-sqlite-conc");
        repo(c, 300);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            List<java.util.concurrent.Future<?>> writers = List.of(
                    pool.submit(() -> sync.sync("conc1", b.toString())),
                    pool.submit(() -> sync.sync("conc2", c.toString())));
            List<java.util.concurrent.Future<?>> readers = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) {
                readers.add(pool.submit(() -> {
                    while (writers.stream().anyMatch(w -> !w.isDone())) {
                        assertThat(impact.impactOf("conc0:p/T.java:p.T#hot()").callers()).hasSize(5);
                    }
                    return null;
                }));
            }
            for (var f : writers) {
                f.get(120, java.util.concurrent.TimeUnit.SECONDS);
            }
            for (var f : readers) {
                f.get(30, java.util.concurrent.TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(impact.impactOf("conc1:p/T.java:p.T#hot()").callers()).hasSize(300);
        assertThat(impact.impactOf("conc2:p/T.java:p.T#hot()").callers()).hasSize(300);
    }
}
