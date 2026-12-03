package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase;
import io.github.vedmider.dylext.domain.port.out.Embedder;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.11c-semantic-search-mode.md. */
@SpringBootTest(properties = {"dylext.embedder.interval-ms=3600000", "dylext.embedder.batch=100"})
@Import(SemanticSearchFromSpecIT.TopicEmbedderConfig.class)
class SemanticSearchFromSpecIT extends SharedPostgresTestBase {

    /** Three topics: storage, network, arithmetic; a text scores 1 on each topic it mentions. */
    static class TopicEmbedder implements Embedder {
        static final String[][] TOPICS = {{"save", "store", "persist"}, {"send", "http", "fetch"}, {"count", "sum", "add"}};
        volatile boolean down;

        @Override
        public Batch embed(List<String> texts) {
            if (down) {
                throw new IllegalStateException("embedder down");
            }
            List<float[]> out = new ArrayList<>();
            for (String t : texts) {
                String l = t.toLowerCase(Locale.ROOT);
                float[] v = new float[]{0.01f, 0.01f, 0.01f};
                for (int i = 0; i < TOPICS.length; i++) {
                    for (String w : TOPICS[i]) {
                        if (l.contains(w)) {
                            v[i] += 1;
                        }
                    }
                }
                out.add(v);
            }
            return new Batch("topics", 3, out);
        }

        @Override
        public String model() {
            return "topics";
        }

        @Override
        public boolean healthy() {
            return !down;
        }
    }

    @TestConfiguration
    static class TopicEmbedderConfig {
        @Bean
        @Primary
        TopicEmbedder topicEmbedder() {
            return new TopicEmbedder();
        }
    }

    @Autowired IndexUseCase index;
    @Autowired SemanticIndexer indexer;
    @Autowired SemanticSearchUseCase search;
    @Autowired TopicEmbedder embedder;

    private static final String SRC = """
            package p;
            public class Orders {
                public void saveOrder(String id) {}
                public void sendRequest(String url) {}
                public int countItems() { return 0; }
            }
            """;

    private Git indexed(Path dir, String repo) throws Exception {
        Git git = Git.init().setDirectory(dir.toFile()).call();
        Files.writeString(dir.resolve("Orders.java"), SRC);
        git.add().addFilepattern(".").call();
        git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
        index.index(repo, dir.toString());
        return git;
    }

    private void drain() {
        for (int i = 0; i < 50 && indexer.runOnce() > 0; i++) {
            // until every key is embedded
        }
    }

    private static List<String> names(SemanticSearchUseCase.Result r) {
        return r.hits().stream().map(SemanticSearchUseCase.Hit::name).toList();
    }

    @Test
    void semanticModeRanksBySimilarityAtTheCurrentRevision(@TempDir Path dir) throws Exception {
        try (Git ignored = indexed(dir, "ss1")) {
            drain();
        }
        var r = search.search("ss1", "where is data persisted", 3, null, "semantic");

        assertThat(r.mode()).isEqualTo("semantic");
        assertThat(names(r).get(0)).isEqualTo("saveOrder");
        assertThat(r.limitations()).isEmpty();
        assertThat(r.hits().get(0).score()).isGreaterThan(r.hits().get(r.hits().size() - 1).score());
    }

    @Test
    void lexicalModeIsUnchanged(@TempDir Path dir) throws Exception {
        try (Git ignored = indexed(dir, "ss2")) {
            drain();
        }
        var r = search.search("ss2", "countItems", 5, null, "lexical");

        assertThat(r.mode()).isEqualTo("lexical");
        assertThat(names(r)).containsExactly("countItems");
    }

    @Test
    void hybridFusesAndExactNameRanksFirst(@TempDir Path dir) throws Exception {
        try (Git ignored = indexed(dir, "ss3")) {
            drain();
        }
        var r = search.search("ss3", "sendRequest", 3, null, "hybrid");

        assertThat(r.mode()).isEqualTo("hybrid");
        assertThat(names(r).get(0)).isEqualTo("sendRequest");
        assertThat(names(r)).hasSizeGreaterThan(1);
    }

    @Test
    void aRenamedSymbolIsNeverReturned(@TempDir Path dir) throws Exception {
        try (Git git = indexed(dir, "ss4")) {
            drain();
            assertThat(search.search("ss4", "persist", 5, null, "semantic").limitations()).isEmpty();
            Files.writeString(dir.resolve("Orders.java"), SRC.replace("saveOrder", "storeOrder"));
            git.add().addFilepattern(".").call();
            git.commit().setMessage("rename").setAuthor("T", "t@e.com").setSign(false).call();

            var before = search.search("ss4", "persist", 5, null, "semantic");
            assertThat(names(before)).as("old text is still embedded, its symbol is gone").doesNotContain("saveOrder");
            assertThat(before.limitations()).contains("semantic_partial");

            drain();
            assertThat(names(search.search("ss4", "persist", 5, null, "semantic")).get(0)).isEqualTo("storeOrder");
        }
    }

    @Test
    void unreachableEmbedderFallsBackToLexicalWithLimitation(@TempDir Path dir) throws Exception {
        try (Git ignored = indexed(dir, "ss5")) {
            drain();
        }
        embedder.down = true;
        try {
            var r = search.search("ss5", "countItems", 5, null, "semantic");
            assertThat(r.mode()).isEqualTo("lexical");
            assertThat(r.limitations()).contains("semantic_unavailable");
            assertThat(names(r)).contains("countItems");
        } finally {
            embedder.down = false;
        }
    }

    @Test
    void partialEmbeddingIsReported(@TempDir Path dir) throws Exception {
        try (Git ignored = indexed(dir, "ss6")) {
            var r = search.search("ss6", "persist", 5, null, "semantic");

            assertThat(r.limitations()).contains("semantic_partial");
            assertThat(r.embedded()).isZero();
            assertThat(r.total()).isEqualTo(4);
        }
    }
}
