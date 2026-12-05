package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.model.FileRow;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S5.35b-snapshot-manifest.md (UC-G35.1, UC-G35.3). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SymbolSetsFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private SnapshotStore snapshots;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private RetrieveUseCase retrieve;
    @TempDir
    Path dir;

    private void write(String rel, String text) throws Exception {
        Files.createDirectories(dir.resolve(rel).getParent());
        Files.writeString(dir.resolve(rel), text);
    }

    private String commit(Git git, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        return git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call().getName();
    }

    private Snapshot ready(String repo) {
        return snapshots.latestReady(repo).orElseThrow();
    }

    private Map<String, String> setsOf(String snapshotId) {
        return jdbc.queryForList("SELECT repo_path, symbol_set FROM files WHERE snapshot_id = ? AND symbol_set IS NOT NULL",
                snapshotId).stream().collect(Collectors.toMap(r -> (String) r.get("repo_path"),
                r -> (String) r.get("symbol_set")));
    }

    @Test
    void anUnchangedFileSharesItsSymbolSetAndOnlyTheChangedFileGetsANewOne() throws Exception {
        for (int i = 0; i < 5; i++) {
            write("C" + i + ".java", "public class C" + i + " { void m() { new T().hot(); } }\n");
        }
        write("T.java", "public class T { public void hot() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync("ss1", dir.toString());
            Snapshot first = ready("ss1");
            int setsBefore = jdbc.queryForObject("SELECT count(DISTINCT set_hash) FROM symbol_sets", Integer.class);

            write("T.java", "public class T { public void hot() {} public void cold() {} }\n");
            commit(git, "two");
            sync.sync("ss1", dir.toString());
            Snapshot second = ready("ss1");
            assertThat(second.snapshotId()).isNotEqualTo(first.snapshotId());

            Map<String, String> a = setsOf(first.snapshotId());
            Map<String, String> b = setsOf(second.snapshotId());
            assertThat(a).hasSize(6);
            for (int i = 0; i < 5; i++) {
                assertThat(b.get("C" + i + ".java")).as("unchanged file shares its set").isEqualTo(a.get("C" + i + ".java"));
            }
            assertThat(b.get("T.java")).isNotEqualTo(a.get("T.java"));
            assertThat(jdbc.queryForObject("SELECT count(DISTINCT set_hash) FROM symbol_sets", Integer.class))
                    .as("one new set for the one changed file").isEqualTo(setsBefore + 1);
            assertThat(snapshots.symbols(second.snapshotId())).extracting(s -> s.symbolPath())
                    .contains("T#cold()", "T#hot()", "C3#m()");
            assertThat(snapshots.symbol(second.snapshotId(), "ss1:T.java:T#cold()")).isPresent();
            assertThat(snapshots.symbol(first.snapshotId(), "ss1:T.java:T#cold()")).isEmpty();

            snapshots.prune("ss1", 1);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM symbol_sets x WHERE NOT EXISTS "
                    + "(SELECT 1 FROM files f WHERE f.symbol_set = x.set_hash)", Integer.class))
                    .as("prune leaves no unreferenced set").isZero();
        }
    }

    @Test
    void theManifestRecordsAKindForEveryTrackedFile() throws Exception {
        write("src/A.java", "public class A { void a() {} }\n");
        write("src/Broken.java", "public class Broken { void a( {\n");
        write("target/generated-sources/G.java", "public class G {}\n");
        write("web/app.min.js", "var a=1;\n");
        write("docs/README.md", "# readme\n");
        Files.write(dir.resolve("docs/logo.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 1});
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync("ss2", dir.toString());
        }
        Map<String, String> kinds = snapshots.files(ready("ss2").snapshotId()).stream()
                .collect(Collectors.toMap(FileRow::repoPath, FileRow::kind));
        assertThat(kinds).containsEntry("src/A.java", "source")
                .containsEntry("target/generated-sources/G.java", "generated")
                .containsEntry("web/app.min.js", "generated")
                .containsEntry("docs/README.md", "unsupported")
                .containsEntry("docs/logo.png", "binary");
        assertThat(kinds.get("src/Broken.java")).isIn("source", "parse_failed");
        assertThat(List.copyOf(kinds.keySet())).as("every tracked file").hasSize(6);
        assertThatThrownBy(() -> retrieve.outline("ss2", "docs/README.md")).isInstanceOf(DylextToolException.class)
                .hasMessageContaining("unsupported").hasMessageContaining("not analysable");
    }

    @Test
    void aSyncRecordsTheKindOfAnAddedFileItDoesNotParse() throws Exception {
        write("src/A.java", "public class A { void a() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, "one");
            sync.sync("ss3", dir.toString());
            write("docs/NOTES.md", "# notes\n");
            commit(git, "two");
            sync.sync("ss3", dir.toString());
        }
        assertThat(snapshots.files(ready("ss3").snapshotId())).extracting(FileRow::repoPath, FileRow::kind)
                .contains(org.assertj.core.groups.Tuple.tuple("docs/NOTES.md", "unsupported"));
    }
}
