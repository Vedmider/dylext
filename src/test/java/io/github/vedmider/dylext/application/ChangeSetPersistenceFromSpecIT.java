package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.model.ChangeSet;
import io.github.vedmider.dylext.domain.port.in.ChangeSetUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.21-change-set-accuracy.md (UC-G21.2, UC-G21.3). */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class ChangeSetPersistenceFromSpecIT extends SharedPostgresTestBase {

    @Autowired SyncUseCase sync;
    @Autowired ChangeSetUseCase changeSets;
    @Autowired SnapshotStore snapshots;
    @Autowired JdbcTemplate jdbc;

    private static String commit(Git git, Path dir, String src, String msg) throws Exception {
        Files.writeString(dir.resolve("A.java"), src);
        git.add().addFilepattern(".").call();
        return git.commit().setMessage(msg).setAuthor("T", "t@e.com").setSign(false).call().getName();
    }

    @Test
    void snapshotIdIsSetWhenReady(@TempDir Path dir) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, dir, "class A { void a() {} }", "c1");
            String c2 = commit(git, dir, "class A { void a() { int x = 1; } }", "c2");
            sync.sync("cs1", dir.toString());

            String ready = snapshots.findByIdentity("cs1", c2, null)
                    .filter(s -> s.status() == io.github.vedmider.dylext.domain.model.Snapshot.Status.READY)
                    .orElseThrow().snapshotId();
            assertThat(changeSets.build("cs1", "commit", c2).snapshotId()).isEqualTo(ready);

            Files.writeString(dir.resolve("A.java"), "class A { void a() { int y = 2; } }");
            assertThat(changeSets.build("cs1", "working_tree", null).snapshotId())
                    .as("no snapshot of this working tree exists").isNull();
        }
    }

    @Test
    void storedAndRetrievableById(@TempDir Path dir) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, dir, "class A { void a() {} }", "c1");
            String c2 = commit(git, dir, "class A { void a() { int x = 1; } }", "c2");
            sync.sync("cs2", dir.toString());

            ChangeSet built = changeSets.build("cs2", "commit", c2);

            assertThat(changeSets.find(built.changesetId())).contains(built);
            assertThat(changeSets.find("no-such-id")).isEmpty();
        }
    }

    @Autowired io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase review;

    @Test
    void aReviewReusesTheStoredChangeSetInsteadOfRebuilding(@TempDir Path dir) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, dir, "class A { void a() {} }", "c1");
            sync.sync("cs4", dir.toString());
            Files.writeString(dir.resolve("A.java"), "class A { void a() { int x = 1; } }");
            ChangeSet stored = changeSets.build("cs4", "working_tree", null);
            Files.writeString(dir.resolve("A.java"), "class A { void a() { int x = 2; } }");

            var env = review.review(new io.github.vedmider.dylext.domain.port.in.ReviewChangeUseCase.Request("cs4",
                    null, null, java.util.List.of(), java.util.List.of(), null, false, 0, null, null,
                    stored.changesetId()));

            assertThat(((io.github.vedmider.dylext.domain.analysis.ReviewChangePayload) env.payload()).changesetId())
                    .as("a rebuild of the changed tree would get another id").isEqualTo(stored.changesetId());
        }
    }

    @Test
    void anExpiredChangeSetIsGone(@TempDir Path dir) throws Exception {
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            commit(git, dir, "class A { void a() {} }", "c1");
            String c2 = commit(git, dir, "class A { void a() { int x = 1; } }", "c2");
            sync.sync("cs3", dir.toString());
            ChangeSet built = changeSets.build("cs3", "commit", c2);

            jdbc.update("UPDATE change_sets SET expires_at = 0 WHERE changeset_id = ?", built.changesetId());

            assertThat(changeSets.find(built.changesetId())).isEmpty();
        }
    }
}
