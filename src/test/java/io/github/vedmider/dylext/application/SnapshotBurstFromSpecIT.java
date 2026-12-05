package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** S5.31 UC-G31.3: a commit burst leaves no FAILED snapshots; captures overtaken by a newer commit are dropped. */
@SpringBootTest(properties = {"dylext.snapshots.async=true", "dylext.snapshots.keep=60"})
class SnapshotBurstFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void tenCommitsInABurstEndWithTheHeadReadyAndNothingFailed(@TempDir Path dir) throws Exception {
        for (int i = 0; i < 40; i++) {
            Files.writeString(dir.resolve("C" + i + ".java"), "public class C" + i + " { public int a() { return 0; } }\n");
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        String head;
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c0").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("burst", dir.toString());
            List<Future<?>> syncs = new ArrayList<>();
            for (int k = 1; k <= 10; k++) {
                Files.writeString(dir.resolve("C" + k + ".java"), "public class C" + k + " { public int a() { return "
                        + k + "; } }\n");
                git.add().addFilepattern(".").call();
                git.commit().setMessage("c" + k).setAuthor("T", "t@e.com").setSign(false).call();
                sync.sync("burst", dir.toString());   // returns before its snapshot is published (async)
            }
            for (Future<?> f : syncs) {
                f.get();
            }
            head = git.getRepository().resolve("HEAD").getName();
        } finally {
            pool.shutdown();
        }
        long deadline = System.currentTimeMillis() + 20_000;
        while (System.currentTimeMillis() < deadline && jdbc.queryForObject(
                "SELECT count(*) FROM snapshots WHERE repo = 'burst' AND status = 'BUILDING'", Integer.class) > 0) {
            Thread.sleep(100);
        }
        Map<String, Object> latest = jdbc.queryForMap("SELECT base_revision, status FROM snapshots WHERE repo = 'burst' "
                + "AND status = 'READY' ORDER BY created_at DESC LIMIT 1");
        assertThat(latest.get("base_revision")).isEqualTo(head);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM snapshots WHERE repo = 'burst' AND status = 'FAILED'",
                Integer.class)).isZero();
    }
}
