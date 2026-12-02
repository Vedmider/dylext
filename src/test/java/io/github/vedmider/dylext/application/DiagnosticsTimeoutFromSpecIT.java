package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.RuleCoverage;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase.Request;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S4.4-sarif-diagnostics.md: a slow analyzer never holds up the review. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.diagnostics.timeout=PT0.5S",
        "dylext.diagnostics.command=sh,-c,echo x >> runs.txt; sleep 1.5; cat review.sarif"})
class DiagnosticsTimeoutFromSpecIT extends SharedPostgresTestBase {

    private static final String T = "package p;\npublic class T {\n    public void hot() {\n        int a = 1;\n    }\n}\n";
    private static final String SARIF = "{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"slow\"}},"
            + "\"results\":[{\"ruleId\":\"s1\",\"message\":{\"text\":\"m\"},\"locations\":[{\"physicalLocation\":"
            + "{\"artifactLocation\":{\"uri\":\"src/p/T.java\"},\"region\":{\"startLine\":4}}}]}]}]}";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;

    @TempDir
    Path dir;

    @Test
    void aSlowAnalyzerYieldsAPartialReviewAndItsCachedResultJoinsTheNextIdenticalReview() throws Exception {
        Files.createDirectories(dir.resolve("src/p"));
        Files.writeString(dir.resolve("src/p/T.java"), T);
        Files.writeString(dir.resolve(".gitignore"), "runs.txt\n");
        Files.writeString(dir.resolve("review.sarif"), SARIF);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("dt1", dir.toString());
        }
        Files.writeString(dir.resolve("src/p/T.java"), T.replace("int a = 1;", "int a = 2;"));
        Request req = new Request("dt1", null, null, List.of(), List.of(), null, true, 0);

        long t0 = System.nanoTime();
        AnalysisEnvelope first = review.review(req);
        long ms = (System.nanoTime() - t0) / 1_000_000;

        assertThat(ms).isLessThan(1400);
        assertThat(first.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(first.limitations()).contains(Limitation.EXTENDED_ANALYZER_TIMEOUT);
        ReviewChangePayload p = (ReviewChangePayload) first.payload();
        assertThat(p.ruleCoverage()).anySatisfy(c -> {
            assertThat(c.ruleId()).isEqualTo("diagnostics:extended");
            assertThat(c.status()).isEqualTo(RuleCoverage.UNABLE);
            assertThat(c.reason()).isEqualTo("running");
        });

        AnalysisEnvelope later = null;
        for (int i = 0; i < 10 && (later == null || later.status() == AnalysisStatus.PARTIAL); i++) {
            later = review.review(req);
        }
        assertThat(((ReviewChangePayload) later.payload()).findings()).extracting(Finding::ruleId).contains("slow:s1");
        assertThat(later.limitations()).doesNotContain(Limitation.EXTENDED_ANALYZER_TIMEOUT);
        assertThat(Files.readAllLines(dir.resolve("runs.txt"))).hasSize(1);
    }
}
