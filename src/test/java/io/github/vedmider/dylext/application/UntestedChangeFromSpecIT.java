package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Finding;
import io.github.vedmider.dylext.domain.analysis.ReviewChangePayload;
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

/** Authored from specs/S5.3-untested-change-per-symbol.md (UC-G3.1, G3.2, G3.4, G3.6, G3.7). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class UntestedChangeFromSpecIT extends SharedPostgresTestBase {

    private static final String RULE = "dylext.untested_change";
    private static final String T = "package p;\npublic class T {\n    public void hot() {\n        int a = 1;\n    }\n"
            + "    public void cold() {\n        int b = 1;\n    }\n}\n";
    private static final String OTHER = "package p;\npublic class OtherTest {\n    void t() {\n        int x = 1;\n    }\n}\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private ReviewChangeUseCase review;

    @TempDir
    Path dir;

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    private void init(String repo) throws Exception {
        Git.init().setDirectory(dir.toFile()).call().close();
        write("src/main/java/p/T.java", T);
        write("src/test/java/p/OtherTest.java", OTHER);
        write("src/main/java/contest/Foo.java", "package contest;\npublic class Foo {\n    public void f() {\n"
                + "        int c = 1;\n    }\n}\n");
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync(repo, dir.toString());
    }

    private List<Finding> untested(String repo) {
        AnalysisEnvelope e = review.review(repo, null, null, List.of(), List.of(), 0);
        return ((ReviewChangePayload) e.payload()).findings().stream().filter(f -> f.ruleId().equals(RULE)).toList();
    }

    private static List<String> names(List<Finding> fs) {
        return fs.stream().map(f -> f.symbolId().substring(f.symbolId().lastIndexOf('#') + 1)).sorted().toList();
    }

    @Test
    void anUnrelatedTestChangeDoesNotCoverAChangedMethod() throws Exception {
        init("ut1");
        write("src/main/java/p/T.java", T.replace("int a = 1;", "int a = 2;"));
        write("src/test/java/p/OtherTest.java", OTHER.replace("int x = 1;", "int x = 2;"));

        assertThat(names(untested("ut1"))).containsExactly("hot()");
    }

    @Test
    void aChangedTestThatCallsTheMethodCoversIt() throws Exception {
        init("ut2");
        write("src/main/java/p/T.java", T.replace("int a = 1;", "int a = 2;"));
        write("src/test/java/p/TTest.java", "package p;\npublic class TTest {\n    void t() {\n        new T().hot();\n    }\n}\n");

        assertThat(untested("ut2")).isEmpty();
        ReviewChangePayload p = (ReviewChangePayload) review.review("ut2", null, null, List.of(), List.of(), 0).payload();
        assertThat(p.ruleCoverage()).as("coverage of the untested rule names why it found nothing")
                .anySatisfy(c -> {
                    assertThat(c.ruleId()).isEqualTo(RULE);
                    assertThat(c.reason()).isEqualTo("covered_by_changed_test");
                });
    }

    @Test
    void aChangedFieldIsNotAnUntestedChange() throws Exception {
        init("ut10");
        write("src/main/java/p/T.java", T.replace("public class T {\n", "public class T {\n    int limit = 5;\n"));
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("field").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync("ut10", dir.toString());
        write("src/main/java/p/T.java", T.replace("public class T {\n", "public class T {\n    int limit = 6;\n"));

        assertThat(untested("ut10")).isEmpty();
    }

    @Test
    void anUntestedChangedConstructorIsReported() throws Exception {
        init("ut9");
        write("src/main/java/p/T.java", T.replace("public class T {\n", "public class T {\n    public T() {\n"
                + "        int k = 2;\n    }\n"));
        try (Git git = Git.open(dir.toFile())) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("ctor").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync("ut9", dir.toString());
        write("src/main/java/p/T.java", T.replace("public class T {\n", "public class T {\n    public T() {\n"
                + "        int k = 3;\n    }\n"));

        assertThat(names(untested("ut9"))).containsExactly("T()");
    }

    @Test
    void onlyTheUncoveredMethodIsReported() throws Exception {
        init("ut3");
        write("src/main/java/p/T.java", T.replace("int a = 1;", "int a = 2;").replace("int b = 1;", "int b = 2;"));
        write("src/test/java/p/TTest.java", "package p;\npublic class TTest {\n    void t() {\n        new T().hot();\n    }\n}\n");

        assertThat(names(untested("ut3"))).containsExactly("cold()");
    }

    @Test
    void codeUnderADirectoryNamedLikeTestIsChecked() throws Exception {
        init("ut4");
        write("src/main/java/contest/Foo.java", "package contest;\npublic class Foo {\n    public void f() {\n"
                + "        int c = 2;\n    }\n}\n");

        assertThat(names(untested("ut4"))).containsExactly("f()");
    }

    @Test
    void anAddedUntestedMethodIsLowSeverity() throws Exception {
        init("ut5");
        write("src/main/java/p/T.java", T.replace("}\n}\n", "}\n    public void warm() {\n        int w = 1;\n    }\n}\n"));

        List<Finding> fs = untested("ut5");
        assertThat(names(fs)).containsExactly("warm()");
        assertThat(fs.get(0).severity()).isEqualTo("low");
    }
}
