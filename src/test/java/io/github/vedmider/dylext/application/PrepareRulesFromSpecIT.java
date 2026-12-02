package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.PrepareContextPayload;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.8-rules-in-prepare.md (UC-G8.1-G8.4, G8.6). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class PrepareRulesFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private PrepareContextUseCase prepare;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Files.createDirectories(dir.resolve(path).getParent());
        Files.writeString(dir.resolve(path), text);
    }

    private void index(String repo) throws Exception {
        write("a/Alpha.java", "package a;\npublic class Alpha { void alphaWork() {} }\n");
        write("b/Beta.java", "package b;\npublic class Beta { void betaWork() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync(repo, dir.toString());
    }

    private AnalysisEnvelope prep(String repo, String query) {
        return prepare.prepare(repo, query, 1, 0, Verbosity.COMPACT);
    }

    private static List<PrepareContextPayload.Rule> rules(AnalysisEnvelope e) {
        return ((PrepareContextPayload) e.payload()).rules();
    }

    @Test
    void aScopedRuleAppliesOnlyToTargetsInsideItsDirectory() throws Exception {
        write("a/REVIEW.md", "- [A-1] Alpha code must log through the audit logger.\n");
        index("pr1");

        assertThat(rules(prep("pr1", "alphaWork"))).extracting(PrepareContextPayload.Rule::id).containsExactly("A-1");
        assertThat(rules(prep("pr1", "betaWork"))).isEmpty();
        assertThat(rules(prep("pr1", "alphaWork")).get(0).scope()).isEqualTo("a");
    }

    @Test
    void aForbidRuleIsReturnedAsText() throws Exception {
        write("REVIEW.md", "- [NO-SYSOUT] No System.out. forbid: `System\\.out\\.print`\n");
        index("pr2");

        PrepareContextPayload.Rule r = rules(prep("pr2", "alphaWork")).get(0);
        assertThat(r.id()).isEqualTo("NO-SYSOUT");
        assertThat(r.forbid()).isEqualTo("System\\.out\\.print");
    }

    @Test
    void atMostTenRulesMostSpecificFirstAndTheRestOmitted() throws Exception {
        StringBuilder root = new StringBuilder();
        for (int i = 1; i <= 11; i++) {
            root.append("- [R-").append(i).append("] root rule ").append(i).append('\n');
        }
        write("REVIEW.md", root.toString());
        write("a/REVIEW.md", "- [A-1] alpha rule\n");
        index("pr3");

        AnalysisEnvelope e = prep("pr3", "alphaWork");

        assertThat(rules(e)).hasSize(10);
        assertThat(rules(e).get(0).id()).isEqualTo("A-1");
        assertThat(e.omitted()).anySatisfy(o -> {
            assertThat(o.category()).isEqualTo("rule");
            assertThat(o.count()).isEqualTo(2);
        });
    }

    @Test
    void noRuleFilesGiveAnEmptyListWithoutLimitation() throws Exception {
        index("pr4");

        AnalysisEnvelope e = prep("pr4", "alphaWork");

        assertThat(rules(e)).isEmpty();
        assertThat(e.limitations()).doesNotContain(Limitation.RULES_UNAVAILABLE);
    }
}
