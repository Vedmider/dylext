package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S1.19-parser-unreachable-limitation.md. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.parsers.python=http://127.0.0.1:9"})
class ParserUnreachableLimitationFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private AnalyzeImpactUseCase analyze;

    private void repo(Path dir, String name, boolean withPython) throws Exception {
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("C.java"), "public class C { void c() { new T().hot(); } }\n");
        if (withPython) {
            Files.writeString(dir.resolve("tool.py"), "def run():\n    return 1\n");
        }
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(name, dir.toString());
        }
    }

    @Test
    void aRepoWithFilesOfAnUnreachableParserSaysSoOnWorkflowAnswersAndAJavaOnlyRepoDoesNot(
            @TempDir Path mixed, @TempDir Path javaOnly) throws Exception {
        repo(mixed, "pu1", true);
        repo(javaOnly, "pu2", false);

        assertThat(analyze.analyze("pu1:T.java:T#hot()", 20, 0, Verbosity.COMPACT).limitations())
                .contains(Limitation.PARSER_UNREACHABLE);
        assertThat(analyze.analyze("pu2:T.java:T#hot()", 20, 0, Verbosity.COMPACT).limitations())
                .doesNotContain(Limitation.PARSER_UNREACHABLE);
    }
}
