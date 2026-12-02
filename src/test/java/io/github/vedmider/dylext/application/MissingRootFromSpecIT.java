package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Authored from specs/S5.17-answer-correctness-scenarios.md (UC-G17.1, UC-G17.3). */
@SpringBootTest
class MissingRootFromSpecIT extends SharedPostgresTestBase {

    @Autowired IndexUseCase index;
    @Autowired RetrieveUseCase retrieve;

    private static void commitAll(Git git) throws Exception {
        git.add().addFilepattern(".").call();
        git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
    }

    @Test
    void movedRootIsInvalidScope(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("old");
        Files.createDirectories(root);
        try (Git git = Git.init().setDirectory(root.toFile()).call()) {
            Files.writeString(root.resolve("Alpha.java"), "class Alpha { void one() {} }");
            commitAll(git);
        }
        index.index("moved1", root.toString());
        Path moved = Files.move(root, tmp.resolve("new"));

        assertThatThrownBy(() -> retrieve.outline("moved1", "Alpha.java"))
                .isInstanceOf(DylextToolException.class)
                .hasMessageContaining("root not found")
                .satisfies(e -> assertThat(((DylextToolException) e).errorCode()).isEqualTo(ErrorCode.INVALID_SCOPE));
        assertThatThrownBy(() -> retrieve.searchSymbols("moved1", "one", 5)).isInstanceOf(DylextToolException.class);

        index.index("moved1", moved.toString());
        assertThat(retrieve.outline("moved1", "Alpha.java")).anyMatch(d -> d.name().equals("Alpha"));
    }

    @Test
    void aDeletedNonGitRootIsInvalidScope(@TempDir Path tmp) throws Exception {
        Path root = tmp.resolve("plain");
        Files.createDirectories(root);
        Files.writeString(root.resolve("Alpha.java"), "class Alpha { void one() {} }");
        index.index("plain1", root.toString());
        Files.delete(root.resolve("Alpha.java"));
        Files.delete(root);

        assertThatThrownBy(() -> retrieve.outline("plain1", "Alpha.java")).isInstanceOf(DylextToolException.class)
                .hasMessageContaining("root not found");
    }

    @Test
    void aDeletedFileIsNotServedAsFresh(@TempDir Path root) throws Exception {
        try (Git git = Git.init().setDirectory(root.toFile()).call()) {
            Files.writeString(root.resolve("Alpha.java"), "class Alpha { void one() {} }");
            Files.writeString(root.resolve("Beta.java"), "class Beta { void two() {} }");
            commitAll(git);
        }
        index.index("deleted1", root.toString());
        String beta = retrieve.outline("deleted1", "Beta.java").stream().filter(d -> d.name().equals("two"))
                .findFirst().orElseThrow().id();
        Files.delete(root.resolve("Beta.java"));

        assertThatThrownBy(() -> retrieve.getDigest(beta)).as("uncommitted delete must not serve the old digest")
                .isInstanceOf(RuntimeException.class);
    }
}
