package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.adapter.out.vcs.JGitClient;
import io.github.vedmider.dylext.domain.model.ReviewRule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S4.3-review-rules.md: discovery, ids, directives and scopes. */
class ReviewRuleResolverFromSpecTest {

    @TempDir
    Path dir;

    private final ReviewRuleResolver resolver = new ReviewRuleResolver(new JGitClient());

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private String commit() throws Exception {
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            return git.commit().setMessage("c").setSign(false).call().getName();
        }
    }

    private ReviewRule rule(List<ReviewRule> rules, String id) {
        return rules.stream().filter(r -> r.ruleId().equals(id)).findFirst()
                .orElseThrow(() -> new AssertionError("no rule " + id + " in " + rules));
    }

    @Test
    void reviewFilesGlobFilesAndGuideReviewSectionsAreDiscoveredWithIdsAndDirectives() throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("REVIEW.md", "# Rules\n- [NO-SYSOUT] No System.out. forbid: `System\\.out\\.print` severity: high\n"
                + "- Keep methods short.\n```\n- not a rule (code)\n```\n");
        write("web/REVIEW.md", "- WEB-1: escape output\n");
        write(".github/instructions/sql.instructions.md",
                "---\napplyTo: \"**/*.sql, db/**\"\n---\n- Use bind variables, see [guide](../../docs/missing.md)\n");
        write("AGENTS.md", "# Setup\n- run mvn\n## Review checklist\n- Note: logs are structured\n### Sub\n- deep item\n"
                + "## Other\n- not a rule\n");
        String head = commit();

        List<ReviewRule> rules = resolver.discover(dir.toString(), head);

        ReviewRule sysout = rule(rules, "NO-SYSOUT");
        assertThat(sysout.explicitId()).isTrue();
        assertThat(sysout.forbid()).isEqualTo("System\\.out\\.print");
        assertThat(sysout.severity()).isEqualTo("high");
        assertThat(sysout.text()).startsWith("No System.out.");
        assertThat(rule(rules, "REVIEW.md#2").text()).isEqualTo("Keep methods short.");
        assertThat(rules).noneMatch(r -> r.text().contains("not a rule"));
        assertThat(rule(rules, "WEB-1").scopeDir()).isEqualTo("web");
        ReviewRule sql = rule(rules, ".github/instructions/sql.instructions.md#1");
        assertThat(sql.globs()).containsExactly("**/*.sql", "db/**");
        assertThat(sql.missingReferences()).containsExactly("docs/missing.md");
        assertThat(rules).filteredOn(r -> r.source().equals("AGENTS.md")).extracting(ReviewRule::text)
                .containsExactly("Note: logs are structured", "deep item");
    }

    @Test
    void scopesMatchOnlyTheirSubtreeOrGlobs() throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("web/REVIEW.md", "- WEB-1: escape output\n");
        write(".dylext/rules/sql.md", "---\napplyTo: \"**/*.sql\"\n---\n- SQL-1: bind variables\n");
        write("README.md", "x\n");
        String head = commit();
        List<ReviewRule> rules = resolver.discover(dir.toString(), head);

        ReviewRule web = rule(rules, "WEB-1");
        assertThat(ReviewRuleResolver.applies(web, "web/a/B.java")).isTrue();
        assertThat(ReviewRuleResolver.applies(web, "webapp/B.java")).isFalse();
        ReviewRule sql = rule(rules, "SQL-1");
        assertThat(ReviewRuleResolver.applies(sql, "q.sql")).isTrue();
        assertThat(ReviewRuleResolver.applies(sql, "db/x/q.sql")).isTrue();
        assertThat(ReviewRuleResolver.applies(sql, "q.java")).isFalse();
    }

    @Test
    void theWorkingTreeIsReadWhenNoRevisionIsGiven() throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("REVIEW.md", "- OLD-1: old\n");
        commit();
        write("REVIEW.md", "- NEW-1: new\n");

        assertThat(resolver.discover(dir.toString(), null)).extracting(ReviewRule::ruleId).containsExactly("NEW-1");
    }
}
