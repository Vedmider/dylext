package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.model.IndexEvent;
import io.github.vedmider.dylext.domain.port.in.IndexEventsUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S4.8-index-events-outbox.md: the Dylext outbox. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class IndexEventsFromSpecIT extends SharedPostgresTestBase {

    private static final String T = "package p;\npublic class T {\n    public int size() {\n        return 1;\n    }\n"
            + "    public void drop() {\n    }\n}\n";

    @Autowired
    private SyncUseCase sync;
    @Autowired
    private IndexEventsUseCase events;

    @TempDir
    Path dir;

    private void commitAndSync(Git git, String repo, String msg) throws Exception {
        git.add().addFilepattern(".").call();
        git.add().addFilepattern(".").setUpdate(true).call();
        git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call();
        sync.sync(repo, dir.toString());
    }

    private List<IndexEvent> of(String repo) {
        return events.after(0, 500).events().stream().filter(e -> e.repoId().equals(repo)).toList();
    }

    @Test
    void aRenameCommitAppendsAnEventWithTheRenameAndTheRemoval() throws Exception {
        Files.createDirectories(dir.resolve("src/p"));
        Files.writeString(dir.resolve("src/p/T.java"), T);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commitAndSync(git, "ev1", "init");
            List<IndexEvent> first = of("ev1");
            assertThat(first).singleElement().satisfies(e -> {
                assertThat(e.type()).isEqualTo("repo.index.updated");
                assertThat(e.previousSnapshotId()).isNull();
                assertThat(e.renamed()).isEmpty();
            });

            Files.writeString(dir.resolve("src/p/T.java"), T.replace("int size()", "int count()")
                    .replace("    public void drop() {\n    }\n", ""));
            commitAndSync(git, "ev1", "rename + drop");

            List<IndexEvent> all = of("ev1");
            assertThat(all).hasSize(2);
            IndexEvent e = all.get(1);
            assertThat(e.seq()).isGreaterThan(all.get(0).seq());
            assertThat(e.previousSnapshotId()).isEqualTo(all.get(0).snapshotId());
            assertThat(e.previousRevision()).isEqualTo(all.get(0).revision());
            assertThat(e.renamed()).singleElement().satisfies(r -> {
                assertThat(r.from()).endsWith("#size()");
                assertThat(r.to()).endsWith("#count()");
            });
            assertThat(e.removed()).singleElement().asString().endsWith("#drop()");
            assertThat(e.truncated()).isFalse();
        }
    }

    @Test
    void aDirtySnapshotAndASameRevisionRecaptureAppendNothingAndPagesFollowSeq() throws Exception {
        Files.createDirectories(dir.resolve("src/p"));
        Files.writeString(dir.resolve("src/p/T.java"), T);
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commitAndSync(git, "ev2", "init");
            Files.writeString(dir.resolve("src/p/T.java"), T.replace("return 1;", "return 2;"));
            sync.sync("ev2", dir.toString());
            sync.sync("ev2", dir.toString());
            assertThat(of("ev2")).hasSize(1);

            long first = of("ev2").get(0).seq();
            IndexEventsUseCase.Page page = events.after(first, 10);
            assertThat(page.events()).noneMatch(e -> e.seq() <= first);
            assertThat(events.after(first - 1, 1).events()).singleElement()
                    .satisfies(e -> assertThat(e.seq()).isEqualTo(first));
        }
    }
}
