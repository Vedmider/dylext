package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SemanticSearchUseCase;
import io.github.vedmider.dylext.domain.port.out.EmbeddingStore;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.11e-ann-index.md (F-063). */
@SpringBootTest(properties = {"dylext.embedder.interval-ms=3600000", "dylext.embedder.batch=200"})
@Import(SemanticSearchFromSpecIT.TopicEmbedderConfig.class)
class AnnIndexFromSpecIT extends SharedPostgresTestBase {

    @Autowired IndexUseCase index;
    @Autowired SemanticIndexer indexer;
    @Autowired SemanticSearchUseCase search;
    @Autowired EmbeddingStore embeddings;
    @Autowired JdbcTemplate jdbc;

    @Test
    void anIdleWorkerBuildsAnApproximateIndexAndSearchAgreesWithTheExactScan(@TempDir Path dir) throws Exception {
        Assumptions.assumeFalse(SQLITE, "SQLite scans its int8 vectors; no ANN index");
        StringBuilder src = new StringBuilder("package p;\npublic class Many {\n");
        for (int i = 0; i < 60; i++) {
            src.append("    public void ").append(i % 3 == 0 ? "persist" : i % 3 == 1 ? "fetch" : "sum").append(i)
                    .append("() {}\n");
        }
        Files.writeString(dir.resolve("Many.java"), src.append("}\n").toString());
        index.index("ann1", dir.toString());
        for (int i = 0; i < 5 && indexer.runOnce() > 0; i++) {
            // embed everything
        }
        var exact = search.search("ann1", "persist the data", 5, null, "semantic");

        indexer.collectGarbage();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM pg_indexes WHERE tablename = 'symbol_embeddings' "
                + "AND indexdef ILIKE '%hnsw%' AND indexdef LIKE '%topics%'", Integer.class)).isEqualTo(1);
        var approx = search.search("ann1", "persist the data", 5, null, "semantic");
        assertThat(approx.hits()).hasSize(5).allMatch(h -> h.name().startsWith("persist"));
        assertThat(approx.hits().get(0).score()).isEqualTo(exact.hits().get(0).score());
    }
}
