package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.out.Embedder;
import io.github.vedmider.dylext.domain.port.out.EmbeddingStore;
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
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.11b-background-symbol-embeddings.md. */
@SpringBootTest(properties = {"dylext.embedder.interval-ms=3600000", "dylext.embedder.batch=2"})
@Import(SemanticIndexFromSpecIT.FakeEmbedderConfig.class)
class SemanticIndexFromSpecIT extends SharedPostgresTestBase {

    static class FakeEmbedder implements Embedder {
        final List<String> embedded = new CopyOnWriteArrayList<>();
        volatile String model = "m1";
        volatile boolean down;

        @Override
        public Batch embed(List<String> texts) {
            if (down) {
                throw new IllegalStateException("embedder down");
            }
            embedded.addAll(texts);
            List<float[]> vectors = new ArrayList<>();
            for (String t : texts) {
                float[] v = new float[4];
                for (int i = 0; i < t.length(); i++) {
                    v[i % 4] += t.charAt(i) / 1000f;
                }
                vectors.add(v);
            }
            return new Batch(model, 4, vectors);
        }

        @Override
        public String model() {
            return model;
        }

        @Override
        public boolean healthy() {
            return !down;
        }
    }

    @TestConfiguration
    static class FakeEmbedderConfig {
        @Bean
        @Primary
        FakeEmbedder fakeEmbedder() {
            return new FakeEmbedder();
        }
    }

    @Autowired IndexUseCase index;
    @Autowired SemanticIndexer indexer;
    @Autowired EmbeddingStore embeddings;
    @Autowired FakeEmbedder fake;

    private void drain() {
        for (int i = 0; i < 200 && indexer.runOnce() > 0; i++) {
            // keep embedding batches until nothing is missing
        }
    }

    private static Git repo(Path dir, String src) throws Exception {
        Git git = Git.init().setDirectory(dir.toFile()).call();
        Files.writeString(dir.resolve("Svc.java"), src);
        git.add().addFilepattern(".").call();
        git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
        return git;
    }

    private static final String SRC = """
            package p;
            public class Svc {
                private int helper(int x) { return x; }
                public void run(String job) {}
                public int count() { return 1; }
            }
            """;

    @Test
    void indexingEmbedsEverySymbolInTheBackground(@TempDir Path dir) throws Exception {
        try (Git ignored = repo(dir, SRC)) {
            index.index("sem1", dir.toString());
        }
        assertThat(fake.embedded).as("indexing never waits for embeddings").isEmpty();

        drain();

        assertThat(embeddings.progress("sem1", "m1")).isEqualTo(new EmbeddingStore.Progress(4, 4));
    }

    @Test
    void typesAndPublicMethodsAreEmbeddedFirst(@TempDir Path dir) throws Exception {
        try (Git ignored = repo(dir, SRC)) {
            index.index("sem2", dir.toString());
        }
        indexer.runOnce();
        indexer.runOnce();

        assertThat(fake.embedded).hasSize(4);
        assertThat(fake.embedded.subList(0, 3)).noneMatch(t -> t.contains("helper"));
        assertThat(fake.embedded.get(0)).startsWith("class ");
    }

    @Test
    void onlyChangedSymbolVersionsAreReEmbedded(@TempDir Path dir) throws Exception {
        try (Git git = repo(dir, SRC)) {
            index.index("sem3", dir.toString());
            drain();
            fake.embedded.clear();

            Files.writeString(dir.resolve("Svc.java"), SRC.replace("public int count() { return 1; }",
                    "public int count(boolean all) { return all ? 2 : 1; }")
                    .replace("public void run(String job) {}", "public void run(String job) { helper(1); }"));
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c2").setAuthor("T", "t@e.com").setSign(false).call();
            index.index("sem3", dir.toString());
        }
        drain();

        assertThat(fake.embedded).hasSize(1).allMatch(t -> t.contains("count(boolean all)"));
        assertThat(embeddings.progress("sem3", "m1")).isEqualTo(new EmbeddingStore.Progress(4, 4));
    }

    @Test
    void aSearchedRepoIsEmbeddedBeforeOtherRepos(@TempDir Path a, @TempDir Path b) throws Exception {
        try (Git ga = repo(a, SRC); Git gb = repo(b, SRC.replace("Svc", "Billing"))) {
            index.index("sem6a", a.toString());
            index.index("sem6b", b.toString());
        }
        indexer.want("sem6b");
        indexer.runOnce();

        assertThat(fake.embedded).hasSize(2).noneMatch(t -> t.startsWith("class svc"));
        assertThat(embeddings.progress("sem6b", "m1").embedded()).isEqualTo(2);
    }

    @Test
    void aModelChangeNeverMixesVectors(@TempDir Path dir) throws Exception {
        try (Git ignored = repo(dir, SRC)) {
            index.index("sem4", dir.toString());
        }
        drain();
        fake.model = "m2";
        fake.embedded.clear();

        drain();
        indexer.collectGarbage();

        assertThat(fake.embedded).hasSize(4);
        assertThat(embeddings.progress("sem4", "m2")).isEqualTo(new EmbeddingStore.Progress(4, 4));
        assertThat(embeddings.progress("sem4", "m1").embedded()).as("old model rows are dropped").isZero();
    }

    @Test
    void anUnreachableEmbedderSavesNothingAndResumes(@TempDir Path dir) throws Exception {
        try (Git ignored = repo(dir, SRC)) {
            index.index("sem5", dir.toString());
        }
        fake.down = true;
        assertThat(indexer.runOnce()).isZero();
        assertThat(embeddings.progress("sem5", "m1").embedded()).isZero();

        fake.down = false;
        drain();
        assertThat(embeddings.progress("sem5", "m1")).isEqualTo(new EmbeddingStore.Progress(4, 4));
    }
}
