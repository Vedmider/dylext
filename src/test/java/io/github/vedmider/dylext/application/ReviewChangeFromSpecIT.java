package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.RuleCoverage;
import io.github.vedmider.dylext.domain.port.in.GetEvidenceUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S4.2-review-change.md. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ReviewChangeFromSpecIT extends SharedPostgresTestBase {

    private static final String T = "package p;\npublic class T {\n    public void hot() {\n        int a = 1;\n    }\n}\n";
    private static final String C = "package p;\npublic class C {\n    void c() {\n        new T().hot();\n    }\n}\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;
    @Autowired
    private GetEvidenceUseCase evidence;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private String commitAndSync(String repo, String msg) throws Exception {
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            String sha = git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call().getName();
            sync.sync(repo, dir.toString());
            return sha;
        }
    }

    private void init(String repo, String... extra) throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("src/p/T.java", T);
        write("src/p/C.java", C);
        for (int i = 0; i + 1 < extra.length; i += 2) {
            write(extra[i], extra[i + 1]);
        }
        commitAndSync(repo, "init");
    }

    private static ReviewChangePayload payload(AnalysisEnvelope e) {
        return (ReviewChangePayload) e.payload();
    }

    private static List<String> rules(AnalysisEnvelope e) {
        return payload(e).findings().stream().map(Finding::ruleId).toList();
    }

    private static RuleCoverage coverage(AnalysisEnvelope e, String rule) {
        return payload(e).ruleCoverage().stream().filter(r -> r.ruleId().equals(rule)).findFirst().orElseThrow();
    }

    private static Finding candidate(String rule, String path, int start, int end) {
        return new Finding(null, rule, null, path, start, end, null, null, "m", null, null, 0);
    }

    @Test
    void aSignatureChangeWithAnUnupdatedCallerIsAVerifiedFindingBackedByTheCaller() throws Exception {
        init("rv1");
        write("src/p/T.java", T.replace("hot()", "hot(int x)"));

        AnalysisEnvelope e = review.review("rv1", null, null, List.of(), List.of(), 0);

        Finding f = payload(e).findings().stream().filter(x -> x.ruleId().equals("dylext.callers_not_updated"))
                .findFirst().orElseThrow(() -> new AssertionError("no callers finding: " + payload(e)));
        assertThat(f.validationStatus()).isEqualTo(Finding.VERIFIED);
        assertThat(f.severity()).isEqualTo("high");
        assertThat(f.path()).isEqualTo("src/p/T.java");
        assertThat(coverage(e, "dylext.callers_not_updated").status()).isEqualTo(RuleCoverage.APPLIED);
        List<Evidence> rows = ((GetEvidencePayload) evidence.getEvidence(e.analysisId(), f.evidenceIds(), 0)
                .payload()).evidence();
        assertThat(rows).anySatisfy(r -> {
            assertThat(r.category()).isEqualTo(EvidenceCategory.CALLER);
            assertThat(r.subjectUri()).contains("C.java");
        });
        assertThat(rows).anySatisfy(r -> assertThat(r.category()).isEqualTo(EvidenceCategory.DIFF_HUNK));

        write("src/p/C.java", C.replace("hot()", "hot(1)"));
        assertThat(rules(review.review("rv1", null, null, List.of(), List.of(), 0))).doesNotContain("dylext.callers_not_updated");
    }

    @Test
    void aBodyEditOfAnUntestedMethodIsFlaggedAndATestAtBaseClearsIt() throws Exception {
        init("rv2");
        write("src/p/T.java", T.replace("int a = 1;", "int a = 2;"));
        AnalysisEnvelope untested = review.review("rv2", null, null, List.of(), List.of(), 0);
        assertThat(rules(untested)).containsExactly("dylext.untested_change");
        assertThat(payload(untested).findings().get(0).symbolId()).endsWith("T#hot()");
        assertThat(coverage(untested, "dylext.callers_not_updated").status()).isEqualTo(RuleCoverage.NOT_APPLICABLE);

        write("src/p/T.java", T);
        write("src/test/p/TTest.java",
                "package p;\npublic class TTest {\n    @org.junit.jupiter.api.Test\n    void t() {\n        new T().hot();\n    }\n}\n");
        commitAndSync("rv2", "add test");
        write("src/p/T.java", T.replace("int a = 1;", "int a = 3;"));
        assertThat(rules(review.review("rv2", null, null, List.of(), List.of(), 0))).doesNotContain("dylext.untested_change");
    }

    @Test
    void submittedFindingsAreValidatedAgainstTheDiffAndDeduplicated() throws Exception {
        init("rv3", "src/p/Other.java", "package p;\npublic class Other {\n}\n");
        write("src/p/T.java", T.replace("int a = 1;", "int a = 2;"));

        AnalysisEnvelope e = review.review("rv3", null, null, List.of(
                candidate("lint.on", "src/p/T.java", 4, 4),
                candidate("lint.on", "src/p/T.java", 4, 4),
                candidate("lint.off", "src/p/T.java", 2, 2),
                candidate("lint.other", "src/p/Other.java", 2, 2),
                candidate("lint.nowhere", null, 0, 0)), List.of(), 0);

        ReviewChangePayload p = payload(e);
        assertThat(p.findings()).filteredOn(f -> f.ruleId().startsWith("lint.")).singleElement()
                .satisfies(f -> {
                    assertThat(f.ruleId()).isEqualTo("lint.on");
                    assertThat(f.validationStatus()).isEqualTo(Finding.VERIFIED);
                });
        assertThat(p.rejected()).extracting(ReviewChangePayload.Rejected::ruleId, ReviewChangePayload.Rejected::reason)
                .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("lint.off", "off_diff"),
                        org.assertj.core.groups.Tuple.tuple("lint.other", "off_diff"),
                        org.assertj.core.groups.Tuple.tuple("lint.nowhere", "no_location"));
        assertThat(coverage(e, "lint.on").status()).isEqualTo(RuleCoverage.APPLIED);
    }

    @Test
    void aChangeOfNonCodeFilesOnlyLeavesBothRulesNotApplicable() throws Exception {
        init("rv4", "README.md", "a\n");
        write("README.md", "b\n");

        AnalysisEnvelope e = review.review("rv4", null, null, List.of(), List.of(), 0);

        assertThat(payload(e).findings()).isEmpty();
        assertThat(coverage(e, "dylext.callers_not_updated").status()).isEqualTo(RuleCoverage.NOT_APPLICABLE);
        assertThat(coverage(e, "dylext.untested_change").status()).isEqualTo(RuleCoverage.NOT_APPLICABLE);
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
    }

    @Test
    void withoutAGraphOfTheBaseRevisionTheGraphRulesFallBackToTheIndexedHead() throws Exception {   // S5.9 (was unable)
        init("rv5");
        try (Git git = Git.open(dir.toFile())) {
            write("src/p/T.java", T.replace("int a = 1;", "int a = 2;"));
            git.add().addFilepattern(".").call();
            git.commit().setMessage("two").setAuthor("T", "t@e.com").setSign(false).call();
        }
        write("src/p/T.java", T.replace("hot()", "hot(int x)"));
        String three = commitAndSync("rv5", "three");

        AnalysisEnvelope e = review.review("rv5", "commit", three, List.of(), List.of(), 0);

        assertThat(coverage(e, "dylext.callers_not_updated").status()).isEqualTo(RuleCoverage.APPLIED);
        assertThat(coverage(e, "dylext.callers_not_updated").reason()).contains("name-based");
        assertThat(coverage(e, "dylext.untested_change").reason()).contains("head-based");
        assertThat(rules(e)).contains("dylext.callers_not_updated", "dylext.untested_change");
    }

    private static ReviewChangePayload.RuleView ruleView(AnalysisEnvelope e, String id) {
        return payload(e).rules().stream().filter(r -> r.ruleId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("rule not handed off: " + id + " in " + payload(e).rules()));
    }

    @Test
    void scopedMarkdownRulesAreCheckedHandedOffAndAudited() throws Exception {
        init("rv6", "REVIEW.md", "- [NO-SYSOUT] No System.out. forbid: `System\\.out\\.print` severity: high\n"
                        + "- [DOC-1] Document public APIs\n",
                "web/REVIEW.md", "- WEB-1: escape output\n",
                "src/p/Old.java", "package p;\npublic class Old {\n    void o() {\n        System.out.println(1);\n    }\n}\n");
        write("src/p/T.java", T.replace("int a = 1;", "int a = 1;\n        System.out.println(a);"));
        write("src/p/Old.java", "package p;\npublic class Old {\n    void o() {\n        System.out.println(1);\n    }\n"
                + "    void more() {\n    }\n}\n");

        AnalysisEnvelope e = review.review("rv6", null, null, List.of(), List.of(), 0);

        assertThat(payload(e).findings()).filteredOn(f -> f.ruleId().equals("NO-SYSOUT")).singleElement()
                .satisfies(f -> {
                    assertThat(f.path()).isEqualTo("src/p/T.java");
                    assertThat(f.startLine()).isEqualTo(5);
                    assertThat(f.severity()).isEqualTo("high");
                    assertThat(f.validationStatus()).isEqualTo(Finding.VERIFIED);
                });
        assertThat(coverage(e, "NO-SYSOUT").status()).isEqualTo(RuleCoverage.APPLIED);
        assertThat(ruleView(e, "DOC-1").text()).isEqualTo("Document public APIs");
        assertThat(ruleView(e, "DOC-1").files()).contains("src/p/T.java");
        assertThat(coverage(e, "DOC-1").status()).isEqualTo(RuleCoverage.UNABLE);
        assertThat(coverage(e, "DOC-1").reason()).isEqualTo("agent_evaluation_required");
        assertThat(coverage(e, "WEB-1").status()).isEqualTo(RuleCoverage.NOT_APPLICABLE);
        assertThat(payload(e).rules()).extracting(ReviewChangePayload.RuleView::ruleId).doesNotContain("WEB-1");
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);

        AnalysisEnvelope checked = review.review("rv6", null, null, List.of(), List.of("DOC-1"), 0);
        assertThat(coverage(checked, "DOC-1").status()).isEqualTo(RuleCoverage.APPLIED);
    }

    @Test
    void aConflictingIdUsesTheDeeperRuleAndAMissingLinkIsReported() throws Exception {
        init("rv7", "REVIEW.md", "- [X-1] outer text\n- [R-1] see [guide](docs/none.md)\n",
                "src/REVIEW.md", "- [X-1] inner text\n");
        write("src/p/T.java", T.replace("int a = 1;", "int a = 2;"));

        AnalysisEnvelope e = review.review("rv7", null, null, List.of(), List.of(), 0);

        assertThat(coverage(e, "X-1").status()).isEqualTo(RuleCoverage.CONFLICT);
        assertThat(coverage(e, "X-1").reason()).contains("REVIEW.md");
        assertThat(ruleView(e, "X-1").text()).isEqualTo("inner text");
        assertThat(ruleView(e, "X-1").source()).isEqualTo("src/REVIEW.md");
        assertThat(coverage(e, "R-1").status()).isEqualTo(RuleCoverage.MISSING_REFERENCE);
        assertThat(coverage(e, "R-1").reason()).contains("docs/none.md");
    }
}
