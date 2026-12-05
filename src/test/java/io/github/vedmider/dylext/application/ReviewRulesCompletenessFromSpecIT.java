package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase.Request;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisMetricsStore;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.22-review-rules-completeness.md. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ReviewRulesCompletenessFromSpecIT extends SharedPostgresTestBase {

    private static final String T = "package p;\npublic class T {\n    public void hot() {\n        int a = 1;\n    }\n}\n";

    @Autowired SyncUseCase sync;
    @Autowired ReviewChangeUseCase review;
    @Autowired ReviewRuleResolver rules;
    @Autowired AnalysisMetricsStore metrics;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private ReviewChangePayload reviewWorkingTree(String repo, String rulesText, String changed) throws Exception {
        return reviewWorkingTree(repo, rulesText, changed, 0);
    }

    private ReviewChangePayload reviewWorkingTree(String repo, String rulesText, String changed, int limit)
            throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write("src/p/T.java", T);
            write("REVIEW.md", rulesText);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
            write("src/p/T.java", changed);
        }
        return (ReviewChangePayload) review.review(new Request(repo, "working_tree", null, List.of(), List.of(), null,
                false, limit)).payload();
    }

    @Test
    void aMultiLineForbidMatchesAcrossTheAddedLinesOfOneHunk() throws Exception {
        ReviewChangePayload p = reviewWorkingTree("rr1",
                "- [NO-EMPTY-CATCH] no empty catch. forbid: `(?s)catch \\([^)]*\\) \\{\\s*\\}`\n",
                T.replace("int a = 1;", "try { a(); } catch (Exception e) {\n        }"));

        assertThat(p.findings()).extracting(Finding::ruleId).contains("NO-EMPTY-CATCH");
    }

    @Test
    void aLongRuleIsFlaggedTruncatedAndItsFullTextIsFetchableById() throws Exception {
        String longText = "keep it simple " + "and readable ".repeat(40);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write("REVIEW.md", "- [LONG-1] " + longText + "\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
        }
        var rule = rules.discover(dir.toString(), null).stream().filter(r -> r.ruleId().equals("LONG-1")).findFirst()
                .orElseThrow();

        assertThat(rule.truncated()).isTrue();
        assertThat(rule.text()).hasSizeLessThanOrEqualTo(300);
        assertThat(rules.fullText(dir.toString(), null, "LONG-1")).contains(longText.strip());
    }

    @Test
    void anIgnoredRuleFileIsDiscoveredOnlyOnRequestAndListedLocalOnly() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write(".gitignore", ".dylext/rules/local.md\n");
            write("REVIEW.md", "- [SHARED-1] shared rule\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
            write(".dylext/rules/local.md", "- [MINE-1] my local rule\n");
        }

        assertThat(rules.discover(dir.toString(), null)).extracting(r -> r.ruleId()).doesNotContain("MINE-1");
        var withIgnored = rules.discover(dir.toString(), null, true);
        assertThat(withIgnored).filteredOn(r -> r.ruleId().equals("MINE-1")).singleElement()
                .satisfies(r -> assertThat(r.localOnly()).isTrue());
        assertThat(withIgnored).filteredOn(r -> r.ruleId().equals("SHARED-1")).singleElement()
                .satisfies(r -> assertThat(r.localOnly()).isFalse());
    }

    @Test
    void aLinkedDocsFirstSectionIsInlinedWithinThePerRuleBudget() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write("docs/errors.md", "# Errors\nWrap every IO failure in UncheckedIOException.\n\n## More\nignored\n");
            write("REVIEW.md", "- [ERR-1] follow [the error guide](docs/errors.md)\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
        }
        var rule = rules.discover(dir.toString(), null).stream().filter(r -> r.ruleId().equals("ERR-1")).findFirst()
                .orElseThrow();

        assertThat(rule.linkedText()).contains("Wrap every IO failure").doesNotContain("ignored");
        assertThat(rule.linkedText().length()).isLessThanOrEqualTo(ReviewRuleResolver.LINKED_BUDGET);
    }

    @Test
    void reviewCallsAreCountedInAnalysisMetrics() throws Exception {
        long before = metrics.summary().byWorkflow().getOrDefault("review_change", 0L);
        reviewWorkingTree("rr5", "- [K-1] keep it\n", T.replace("int a = 1;", "int a = 2;"));

        assertThat(metrics.summary().byWorkflow().getOrDefault("review_change", 0L)).isEqualTo(before + 1);
    }

    @Test
    void aForbidRuleReportsAtMostFiftyFindingsPerRule() throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            body.append("        System.out.println(").append(i).append(");\n");
        }
        ReviewChangePayload p = reviewWorkingTree("rr50", "- [NO-SYSOUT] no System.out. forbid: `(?s)System\\.out`\n",
                T.replace("        int a = 1;\n", body.toString()), 200);

        assertThat(p.findings().stream().filter(f -> f.ruleId().equals("NO-SYSOUT")).count()).isEqualTo(50);
    }

    @Test
    void aSingleLineForbidAlsoStopsAtFifty() throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 60; i++) {
            body.append("        int x").append(i).append(" = 0;\n");
        }
        ReviewChangePayload p = reviewWorkingTree("rr51", "- [NO-X] no x vars. forbid: `int x[0-9]+`\n",
                T.replace("        int a = 1;\n", body.toString()), 200);

        assertThat(p.findings().stream().filter(f -> f.ruleId().equals("NO-X")).count()).isEqualTo(50);
    }

    @Test
    void getReviewRuleReturnsTheFullRule() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            write("src/p/T.java", T);
            write("REVIEW.md", "- [R-1] [high] always log ids. forbid: `printStackTrace`\n");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("rr52", dir.toString());
        }
        java.util.Map<String, Object> r = review.rule("rr52", "R-1").orElseThrow();

        assertThat(r).containsEntry("ruleId", "R-1").containsKey("source").containsKey("severity")
                .containsEntry("localOnly", false);
        assertThat((String) r.get("text")).contains("always log ids");
        assertThat(r.get("forbid")).isEqualTo("printStackTrace");
    }
}
