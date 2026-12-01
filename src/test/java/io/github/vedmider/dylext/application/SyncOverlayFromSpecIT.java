package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.in.AnalyzeImpactUseCase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.9-dirty-overlay.md, not from any implementation. */
@Testcontainers
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.sync.worktree-overlay=true",
        "dylext.freshness.worktree-interval=0", "dylext.snapshots.read=shadow"})
class SyncOverlayFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @MockitoSpyBean
    private IndexUseCase index;
    @Autowired
    private DigestStore digests;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private FreshnessGate freshness;
    @Autowired
    private AnalyzeImpactUseCase analyze;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private boolean has(String repo, String name) {
        return digests.searchSymbols(repo, name, 50).stream().anyMatch(s -> s.name().equals(name));
    }

    private List<Map<String, Object>> ready(String repo) {
        return jdbc.queryForList("SELECT snapshot_id, base_revision, worktree_fingerprint FROM snapshots "
                + "WHERE repo = ? AND status = 'READY' ORDER BY created_at", repo);
    }

    @Test
    void uncommittedEditsAreIndexedIncrementallyAndRevertsAndDeletesUndoThem(@TempDir Path dir) throws Exception {
        String repo = "overlay1";
        Files.writeString(dir.resolve("A.java"), "public class A { void a() {} }\n");
        Files.writeString(dir.resolve("B.java"), "public class B { void b() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            clearInvocations(index);

            Files.writeString(dir.resolve("A.java"), "public class A { void a() {} void dirtyOne() {} }\n");
            sync.sync(repo, dir.toString());
            assertThat(has(repo, "dirtyOne")).isTrue();
            verify(index).indexFile(eq(repo), anyString(), eq("A.java"));
            verify(index, never()).indexFile(eq(repo), anyString(), eq("B.java"));
            verify(index, never()).index(eq(repo), anyString());

            git.checkout().addPath("A.java").call();
            sync.sync(repo, dir.toString());
            assertThat(has(repo, "dirtyOne")).isFalse();
            assertThat(jdbc.queryForObject("SELECT worktree_fingerprint FROM repo_state WHERE repo = ?", String.class,
                    repo)).isNull();

            Files.writeString(dir.resolve("New.java"), "public class New { void untrackedOne() {} }\n");
            sync.sync(repo, dir.toString());
            assertThat(has(repo, "untrackedOne")).isTrue();
            Files.delete(dir.resolve("New.java"));
            sync.sync(repo, dir.toString());
            assertThat(has(repo, "untrackedOne")).isFalse();
        }
    }

    @Test
    void twoDirtyStatesAtOneHeadAreTwoIncrementalSnapshotsEqualToAFullCapture(@TempDir Path dir) throws Exception {
        String repo = "overlay2";
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Files.writeString(dir.resolve("B.java"), "public class B { void b() { new T().hot(); } }\n");
            sync.sync(repo, dir.toString());
            Files.writeString(dir.resolve("B.java"), "public class B { void b() { new T().hot(); } void c() {} }\n");
            sync.sync(repo, dir.toString());

            List<Map<String, Object>> rows = ready(repo);
            assertThat(rows).hasSize(3);
            assertThat(rows.get(0).get("base_revision")).isEqualTo(rows.get(2).get("base_revision"));
            assertThat(rows.get(1).get("worktree_fingerprint")).isNotEqualTo(rows.get(2).get("worktree_fingerprint"))
                    .isNotEqualTo("");
            String latest = (String) rows.get(2).get("snapshot_id");
            Snapshot full = snapshots.begin(repo, "full-compare", null);
            snapshots.captureFiles(full.snapshotId());
            snapshots.captureSymbols(full.snapshotId());
            snapshots.captureEdges(full.snapshotId());
            assertThat(snapshots.symbols(latest)).isEqualTo(snapshots.symbols(full.snapshotId()));
            assertThat(snapshots.edges(latest)).isEqualTo(snapshots.edges(full.snapshotId()));
            assertThat(snapshots.files(latest).stream().map(f -> f.repoPath() + f.contentHash()).toList()).isEqualTo(
                    snapshots.files(full.snapshotId()).stream().map(f -> f.repoPath() + f.contentHash()).toList());
        }
    }

    @Test
    void freshnessOnReadPicksUpAnUncommittedEditAndShadowParityMatchesOnADirtyRepo(@TempDir Path dir)
            throws Exception {
        String repo = "overlay3";
        Files.writeString(dir.resolve("T.java"), "public class T { public void hot() {} }\n");
        Files.writeString(dir.resolve("A.java"), "public class A { void a() { new T().hot(); } }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Files.writeString(dir.resolve("B.java"), "public class B { void viaRead() { new T().hot(); } }\n");

            freshness.ensureFresh(repo);

            assertThat(has(repo, "viaRead")).isTrue();
            Symbol hot = digests.symbolsInFile(repo, "T.java").stream().filter(s -> s.name().equals("hot"))
                    .findFirst().orElseThrow();
            analyze.analyze(hot.id(), 20, 0, Verbosity.COMPACT);
            String outcome = null;
            for (int i = 0; i < 100 && outcome == null; i++) {
                List<String> o = jdbc.queryForList("SELECT outcome FROM snapshot_parity WHERE symbol_id = ?",
                        String.class, hot.id());
                outcome = o.isEmpty() ? null : o.get(0);
                Thread.sleep(50);
            }
            assertThat(outcome).isEqualTo("match");
        }
    }
}
