package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase.TextHit;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** S5.32 UC-G32.9: file tools never read through a symlink that leaves the repo, at check or at use. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class FileToolsSymlinkFromSpecIT extends SharedPostgresTestBase {

    private static final String SECRET = "zorblax-outside-secret";

    @Autowired
    private FileToolsUseCase files;
    @Autowired
    private SyncUseCase sync;

    private Path repo(Path dir, Path outside) throws Exception {
        Path root = Files.createDirectories(dir.resolve("repo"));
        Files.writeString(outside, SECRET + "\n");
        Files.writeString(root.resolve("inside.txt"), "zorblax-inside\n");
        Files.createSymbolicLink(root.resolve("leak.txt"), outside);
        Files.createSymbolicLink(root.resolve("alias.txt"), root.resolve("inside.txt"));
        try (Git git = Git.init().setDirectory(root.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("T", "t@e.com").setSign(false).call();
        }
        return root;
    }

    @Test
    void searchTextDoesNotFollowACommittedSymlinkOutOfTheRepo(@TempDir Path dir) throws Exception {
        Path root = repo(dir, dir.resolve("secret.txt"));
        sync.sync("sl1", root.toString());
        assertThat(files.searchText("sl1", "zorblax", false, "", 0).hits()).extracting(TextHit::path)
                .doesNotContain("leak.txt").contains("inside.txt");
    }

    @Test
    void readFileRejectsASymlinkOutOfTheRepoAndAllowsOneInside(@TempDir Path dir) throws Exception {
        Path root = repo(dir, dir.resolve("secret.txt"));
        sync.sync("sl2", root.toString());
        assertThatThrownBy(() -> files.readFile("sl2", "leak.txt", 0, 0)).isInstanceOf(DylextToolException.class);
        assertThat(files.readFile("sl2", "alias.txt", 0, 0).text()).isEqualTo("zorblax-inside");
    }

    @Test
    void aFileSwappedForAnOutsideSymlinkAfterTheCheckIsNotRead(@TempDir Path dir) throws Exception {
        Path root = repo(dir, dir.resolve("secret.txt"));
        sync.sync("sl3", root.toString());
        Path checked = FileToolsService.realInside(root.toString(), "inside.txt");
        Files.delete(root.resolve("inside.txt"));
        Files.createSymbolicLink(root.resolve("inside.txt"), dir.resolve("secret.txt"));
        assertThatThrownBy(() -> FileToolsService.readChecked(root.toString(), checked))
                .isInstanceOf(DylextToolException.class);
    }
}
