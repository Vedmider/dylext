package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.model.FileRow;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeSet;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S5.35b UC-G35.4: every READY snapshot equals a fresh full capture of its revision. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.snapshots.keep=60"})
class SnapshotStressFromSpecIT extends SharedPostgresTestBase {

    private static final int COMMITS = 50;

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private JdbcTemplate jdbc;

    private static void write(Path root, String rel, String text) throws Exception {
        Files.createDirectories(root.resolve(rel).getParent());
        Files.writeString(root.resolve(rel), text);
    }

    private static void mutate(Path root, Random rnd, int step) throws Exception {
        int file = rnd.nextInt(6);
        switch (rnd.nextInt(4)) {
            case 0 -> write(root, "p/C" + file + ".java", "package p;\npublic class C" + file + " { public void m"
                    + step + "() { new T().hot" + rnd.nextInt(3) + "(); } }\n");
            case 1 -> write(root, "p/T.java", "package p;\npublic class T { public void hot0() {} public void hot1() {}"
                    + " public void hot" + (2 + rnd.nextInt(2)) + "() {} }\n");
            case 2 -> Files.deleteIfExists(root.resolve("p/C" + file + ".java"));
            default -> write(root, "docs/N" + file + ".md", "# note " + step + "\n");
        }
    }

    /** Content of a snapshot without the repo name, comparable across repos. */
    private List<String> content(String repo, String snapshotId) {
        TreeSet<String> out = new TreeSet<>();
        for (FileRow f : snapshots.files(snapshotId)) {
            out.add("F " + f.repoPath() + " " + f.kind() + " " + f.parseStatus());
        }
        snapshots.symbols(snapshotId).forEach(s -> out.add("S " + s.filePath() + " " + s.symbolPath() + " "
                + s.signature() + " " + s.startLine() + "-" + s.endLine()));
        snapshots.edges(snapshotId).forEach(e -> out.add("E " + e.srcId().replace(repo + ":", "") + " " + e.dstName()
                + " " + e.kind() + " " + (e.dstId() == null ? "-" : e.dstId().replace(repo + ":", ""))));
        return new ArrayList<>(out);
    }

    @Test
    void interleavedCommitsSyncsAndCapturesLeaveEveryReadySnapshotEqualToAFreshCapture(@TempDir Path dir)
            throws Exception {
        Path root = Files.createDirectories(dir.resolve("repo"));
        write(root, "p/T.java", "package p;\npublic class T { public void hot0() {} public void hot1() {} }\n");
        write(root, "p/C0.java", "package p;\npublic class C0 { public void m() { new T().hot0(); } }\n");
        Random rnd = new Random(35);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Git git = Git.init().setDirectory(root.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c0").setAuthor("T", "t@e.com").setSign(false).call();
            sync.sync("st", root.toString());
            for (int i = 1; i <= COMMITS; i++) {
                mutate(root, rnd, i);
                git.add().addFilepattern(".").call();
                git.add().setUpdate(true).addFilepattern(".").call();
                git.commit().setMessage("c" + i).setAuthor("T", "t@e.com").setSign(false).call();
                CyclicBarrier both = new CyclicBarrier(Integer.getInteger("stress.syncs", 2));
                List<Future<?>> syncs = new ArrayList<>();
                for (int t = 0; t < Integer.getInteger("stress.syncs", 2); t++) {
                    syncs.add(pool.submit(() -> {
                        both.await();
                        return sync.sync("st", root.toString());
                    }));
                }
                for (Future<?> f : syncs) {
                    f.get();
                }
            }
        } finally {
            pool.shutdown();
        }

        List<Snapshot> ready = jdbc.query("SELECT snapshot_id, base_revision FROM snapshots WHERE repo = 'st' "
                + "AND status = 'READY' ORDER BY created_at", (rs, i) -> snapshots.find(rs.getString(1)).orElseThrow());
        assertThat(ready).hasSizeGreaterThan(10);
        int checked = 0;
        for (Snapshot s : ready) {
            if (!snapshots.isComplete(s.snapshotId())) {
                continue;
            }
            Path copy = dir.resolve("ref" + checked);
            try (Git clone = Git.cloneRepository().setURI(root.toUri().toString()).setDirectory(copy.toFile()).call()) {
                clone.checkout().setName(s.baseRevision()).call();
            }
            String ref = "stref" + checked;
            sync.sync(ref, copy.toString());
            String refSnapshot = snapshots.latestReady(ref).orElseThrow().snapshotId();
            assertThat(content("st", s.snapshotId())).as("snapshot at " + s.baseRevision())
                    .isEqualTo(content(ref, refSnapshot));
            checked++;
        }
        assertThat(checked).isGreaterThan(10);
    }
}
