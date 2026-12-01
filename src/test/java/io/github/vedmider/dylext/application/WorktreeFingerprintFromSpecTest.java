package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.github.vedmider.dylext.domain.port.out.VcsClient.WorkingChange;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Authored from specs/S2.2-worktree-fingerprint.md, not from any implementation. */
class WorktreeFingerprintFromSpecTest {

    @TempDir
    Path root;

    private final VcsClient vcs = mock(VcsClient.class);
    private WorktreeFingerprint fingerprint;

    @BeforeEach
    void setup() {
        fingerprint = new WorktreeFingerprint(vcs);
    }

    private void changes(WorkingChange... c) {
        when(vcs.workingChanges(anyString(), any())).thenReturn(List.of(c));
    }

    private static WorkingChange modified(String path) {
        return new WorkingChange(path, "MODIFY", "ignored diff text");
    }

    private void write(String rel, byte[] bytes) throws IOException {
        Files.createDirectories(root.resolve(rel).getParent());
        Files.write(root.resolve(rel), bytes);
    }

    private String fp() {
        return fingerprint.of(root.toString());
    }

    @Test
    void noWorkingChangesMeansNullBecauseTheTreeIsClean() {
        changes();
        assertThat(fp()).isNull();
    }

    @Test
    void oneModifiedFileGivesA64CharLowercaseHex() throws IOException {
        write("A.java", "x".getBytes());
        changes(modified("A.java"));
        assertThat(fp()).matches("[0-9a-f]{64}");
    }

    @Test
    void sameContentTwiceGivesTheSameFingerprint() throws IOException {
        write("A.java", "x".getBytes());
        changes(modified("A.java"));
        assertThat(fp()).isEqualTo(fp());
    }

    @Test
    void sameEditedPathWithDifferentBytesDiffersEvenForBinaryLookingContent() throws IOException {
        changes(modified("B.bin"));
        write("B.bin", new byte[] {0, 1, 2, 3});
        String first = fp();
        write("B.bin", new byte[] {0, 1, 2, 4});

        assertThat(fp()).isNotEqualTo(first);
    }

    @Test
    void theOrderOfTheChangeListDoesNotMatter() throws IOException {
        write("A.java", "a".getBytes());
        write("z/B.java", "b".getBytes());
        changes(modified("A.java"), modified("z/B.java"));
        String forward = fp();
        changes(modified("z/B.java"), modified("A.java"));

        assertThat(fp()).isEqualTo(forward);
    }

    @Test
    void anAddedFileAndTheSameFileModifiedAreDifferent() throws IOException {
        write("A.java", "a".getBytes());
        changes(new WorkingChange("A.java", "ADD", ""));
        String added = fp();
        changes(new WorkingChange("A.java", "MODIFY", ""));

        assertThat(fp()).isNotEqualTo(added);
    }

    @Test
    void aDeletedFileContributesWithoutReadingItFromDisk() {
        changes(new WorkingChange("gone.java", "DELETE", ""));
        String withDelete = fp();
        changes(new WorkingChange("other.java", "DELETE", ""));

        assertThat(withDelete).matches("[0-9a-f]{64}");
        assertThat(fp()).isNotEqualTo(withDelete);
    }

    @Test
    void aFailingStatusCallReturnsNullInsteadOfThrowing() {
        when(vcs.workingChanges(anyString(), any())).thenThrow(new RuntimeException("git broke"));
        assertThat(fp()).isNull();
    }
}
