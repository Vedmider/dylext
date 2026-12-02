package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Authored from specs/S3.3-sqlite-recovery.md: a corrupt index file is quarantined and its repos rebuilt from Git. */
@SpringBootTest(properties = {"spring.profiles.active=sqlite", "dylext.snapshots.async=false"})
class SqliteRecoveryFromSpecIT {

    static final Path DIR;
    static final Path REPO;

    static {
        try {
            DIR = Files.createTempDirectory("tester-sqlite-recovery");
            REPO = Files.createDirectories(DIR.resolve("repo/p"));
            Files.writeString(REPO.resolve("Rebuilt.java"), "package p;\npublic class Rebuilt { void again() {} }\n");
            try (Git git = Git.init().setDirectory(DIR.resolve("repo").toFile()).call()) {
                git.add().addFilepattern(".").call();
                git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
            }
            Files.writeString(DIR.resolve("d.db"), "definitely not a database ".repeat(100));
            Files.writeString(DIR.resolve("d.db.repos"), "rebuilt\t" + DIR.resolve("repo") + "\n");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry r) {
        r.add("dylext.sqlite.path", () -> DIR.resolve("d.db").toString());
    }

    @org.junit.jupiter.api.AfterAll
    static void removeFixture() throws Exception {
        org.springframework.util.FileSystemUtils.deleteRecursively(DIR);
    }

    @Autowired
    private RetrieveUseCase retrieve;
    @Autowired
    private SqliteConfiguration.Recovery recovery;

    @Test
    void aGarbageIndexFileIsQuarantinedAndTheRegisteredRepoIsRebuiltFromGit() throws Exception {
        assertThat(recovery.outcome().status()).isEqualTo(SqliteGuard.Status.QUARANTINED);
        try (Stream<Path> s = Files.list(DIR)) {
            assertThat(s.map(p -> p.getFileName().toString())).anyMatch(n -> n.startsWith("d.db.corrupt-"));
        }
        long deadline = System.currentTimeMillis() + 30_000;
        while (System.currentTimeMillis() < deadline) {
            try {
                if (!retrieve.searchSymbols("rebuilt", "again", 5).isEmpty()) {
                    return;
                }
            } catch (RuntimeException notYet) {
                // the rebuild is still running
            }
            Thread.sleep(200);
        }
        throw new AssertionError("repo was not rebuilt within 30 s");
    }
}
