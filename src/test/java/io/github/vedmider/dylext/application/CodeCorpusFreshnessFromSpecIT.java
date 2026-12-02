package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase;
import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase.Check;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.1-code-corpus-freshness.md (UC-G1.1, UC-G1.2). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class CodeCorpusFreshnessFromSpecIT extends SharedPostgresTestBase {

    private static final String OLD = "fr1:Store.java:Store#count()";
    private static final String NEW = "fr1:Store.java:Store#total()";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private CodeCorpusUseCase corpus;

    @TempDir
    Path dir;

    private String renameAfterIndexing(Git git) throws Exception {
        Files.writeString(dir.resolve("Store.java"), "public class Store { public int count() { return 1; } }\n");
        git.add().addFilepattern(".").call();
        git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
        sync.sync("fr1", dir.toString());
        Files.writeString(dir.resolve("Store.java"), "public class Store { public int total() { return 1; } }\n");
        git.add().addFilepattern(".").call();
        RevCommit two = git.commit().setMessage("rename").setAuthor("T", "t@e.com").setSign(false).call();
        return two.getName();
    }

    @Test
    void verifyAfterACommitSeesTheNewHeadWithoutAnyOtherRead() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            String head = renameAfterIndexing(git);

            CodeCorpusUseCase.Verified v = corpus.verify(List.of(OLD, NEW));

            assertThat(v.symbols()).extracting(Check::exists).as("old gone, new present").containsExactly(false, true);
            assertThat(v.revision()).isEqualTo(head);
            assertThat(v.stalenessStatus()).isEqualTo("fresh");
        }
    }

    @Test
    void corpusAfterACommitListsTheRenamedSymbol() throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            String head = renameAfterIndexing(git);

            CodeCorpusUseCase.Page page = corpus.corpus("fr1", 0, 0);

            assertThat(page.items()).extracting(CodeCorpusUseCase.Item::symbolId).contains(NEW).doesNotContain(OLD);
            assertThat(page.revision()).isEqualTo(head);
            assertThat(page.stalenessStatus()).isEqualTo("fresh");
        }
    }
}
