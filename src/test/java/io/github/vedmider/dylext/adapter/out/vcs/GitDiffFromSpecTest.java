package io.github.vedmider.dylext.adapter.out.vcs;

import io.github.vedmider.dylext.domain.port.out.VcsClient.FileDiff;
import io.github.vedmider.dylext.domain.port.out.VcsClient.Hunk;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** S4.1: file diffs with hunks between revisions and against the working tree. */
class GitDiffFromSpecTest {

    @TempDir
    Path dir;

    private final JGitClient git = new JGitClient();

    private String commit(Git g, String msg) throws Exception {
        g.add().addFilepattern(".").call();
        g.add().addFilepattern(".").setUpdate(true).call();
        return g.commit().setMessage(msg).setSign(false).call().getName();
    }

    private void write(String path, String text) throws Exception {
        Path p = dir.resolve(path);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
    }

    @Test
    void aModifiedFileHasOneBasedOldAndNewRanges() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            write("a.txt", "1\n2\n3\n4\n");
            String c1 = commit(g, "c1");
            write("a.txt", "1\nTWO\n3\n4\n5\n");
            String c2 = commit(g, "c2");

            List<FileDiff> d = git.diff(dir.toString(), c1, c2);

            assertThat(d).singleElement().satisfies(f -> {
                assertThat(f.changeType()).isEqualTo("modified");
                assertThat(f.oldPath()).isEqualTo("a.txt");
                assertThat(f.newPath()).isEqualTo("a.txt");
                assertThat(f.binary()).isFalse();
                assertThat(f.hunks()).containsExactly(new Hunk(2, 1, 2, 1), new Hunk(4, 0, 5, 1));
            });
        }
    }

    @Test
    void addedDeletedAndRenamedFilesAreTypedWithBothPaths() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            write("gone.txt", "bye\n");
            write("old/Name.txt", "same content line one\nsame content line two\nthree\n");
            String c1 = commit(g, "c1");
            Files.delete(dir.resolve("gone.txt"));
            Files.move(dir.resolve("old/Name.txt"), Files.createDirectories(dir.resolve("neu")).resolve("Name.txt"));
            write("new.txt", "hi\n");
            String c2 = commit(g, "c2");

            List<FileDiff> d = git.diff(dir.toString(), c1, c2);

            assertThat(d).extracting(FileDiff::changeType, FileDiff::oldPath, FileDiff::newPath)
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple("deleted", "gone.txt", null),
                            org.assertj.core.groups.Tuple.tuple("added", null, "new.txt"),
                            org.assertj.core.groups.Tuple.tuple("renamed", "old/Name.txt", "neu/Name.txt"));
        }
    }

    @Test
    void aBinaryFileIsFlaggedWithoutHunks() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            Files.write(dir.resolve("b.bin"), new byte[] {0, 1, 2, 0, 3});
            String c1 = commit(g, "c1");
            Files.write(dir.resolve("b.bin"), new byte[] {0, 9, 9, 0, 3});
            String c2 = commit(g, "c2");

            assertThat(git.diff(dir.toString(), c1, c2)).singleElement()
                    .satisfies(f -> {
                        assertThat(f.binary()).isTrue();
                        assertThat(f.hunks()).isEmpty();
                    });
        }
    }

    @Test
    void theWorkingTreeSideSeesUnstagedEditsAndUntrackedFilesButNotIgnoredOnes() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            write(".gitignore", "*.log\n");
            write("a.txt", "x\n");
            String head = commit(g, "c1");
            write("a.txt", "y\n");
            write("untracked.txt", "u\n");
            write("noise.log", "ignored\n");

            assertThat(git.diff(dir.toString(), head, null))
                    .extracting(FileDiff::changeType, f -> f.newPath() == null ? f.oldPath() : f.newPath())
                    .containsExactlyInAnyOrder(
                            org.assertj.core.groups.Tuple.tuple("modified", "a.txt"),
                            org.assertj.core.groups.Tuple.tuple("added", "untracked.txt"));
        }
    }

    @Test
    void aRootCommitDiffsAgainstTheEmptyTreeAndHasNoParent() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            write("a.txt", "1\n2\n");
            String c1 = commit(g, "c1");

            assertThat(git.firstParent(dir.toString(), c1)).isNull();
            assertThat(git.diff(dir.toString(), null, c1)).singleElement()
                    .satisfies(f -> assertThat(f.hunks()).containsExactly(new Hunk(0, 0, 1, 2)));
        }
    }

    @Test
    void fileTextIsReadAtARevisionAndFromTheWorkingTree() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            write("a.txt", "v1\n");
            String c1 = commit(g, "c1");
            write("a.txt", "v2\n");

            assertThat(git.readFile(dir.toString(), c1, "a.txt")).isEqualTo("v1\n");
            assertThat(git.readFile(dir.toString(), null, "a.txt")).isEqualTo("v2\n");
            assertThat(git.readFile(dir.toString(), c1, "missing.txt")).isNull();
            assertThat(git.resolve(dir.toString(), "HEAD")).isEqualTo(c1);
            assertThat(git.resolve(dir.toString(), "nope")).isNull();
        }
    }

    @Test
    void anUnresolvableRevisionIsAnInvalidArgument() throws Exception {
        try (Git g = Git.init().setDirectory(dir.toFile()).call()) {
            write("a.txt", "v1\n");
            commit(g, "c1");

            assertThatThrownBy(() -> git.diff(dir.toString(), "deadbeef", "HEAD"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
