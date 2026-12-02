package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.PolicyChange;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase;
import io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase.Request;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assertj.core.groups.Tuple;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S4.5-review-pull-request.md. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ReviewPullRequestFromSpecIT extends SharedPostgresTestBase {

    private static final String T = "package p;\npublic class T {\n    public void hot() {\n        int a = 1;\n    }\n}\n";
    private static final String RULES = "- [NO-PRINT] no prints. forbid: `System\\.out`\n- [KEEP-1] keep it\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;
    @Autowired
    private ChangeSetUseCase changeSets;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private String commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        return git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call().getName();
    }

    private String fork(Git git, String repo, String rules) throws Exception {
        write("src/p/T.java", T);
        write("REVIEW.md", RULES);
        String c1 = commit(git, "init");
        git.branchRename().setNewName("main").call();
        sync.sync(repo, dir.toString());
        git.checkout().setCreateBranch(true).setName("feature").call();
        write("src/p/T.java", T.replace("int a = 1;", "int a = 1;\n        System.out.println(a);"));
        if (rules != null) {
            write("REVIEW.md", rules);
        }
        commit(git, "feature work");
        git.checkout().setName("main").call();
        write("src/p/Base.java", "package p;\npublic class Base {\n}\n");
        commit(git, "main moves on");
        git.checkout().setName("feature").call();
        return c1;
    }

    private static ReviewChangePayload payload(AnalysisEnvelope e) {
        return (ReviewChangePayload) e.payload();
    }

    @Test
    void basePolicyIsEnforcedAndHeadRuleEditsAreOnlyProposed() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            String forkPoint = fork(git, "pr1", "- [KEEP-1] keep it simple\n- [NEW-1] new. forbid: `System`\n");

            AnalysisEnvelope e = review.review(new Request("pr1", null, null, List.of(), List.of(), null, false, 0,
                    "main", "feature"));

            ReviewChangePayload p = payload(e);
            assertThat(p.mode()).isEqualTo(ChangeSet.PR_CUMULATIVE);
            assertThat(p.baseRevision()).isEqualTo(forkPoint);
            assertThat(p.findings()).extracting(Finding::ruleId).contains("NO-PRINT").doesNotContain("NEW-1");
            assertThat(p.ruleCoverage()).extracting(ReviewChangePayload.RuleCoverage::ruleId).doesNotContain("NEW-1");
            assertThat(p.rules()).filteredOn(r -> r.ruleId().equals("KEEP-1")).singleElement()
                    .satisfies(r -> assertThat(r.text()).isEqualTo("keep it"));
            assertThat(p.proposedPolicyChanges()).extracting(PolicyChange::ruleId, PolicyChange::change)
                    .containsExactlyInAnyOrder(Tuple.tuple("NO-PRINT", "removed"), Tuple.tuple("NEW-1", "added"),
                            Tuple.tuple("KEEP-1", "modified"));
        }
    }

    @Test
    void theChangeSetIsMergeBaseToHeadAndRefsAreValidated() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            fork(git, "pr2", null);

            ChangeSet cs = changeSets.buildPullRequest("pr2", "main", "feature");
            assertThat(cs.changedFiles()).extracting(ChangeSet.ChangedFile::newPath).containsExactly("src/p/T.java");

            AnalysisEnvelope e = review.review(new Request("pr2", null, null, List.of(), List.of(), null, false, 0,
                    "main", null));
            assertThat(payload(e).proposedPolicyChanges()).isEmpty();
            assertThatThrownBy(() -> changeSets.buildPullRequest("pr2", "nope", "feature"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
