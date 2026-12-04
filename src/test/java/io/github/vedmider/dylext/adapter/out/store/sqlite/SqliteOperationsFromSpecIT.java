package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

/** Authored from specs/S5.30-store-operations.md (UC-G30.4), not from any implementation. */
@SpringBootTest(properties = {"spring.profiles.active=sqlite", "dylext.snapshots.async=false",
        "dylext.sqlite.corrupt-retention-days=7"})
class SqliteOperationsFromSpecIT {

    static final Path DIR;
    static final long DAY = 24L * 3600 * 1000;
    static final String OLD = "d.db.corrupt-" + (System.currentTimeMillis() - 10 * DAY);
    static final String RECENT = "d.db.corrupt-" + (System.currentTimeMillis() - DAY);

    static {
        try {
            DIR = Files.createTempDirectory("tester-sqlite-ops");
            StringBuilder registry = new StringBuilder();
            for (String repo : List.of("one", "two", "three")) {
                Path p = Files.createDirectories(DIR.resolve(repo + "/p"));
                Files.writeString(p.resolve("R.java"), "package p;\npublic class R { void " + repo + "Method() {} }\n");
                try (Git git = Git.init().setDirectory(DIR.resolve(repo).toFile()).call()) {
                    git.add().addFilepattern(".").call();
                    git.commit().setMessage("one").setAuthor("T", "t@e.com").setSign(false).call();
                }
                registry.append(repo).append('\t').append(DIR.resolve(repo)).append('\n');
            }
            Files.writeString(DIR.resolve("d.db"), "not a database ".repeat(100));
            Files.writeString(DIR.resolve("d.db.repos"), registry.toString());
            Files.writeString(DIR.resolve(OLD), "old");
            Files.writeString(DIR.resolve(OLD + "-wal"), "old");
            Files.writeString(DIR.resolve(RECENT), "recent");
            Files.createDirectories(DIR.resolve("fresh/p"));
            Files.writeString(DIR.resolve("fresh/p/F.java"), "package p;\npublic class F {}\n");
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry r) {
        r.add("dylext.sqlite.path", () -> DIR.resolve("d.db").toString());
    }

    @AfterAll
    static void removeFixture() throws Exception {
        FileSystemUtils.deleteRecursively(DIR);
    }

    @Autowired
    private RetrieveUseCase retrieve;
    @Autowired
    private IndexUseCase index;

    private static List<String> files() throws Exception {
        try (Stream<Path> s = Files.list(DIR)) {
            return s.map(p -> p.getFileName().toString()).toList();
        }
    }

    @Test
    void quarantinesOlderThanTheRetentionAreRemovedAndRecentOnesKept() throws Exception {
        assertThat(files()).doesNotContain(OLD, OLD + "-wal").contains(RECENT);
        assertThat(files()).as("today's quarantine").anyMatch(n -> n.startsWith("d.db.corrupt-") && !n.equals(RECENT));
    }

    @Test
    void everyRegisteredRepoIsRebuilt() throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        for (String repo : List.of("one", "two", "three")) {
            while (true) {
                try {
                    if (!retrieve.searchSymbols(repo, repo + "Method", 5).isEmpty()) {
                        break;
                    }
                } catch (RuntimeException notYet) {
                    // still rebuilding
                }
                if (System.currentTimeMillis() > deadline) {
                    throw new AssertionError(repo + " not rebuilt within 60 s");
                }
                Thread.sleep(200);
            }
        }
    }

    @Test
    void aNewlyIndexedRepoIsInTheRegistryImmediately() throws Exception {
        index.index("fresh", DIR.resolve("fresh").toString());

        assertThat(Files.readString(DIR.resolve("d.db.repos"))).contains("fresh\t" + DIR.resolve("fresh"));
    }
}
