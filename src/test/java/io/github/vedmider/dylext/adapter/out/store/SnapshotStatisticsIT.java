package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** F-047: a just-published snapshot is unknown to the planner (est. 1 row) -> nested-loop plans ~7x slower. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SnapshotStatisticsIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void publishingASnapshotRefreshesThePlannerStatisticsOfItsMembershipTables(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(SQLITE, "reads the Postgres planner's EXPLAIN output");
        String repo = "stats1";
        for (int i = 0; i < 40; i++) {
            Files.writeString(dir.resolve("C" + i + ".java"), "public class C" + i + " { void m() { new T().hot(); } }\n");
        }
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync(repo, dir.toString());
        }
        String sid = snapshots.latestReady(repo).orElseThrow().snapshotId();

        String plan = String.join("\n", jdbc.queryForList(
                "EXPLAIN SELECT * FROM snapshot_edge_files WHERE snapshot_id = ?", String.class, sid));
        Matcher m = Pattern.compile("rows=(\\d+)").matcher(plan);
        assertThat(m.find()).as(plan).isTrue();
        assertThat(Integer.parseInt(m.group(1))).as("planner row estimate for the new snapshot: " + plan)
                .isGreaterThan(10);
    }

    @Test
    void laterPublishesOfARepoReuseItsStatisticsUntilTheAnalyzeInterval(@TempDir Path dir) throws Exception {
        org.junit.jupiter.api.Assumptions.assumeFalse(SQLITE, "ANALYZE throttling is Postgres only");
        PgSnapshotStore store = (PgSnapshotStore) org.springframework.test.util.AopTestUtils.getTargetObject(snapshots);
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("stats2", dir.toString());
            long afterFirst = store.analyzeRuns();
            for (int i = 0; i < 5; i++) {
                Files.writeString(dir.resolve("T.java"), "public class T { public void hot" + i + "() {} }\n");
                git.add().addFilepattern(".").call();
                git.commit().setMessage("c" + i).setAuthor("T", "t@e.com").setSign(false).call();
                sync.sync("stats2", dir.toString());
            }
            assertThat(store.analyzeRuns()).as("5 more publishes, interval 20").isEqualTo(afterFirst);
        }
    }
}
