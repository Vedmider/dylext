package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.PrepareContextUseCase;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.11d-prepare-hybrid-targets.md. */
@SpringBootTest(properties = {"dylext.embedder.interval-ms=3600000", "dylext.embedder.batch=100"})
@Import(SemanticSearchFromSpecIT.TopicEmbedderConfig.class)
class PrepareSemanticFromSpecIT extends SharedPostgresTestBase {

    @Autowired IndexUseCase index;
    @Autowired SemanticIndexer indexer;
    @Autowired PrepareContextUseCase prepare;
    @Autowired SemanticSearchFromSpecIT.TopicEmbedder embedder;

    private void indexed(Path dir, String repo) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            Files.writeString(dir.resolve("Orders.java"), """
                    package p;
                    public class Orders {
                        public void saveOrder(String id) {}
                        public void sendRequest(String url) {}
                        public int countItems() { return 0; }
                    }
                    """);
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
        }
        index.index(repo, dir.toString());
    }

    @SuppressWarnings("unchecked")
    private static List<String> targetNames(AnalysisEnvelope env) throws Exception {
        Object payload = env.payload();
        var targets = (List<io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest>)
                payload.getClass().getMethod("targets").invoke(payload);
        return targets.stream().map(io.github.vedmider.dylext.domain.port.in.RetrieveUseCase.SymbolDigest::name).toList();
    }

    @Test
    void targetsUseHybridSearch(@TempDir Path dir) throws Exception {
        indexed(dir, "ps1");
        for (int i = 0; i < 10 && indexer.runOnce() > 0; i++) {
            // embed everything
        }

        AnalysisEnvelope env = prepare.prepare("ps1", "make the data persisted", 2, 0, Verbosity.COMPACT);

        assertThat(targetNames(env)).first().isEqualTo("saveOrder");
        assertThat(env.limitations()).noneMatch(l -> l.wire().startsWith("semantic"));
    }

    @Test
    void productionCodeRanksBeforeTestsThatMatchAsWell(@TempDir Path dir) throws Exception {
        indexed(dir, "ps3");
        Files.createDirectories(dir.resolve("src/test/java/p"));
        Files.writeString(dir.resolve("src/test/java/p/OrdersTest.java"),
                "package p;\npublic class OrdersTest {\n    public void savesAndPersistsAndStores() {}\n}\n");
        index.index("ps3", dir.toString());
        for (int i = 0; i < 10 && indexer.runOnce() > 0; i++) {
            // embed everything
        }

        assertThat(targetNames(prepare.prepare("ps3", "persist and store the data", 3, 0, Verbosity.COMPACT)))
                .first().isEqualTo("saveOrder");
    }

    @Test
    void anEmbedderErrorKeepsTheLexicalTargets(@TempDir Path dir) throws Exception {
        indexed(dir, "ps2");
        embedder.down = true;
        try {
            AnalysisEnvelope env = prepare.prepare("ps2", "countItems", 2, 0, Verbosity.COMPACT);
            assertThat(targetNames(env)).first().isEqualTo("countItems");
            assertThat(env.limitations()).noneMatch(l -> l.wire().startsWith("semantic"));
        } finally {
            embedder.down = false;
        }
    }
}
