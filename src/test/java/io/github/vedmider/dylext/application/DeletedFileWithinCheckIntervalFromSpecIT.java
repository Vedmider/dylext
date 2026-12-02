package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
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

/** Authored from specs/S5.17-answer-correctness-scenarios.md (UC-G17.1, worktree-check throttle window). */
@SpringBootTest(properties = {"dylext.sync.worktree-overlay=true", "dylext.freshness.worktree-interval=600"})
class DeletedFileWithinCheckIntervalFromSpecIT extends SharedPostgresTestBase {

    @Autowired IndexUseCase index;
    @Autowired RetrieveUseCase retrieve;

    @Test
    void aFileDeletedInsideTheCheckIntervalIsNotFoundBySearchOrOutline(@TempDir Path root) throws Exception {
        try (Git git = Git.init().setDirectory(root.toFile()).call()) {
            Files.writeString(root.resolve("Alpha.java"), "class Alpha { void one() {} }");
            Files.writeString(root.resolve("Beta.java"), "class Beta { void two() {} }");
            git.add().addFilepattern(".").call();
            git.commit().setMessage("c").setAuthor("T", "t@e.com").setSign(false).call();
        }
        index.index("delwin", root.toString());
        assertThat(retrieve.searchSymbols("delwin", "Beta", 5)).anyMatch(d -> d.name().equals("Beta"));
        Files.delete(root.resolve("Beta.java"));

        assertThat(retrieve.searchSymbols("delwin", "Beta", 5)).as("deleted inside the 600 s throttle window")
                .noneMatch(d -> d.name().equals("Beta"));
        assertThat(retrieve.searchSymbols("delwin", "Alpha", 5)).anyMatch(d -> d.name().equals("Alpha"));
        Files.writeString(root.resolve("Alpha2.java"), "class Alpha2 { void three() {} }");
        Files.delete(root.resolve("Alpha.java"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> retrieve.outline("delwin", "Alpha.java"))
                .isInstanceOf(java.util.NoSuchElementException.class);
    }
}
