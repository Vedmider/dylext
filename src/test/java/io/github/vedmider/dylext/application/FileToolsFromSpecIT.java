package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase.FileLines;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase.FoundFiles;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase.TextHit;
import io.github.vedmider.dylext.domain.port.in.FileToolsUseCase.TextHits;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.34-file-tools.md, not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class FileToolsFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private FileToolsUseCase files;
    @Autowired
    private SyncUseCase sync;
    @Autowired
    private LedgerUseCase ledger;
    @TempDir
    Path dir;

    private void write(String rel, String text) throws Exception {
        Files.createDirectories(dir.resolve(rel).getParent());
        Files.writeString(dir.resolve(rel), text);
    }

    private void fixture(String repo) throws Exception {
        write("pom.xml", "<project>\n  <artifactId>demo</artifactId>\n</project>\n");
        write("src/main/resources/application.yml", "server:\n  port: 8080\ndylext:\n  edges:\n    max-fanout: 16\n");
        write("db/V1__init.sql", "-- schema\nCREATE TABLE a (id INT);\n\nDELETE FROM a\n  WHERE id = 1;\n");
        write("docs/GUIDE.md", "# Guide\nintro\n## Deleting\nNever DELETE rows by hand.\n");
        write("src/main/java/p/Svc.java", "package p;\npublic class Svc {\n  void purge() {\n    repo.deleteAll();\n"
                + "  }\n}\n");
        Files.write(dir.resolve("logo.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 0, 0, 1});
        write(".gitignore", "target/\n");
        write("target/Gen.java", "class Gen { void deleteAll() {} }\n");
        try (Git git = Git.init().setDirectory(dir.toFile()).call()) {
            git.add().addFilepattern(".").call();
            git.commit().setMessage("init").setAuthor("T", "t@e.com").setSign(false).call();
        }
        sync.sync(repo, dir.toString());
    }

    @Test
    void findFilesMatchesASubstringOrAGlobAndSkipsIgnoredFiles() throws Exception {
        fixture("ft1");

        assertThat(files.findFiles("ft1", "application", 0).files())
                .containsExactly("src/main/resources/application.yml");
        assertThat(files.findFiles("ft1", "**/*.sql", 0).files()).containsExactly("db/V1__init.sql");
        assertThat(files.findFiles("ft1", "*.java", 0).files()).as("a glob without '/' matches the file name")
                .containsExactly("src/main/java/p/Svc.java");
        assertThat(files.findFiles("ft1", "src/*.java", 0).files()).as("with '/' it matches the path").isEmpty();
        assertThat(files.findFiles("ft1", "src/**/*.java", 0).files()).containsExactly("src/main/java/p/Svc.java");
        FoundFiles capped = files.findFiles("ft1", "**", 2);
        assertThat(capped.files()).hasSize(2);
        assertThat(capped.truncated()).isTrue();
    }

    @Test
    void readFileReturnsVerbatimLinesWithTheRevisionAndRecordsTheLedger() throws Exception {
        fixture("ft2");
        long before = ledger.totals().calls();

        FileLines lines = files.readFile("ft2", "src/main/resources/application.yml", 3, 5);

        assertThat(lines.text()).isEqualTo("dylext:\n  edges:\n    max-fanout: 16");
        assertThat(lines.from()).isEqualTo(3);
        assertThat(lines.to()).isEqualTo(5);
        assertThat(lines.totalLines()).isEqualTo(5);
        assertThat(lines.revision()).hasSize(40);
        assertThat(lines.dirty()).isFalse();
        assertThat(ledger.totals().calls()).isEqualTo(before + 1);

        write("src/main/resources/application.yml", "server:\n  port: 9090\n");
        assertThat(files.readFile("ft2", "src/main/resources/application.yml", 0, 0).dirty()).isTrue();
    }

    @Test
    void readFileRejectsPathsOutsideTheRepoAndBinaryFiles() throws Exception {
        fixture("ft3");

        assertThatThrownBy(() -> files.readFile("ft3", "../outside.txt", 0, 0)).hasMessageContaining("outside");
        assertThatThrownBy(() -> files.readFile("ft3", "/etc/passwd", 0, 0)).hasMessageContaining("outside");
        assertThatThrownBy(() -> files.readFile("ft3", "logo.png", 0, 0)).hasMessageContaining("binary");
    }

    @Test
    void searchTextFindsLinesInsideBodiesWithTheirSection() throws Exception {
        fixture("ft4");

        TextHits hits = files.searchText("ft4", "DELETE", false, null, 0);

        assertThat(hits.hits()).extracting(TextHit::path).containsExactlyInAnyOrder("db/V1__init.sql",
                "docs/GUIDE.md");
        TextHit sql = hits.hits().stream().filter(h -> h.path().endsWith(".sql")).findFirst().orElseThrow();
        assertThat(sql.line()).isEqualTo(4);
        assertThat(sql.section()).isEqualTo("DELETE FROM a");
        TextHit md = hits.hits().stream().filter(h -> h.path().endsWith(".md")).findFirst().orElseThrow();
        assertThat(md.section()).isEqualTo("Deleting");

        TextHit java = files.searchText("ft4", "deleteAll", false, null, 0).hits().get(0);
        assertThat(java.path()).as("ignored target/ is not searched").isEqualTo("src/main/java/p/Svc.java");
        assertThat(java.section()).isEqualTo("purge");

        TextHit yaml = files.searchText("ft4", "max-fanout", false, "src/main/resources", 0).hits().get(0);
        assertThat(yaml.section()).isEqualTo("dylext");

        assertThat(files.searchText("ft4", "port:\\s+\\d{4}", true, null, 0).hits()).extracting(TextHit::line)
                .containsExactly(2);
    }
}
