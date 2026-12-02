package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload.RuleCoverage;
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

/** Authored from specs/S5.9-review-name-fallback.md (UC-G9.1-G9.4, G9.6). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ReviewBaseFallbackFromSpecIT extends SharedPostgresTestBase {

    private static final String CALLERS = "dylext.callers_not_updated";
    private static final String UNTESTED = "dylext.untested_change";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Files.createDirectories(dir.resolve(path).getParent());
        Files.writeString(dir.resolve(path), text);
    }

    private String commit(String msg) throws Exception {
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            return git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call().getName();
        }
    }

    private void initUnsynced() throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("src/main/java/p/S.java", "package p;\npublic class S {\n    public int size() {\n        return 0;\n    }\n"
                + "    public void put(String k) {\n    }\n}\n");
        write("src/main/java/p/Direct.java", "package p;\npublic class Direct {\n    int go() {\n"
                + "        return new S().size();\n    }\n}\n");
        write("src/main/java/p/Putter.java", "package p;\npublic class Putter {\n    void p() {\n"
                + "        new S().put(\"x\");\n        new Other().put(\"x\", 1);\n    }\n}\n");
        write("src/main/java/p/Other.java", "package p;\npublic class Other {\n    public void put(String k, int v) {\n"
                + "    }\n}\n");
        commit("base, never synced");
    }

    private AnalysisEnvelope reviewCommit(String repo, String sha) {
        return review.review(repo, "commit", sha, List.of(), List.of(), 0);
    }

    private static ReviewChangePayload payload(AnalysisEnvelope e) {
        return (ReviewChangePayload) e.payload();
    }

    private static List<Finding> findings(AnalysisEnvelope e, String rule) {
        return payload(e).findings().stream().filter(f -> f.ruleId().equals(rule)).toList();
    }

    private static RuleCoverage coverage(AnalysisEnvelope e, String rule) {
        return payload(e).ruleCoverage().stream().filter(r -> r.ruleId().equals(rule)).findFirst().orElseThrow();
    }

    @Test
    void anUnupdatedCallerIsFoundByNameWhenTheBaseWasNeverSynced() throws Exception {
        initUnsynced();
        write("src/main/java/p/S.java", Files.readString(dir.resolve("src/main/java/p/S.java")).replace("size()", "count()"));
        String head = commit("rename size");
        sync.sync("fb1", dir.toString());

        AnalysisEnvelope e = reviewCommit("fb1", head);

        List<Finding> fs = findings(e, CALLERS);
        assertThat(fs).hasSize(1);
        assertThat(fs.get(0).message()).contains("(name-based)");
        assertThat(fs.get(0).confidence()).isEqualTo(0.5);
        assertThat(coverage(e, CALLERS).status()).isEqualTo(RuleCoverage.APPLIED);
        assertThat(coverage(e, CALLERS).reason()).contains("name-based");
    }

    @Test
    void anUpdatedCallerIsNotReported() throws Exception {
        initUnsynced();
        write("src/main/java/p/S.java", Files.readString(dir.resolve("src/main/java/p/S.java")).replace("size()", "count()"));
        write("src/main/java/p/Direct.java", Files.readString(dir.resolve("src/main/java/p/Direct.java"))
                .replace("size()", "count()"));
        String head = commit("rename size and its caller");
        sync.sync("fb2", dir.toString());

        assertThat(findings(reviewCommit("fb2", head), CALLERS)).isEmpty();
    }

    @Test
    void arityFiltersSameNamedMethodsOfOtherTypes() throws Exception {
        initUnsynced();
        write("src/main/java/p/S.java", Files.readString(dir.resolve("src/main/java/p/S.java"))
                .replace("put(String k)", "put(String k, int v)"));
        String head = commit("put gains a parameter");
        sync.sync("fb3", dir.toString());

        List<Finding> fs = findings(reviewCommit("fb3", head), CALLERS);

        assertThat(fs).hasSize(1);
        assertThat(fs.get(0).message()).startsWith("1 caller(s) of put");
    }

    @Test
    void aHeadThatIsNotIndexedStaysUnableToEvaluate() throws Exception {
        initUnsynced();
        write("src/main/java/p/S.java", Files.readString(dir.resolve("src/main/java/p/S.java")).replace("size()", "count()"));
        String renamed = commit("rename size");
        write("src/main/java/p/Later.java", "package p;\npublic class Later {\n}\n");
        commit("later");
        sync.sync("fb4", dir.toString());

        assertThat(coverage(reviewCommit("fb4", renamed), CALLERS).status()).isEqualTo(RuleCoverage.UNABLE);
    }

    @Test
    void headTestsCoverChangedMethodsInFallback() throws Exception {
        initUnsynced();
        write("src/test/java/p/STest.java", "package p;\npublic class STest {\n    void t() {\n"
                + "        new S().size();\n    }\n}\n");
        commit("test");
        write("src/main/java/p/S.java", Files.readString(dir.resolve("src/main/java/p/S.java")).replace("return 0;", "return 1;"));
        String head = commit("body edit");
        sync.sync("fb5", dir.toString());

        AnalysisEnvelope e = reviewCommit("fb5", head);

        assertThat(findings(e, UNTESTED)).isEmpty();
        assertThat(coverage(e, UNTESTED).status()).isEqualTo(RuleCoverage.APPLIED);
    }
}
