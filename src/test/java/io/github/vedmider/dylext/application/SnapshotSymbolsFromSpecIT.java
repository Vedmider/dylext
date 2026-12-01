package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.SnapshotSymbol;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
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

/** Authored from specs/S2.4-snapshot-scoped-symbols.md, not from any implementation. */
@Testcontainers
@SpringBootTest
class SnapshotSymbolsFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private DigestStore digests;
    @Autowired
    private SnapshotBackfill backfill;
    @Autowired
    private JdbcTemplate jdbc;

    private static void commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
    }

    private List<String> signatures(String snapshotId) {
        return snapshots.symbols(snapshotId).stream().filter(s -> !s.symbolPath().equals("<module>"))
                .map(SnapshotSymbol::signature).sorted().toList();
    }

    private int versions(String repo) {
        return jdbc.queryForObject("SELECT count(*) FROM symbol_versions WHERE repo = ?", Integer.class, repo);
    }

    @Test
    void aSnapshotMatchesTheGlobalStateAndStaysFrozenWhileLaterSnapshotsChange(@TempDir Path dir) throws Exception {
        String repo = "snapsym1";
        Files.writeString(dir.resolve("A.java"), "public class A { public void keep() {} public void gone() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            Snapshot s1 = snapshots.latestReady(repo).orElseThrow();

            List<Symbol> global = digests.symbolsInFile(repo, "A.java");
            assertThat(snapshots.symbols(s1.snapshotId())).extracting(SnapshotSymbol::id)
                    .containsExactlyInAnyOrderElementsOf(global.stream().map(Symbol::id).toList());
            SnapshotSymbol keep = snapshots.symbols(s1.snapshotId()).stream()
                    .filter(s -> s.name().equals("keep")).findFirst().orElseThrow();
            Symbol keepGlobal = global.stream().filter(s -> s.name().equals("keep")).findFirst().orElseThrow();
            assertThat(keep.signature()).isEqualTo(keepGlobal.signature());
            assertThat(keep.contentHash()).isEqualTo(keepGlobal.contentHash());
            assertThat(keep.skeletonText()).isNotBlank();
            List<SnapshotSymbol> frozen = snapshots.symbols(s1.snapshotId());
            int versionsAfterFirst = versions(repo);

            Files.writeString(dir.resolve("A.java"),
                    "public class A { public void keep(int x) {} public void added() {} }\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());
            Snapshot s2 = snapshots.latestReady(repo).orElseThrow();

            assertThat(s2.snapshotId()).isNotEqualTo(s1.snapshotId());
            assertThat(signatures(s2.snapshotId())).anyMatch(s -> s.contains("added"))
                    .anyMatch(s -> s.contains("int x")).noneMatch(s -> s.contains("gone"));
            assertThat(snapshots.symbols(s1.snapshotId())).isEqualTo(frozen);
            assertThat(signatures(s1.snapshotId())).anyMatch(s -> s.contains("gone"));
            assertThat(versions(repo)).isGreaterThan(versionsAfterFirst);
        }
    }

    @Test
    void anUnchangedSymbolIsStoredOnceAcrossSnapshots(@TempDir Path dir) throws Exception {
        String repo = "snapsym2";
        Files.writeString(dir.resolve("A.java"), "public class A { public void same() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync(repo, dir.toString());
            int before = versions(repo);
            Files.writeString(dir.resolve("B.java"), "public class B { public void other() {} }\n");
            commit(git, "two");
            sync.sync(repo, dir.toString());

            long aSnapshots = jdbc.queryForObject("SELECT count(*) FROM snapshot_symbols WHERE symbol_id LIKE ?",
                    Long.class, repo + ":A.java:%");
            assertThat(aSnapshots).isEqualTo(
                    2L * jdbc.queryForObject("SELECT count(*) FROM symbols WHERE repo = ? AND file_path = 'A.java'",
                            Long.class, repo));
            assertThat(versions(repo) - before).isEqualTo(
                    jdbc.queryForObject("SELECT count(*) FROM symbols WHERE repo = ? AND file_path = 'B.java'",
                            Integer.class, repo));
        }
    }

    @Test
    void captureIsGuardedIdempotentAndPruneCollectsOnlyUnreferencedVersions() {
        String repo = "snapsym3-" + UUID.randomUUID();
        insertSymbol(repo, "A.java", "one", "sig v1");
        Snapshot s1 = snapshots.begin(repo, "aaa111", null);
        snapshots.captureSymbols(s1.snapshotId());
        snapshots.captureSymbols(s1.snapshotId());
        assertThat(snapshots.symbols(s1.snapshotId())).hasSize(1);
        snapshots.markReady(s1.snapshotId());
        assertThatThrownBy(() -> snapshots.captureSymbols(s1.snapshotId())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> snapshots.captureSymbols("no-such")).isInstanceOf(NoSuchElementException.class);

        jdbc.update("UPDATE symbols SET signature = 'sig v2' WHERE repo = ?", repo);
        insertSymbol(repo, "B.java", "shared", "sig shared");
        Snapshot s2 = snapshots.begin(repo, "bbb222", null);
        snapshots.captureSymbols(s2.snapshotId());
        snapshots.markReady(s2.snapshotId());
        assertThat(versions(repo)).isEqualTo(3);

        assertThat(snapshots.prune(repo, 1)).isEqualTo(1);

        assertThat(versions(repo)).isEqualTo(2);
        assertThat(snapshots.symbols(s2.snapshotId())).hasSize(2);
        assertThat(snapshots.symbol(s2.snapshotId(), repo + ":A.java:one").orElseThrow().signature())
                .isEqualTo("sig v2");
    }

    @Test
    void backfilledSnapshotsHaveTheirSymbolsCaptured() {
        String repo = "snapsym4-" + UUID.randomUUID();
        insertSymbol(repo, "A.java", "one", "sig");
        jdbc.update("INSERT INTO repo_state (repo, root, git_cursor) VALUES (?,?,?)", repo, "/z", "abc777");

        backfill.run();

        Snapshot s = snapshots.latestReady(repo).orElseThrow();
        assertThat(snapshots.symbols(s.snapshotId())).extracting(SnapshotSymbol::id).containsExactly(repo + ":A.java:one");
    }

    private void insertSymbol(String repo, String path, String name, String signature) {
        String id = repo + ":" + path + ":" + name;
        jdbc.update("INSERT INTO symbols (id, repo, file_path, language, kind, name, symbol_path, signature, start_line,"
                + " end_line, content_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?)", id, repo, path, "java", "METHOD", name,
                name, signature, 1, 2, "h-" + name);
        jdbc.update("INSERT INTO skeletons (symbol_id, content_hash, skeleton_text, token_count) VALUES (?,?,?,?)",
                id, "h-" + name, "skel " + name, 3);
    }
}
