package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.SnapshotEdge;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.5-snapshot-scoped-edges.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SnapshotEdgesFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private SnapshotBackfill backfill;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private List<SnapshotEdge> global(String repo) {
        return jdbc.query("SELECT src_id, dst_name, kind, dst_id, dst_arity, dst_recv, dst_param_types, ambiguous "
                + "FROM edges WHERE repo = ? ORDER BY src_id COLLATE \"C\", dst_name COLLATE \"C\", dst_id COLLATE \"C\", "
                + "kind COLLATE \"C\", dst_arity, dst_recv COLLATE \"C\", dst_param_types COLLATE \"C\", ambiguous", (rs, i) -> new SnapshotEdge(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), (Integer) rs.getObject(5),
                rs.getString(6), rs.getString(7), rs.getBoolean(8)), repo);
    }

    private int sets() {
        return jdbc.queryForObject("SELECT count(DISTINCT set_hash) FROM edge_sets", Integer.class);
    }

    @Test
    void snapshotsFreezeTheResolvedGraphIncludingResolutionChangesOfUnchangedFiles(@TempDir Path dir)
            throws Exception {
        String repo = "snapedge1";
        Files.createDirectories(dir.resolve("p"));
        Files.writeString(dir.resolve("p/Port.java"), "package p;\npublic interface Port { String fetch(String q); }\n");
        Files.writeString(dir.resolve("p/Svc.java"), "package p;\npublic class Svc { private Port port;\n"
                + "  public String answer(String q) { return port.fetch(q); } }\n");
        Files.writeString(dir.resolve("p/Other.java"), "package p;\npublic class Other { public void o() { } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Snapshot s1 = snapshots.latestReady(repo).orElseThrow();
            List<SnapshotEdge> first = snapshots.edges(s1.snapshotId());
            assertThat(first).isEqualTo(global(repo)).isNotEmpty();

            Files.writeString(dir.resolve("p/Impl.java"), "package p;\npublic class Impl implements Port {\n"
                    + "  public String fetch(String q) { return q; } }\n");
            Files.writeString(dir.resolve("p/Other.java"),
                    "package p;\npublic class Other { public void o() { new Svc().answer(\"x\"); } }\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());
            Snapshot s2 = snapshots.latestReady(repo).orElseThrow();

            assertThat(snapshots.edges(s2.snapshotId())).isEqualTo(global(repo));
            assertThat(snapshots.edges(s2.snapshotId())).anyMatch(e -> e.srcId().contains("Other#o()"));
            assertThat(snapshots.edges(s1.snapshotId())).isEqualTo(first)
                    .noneMatch(e -> e.srcId().contains("Other#o()"));
            assertThat(snapshots.edges(s2.snapshotId()).stream().filter(e -> e.srcId().contains("Svc#answer"))
                    .map(SnapshotEdge::dstId).toList()).isNotEqualTo(first.stream()
                    .filter(e -> e.srcId().contains("Svc#answer")).map(SnapshotEdge::dstId).toList());
        }
    }

    @Test
    void anUnchangedFilesEdgeSetIsSharedAndPruneCollectsOnlyUnreferencedSets(@TempDir Path dir) throws Exception {
        String repo = "snapedge2";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { b(); } void b() {} }\n");
        Files.writeString(dir.resolve("C.java"), "public class C { void c() { d(); } void d() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            int afterFirst = sets();
            Files.writeString(dir.resolve("C.java"), "public class C { void c() { d(); d(); } void d() {} void e() { d(); } }\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());

            assertThat(sets() - afterFirst).isEqualTo(1);
            assertThat(snapshots.prune(repo, 1)).isEqualTo(1);
            assertThat(sets()).isEqualTo(afterFirst);
            assertThat(snapshots.edges(snapshots.latestReady(repo).orElseThrow().snapshotId())).isEqualTo(global(repo));
        }
    }

    @Test
    void captureEdgesIsGuardedAndIdempotentAndBackfillCapturesEdges() {
        String repo = "snapedge3-" + UUID.randomUUID();
        String src = repo + ":A.java:A#a()";
        jdbc.update("INSERT INTO symbols (id, repo, file_path, language, kind, name, symbol_path, start_line, end_line,"
                + " content_hash) VALUES (?,?,?,?,?,?,?,?,?,?)", src, repo, "A.java", "java", "METHOD", "a", "A#a()",
                1, 1, "h");
        jdbc.update("INSERT INTO edges (repo, src_id, dst_name, kind) VALUES (?,?,?,?)", repo, src, "zzz", "calls");
        Snapshot s = snapshots.begin(repo, "aaa111", null);
        snapshots.captureEdges(s.snapshotId());
        snapshots.captureEdges(s.snapshotId());
        assertThat(snapshots.edges(s.snapshotId())).hasSize(1);
        snapshots.markReady(s.snapshotId());
        assertThatThrownBy(() -> snapshots.captureEdges(s.snapshotId())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> snapshots.captureEdges("no-such")).isInstanceOf(NoSuchElementException.class);

        String other = "snapedge4-" + UUID.randomUUID();
        String osrc = other + ":A.java:A#a()";
        jdbc.update("INSERT INTO symbols (id, repo, file_path, language, kind, name, symbol_path, start_line, end_line,"
                + " content_hash) VALUES (?,?,?,?,?,?,?,?,?,?)", osrc, other, "A.java", "java", "METHOD", "a", "A#a()",
                1, 1, "h");
        jdbc.update("INSERT INTO edges (repo, src_id, dst_name, kind) VALUES (?,?,?,?)", other, osrc, "yyy", "calls");
        jdbc.update("INSERT INTO repo_state (repo, root, git_cursor) VALUES (?,?,?)", other, "/e", "abc444");
        backfill.run();
        assertThat(snapshots.edges(snapshots.latestReady(other).orElseThrow().snapshotId()))
                .extracting(SnapshotEdge::dstName).containsExactly("yyy");
    }
}
