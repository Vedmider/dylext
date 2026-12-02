package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.RuleCoverage;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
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

/** Authored from specs/S4.4-sarif-diagnostics.md. */
@SpringBootTest(properties = {"dylext.snapshots.async=false",
        "dylext.diagnostics.command=sh,-c,echo x >> runs.txt; cat review.sarif"})
class DiagnosticsFromSpecIT extends SharedPostgresTestBase {

    private static final String T = "package p;\npublic class T {\n    public void hot() {\n        int a = 1;\n    }\n}\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;
    @Autowired
    private GetEvidenceUseCase evidence;

    @TempDir
    Path dir;

    private static String sarif(String tool, int... lines) {
        StringBuilder r = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            r.append(i == 0 ? "" : ",").append("{\"ruleId\":\"r").append(i + 1).append("\",\"level\":\"error\",")
                    .append("\"message\":{\"text\":\"m\"},\"locations\":[{\"physicalLocation\":{\"artifactLocation\":")
                    .append("{\"uri\":\"src/p/T.java\"},\"region\":{\"startLine\":").append(lines[i]).append("}}}]}");
        }
        return "{\"version\":\"2.1.0\",\"runs\":[{\"tool\":{\"driver\":{\"name\":\"" + tool + "\"}},\"results\":["
                + r + "]}]}";
    }

    private void init(String repo) throws Exception {
        Files.createDirectories(dir.resolve("src/p"));
        Files.writeString(dir.resolve("src/p/T.java"), T);
        Files.writeString(dir.resolve(".gitignore"), "runs.txt\n");
        Files.writeString(dir.resolve("review.sarif"), sarif("FakeLint", 4));
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
        Files.writeString(dir.resolve("src/p/T.java"), T.replace("int a = 1;", "int a = 2;"));
    }

    private static ReviewChangePayload payload(AnalysisEnvelope e) {
        return (ReviewChangePayload) e.payload();
    }

    private static RuleCoverage coverage(AnalysisEnvelope e, String rule) {
        return payload(e).ruleCoverage().stream().filter(r -> r.ruleId().equals(rule)).findFirst()
                .orElseThrow(() -> new AssertionError("no coverage for " + rule + " in " + payload(e).ruleCoverage()));
    }

    @Test
    void inlineSarifResultsAreValidatedAgainstTheDiffAndAudited() throws Exception {
        init("dg1");

        AnalysisEnvelope e = review.review(new Request("dg1", null, null, List.of(), List.of(),
                sarif("Semgrep", 4, 2), false, 0));

        Finding f = payload(e).findings().stream().filter(x -> x.ruleId().equals("semgrep:r1")).findFirst()
                .orElseThrow(() -> new AssertionError("no semgrep finding: " + payload(e)));
        assertThat(f.severity()).isEqualTo("high");
        assertThat(payload(e).rejected()).extracting(ReviewChangePayload.Rejected::ruleId).containsExactly("semgrep:r2");
        assertThat(coverage(e, "diagnostics:semgrep").findings()).isEqualTo(1);
        List<Evidence> rows = ((GetEvidencePayload) evidence.getEvidence(e.analysisId(), f.evidenceIds(), 0)
                .payload()).evidence();
        assertThat(rows).singleElement().satisfies(r -> {
            assertThat(r.category()).isEqualTo(EvidenceCategory.DIAGNOSTIC);
            assertThat(r.sourceProvider()).isEqualTo("semgrep");
        });
        assertThat(dir.resolve("runs.txt")).doesNotExist();
    }

    @Test
    void extendedModeRunsTheConfiguredAnalyzerAndIncludesItsFindings() throws Exception {
        init("dg2");

        AnalysisEnvelope e = review.review(new Request("dg2", null, null, List.of(), List.of(), null, true, 0));

        assertThat(payload(e).findings()).extracting(Finding::ruleId).contains("fakelint:r1");
        assertThat(coverage(e, "diagnostics:extended").status()).isEqualTo(RuleCoverage.APPLIED);
        assertThat(coverage(e, "diagnostics:fakelint").findings()).isEqualTo(1);
        assertThat(Files.readAllLines(dir.resolve("runs.txt"))).hasSize(1);
    }
}
