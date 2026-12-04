package io.github.vedmider.dylext.adapter.out.store.sqlite;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.in.RetrieveUseCase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.FileSystemUtils;

/** Authored from specs/S5.30-store-operations.md (UC-G30.8), not from any implementation. */
@SpringBootTest(properties = {"spring.profiles.active=sqlite", "dylext.snapshots.async=false"})
class SqliteConcurrencyLoadFromSpecIT {

    static final Path DIR;

    static {
        try {
            DIR = Files.createTempDirectory("tester-sqlite-load");
            for (String repo : List.of("read", "write")) {
                Path p = Files.createDirectories(DIR.resolve(repo + "/p"));
                for (int i = 0; i < 150; i++) {
                    Files.writeString(p.resolve("C" + i + ".java"), "package p;\npublic class C" + i
                            + " { public void m" + i + "() { new C" + ((i + 1) % 150) + "().m" + ((i + 1) % 150)
                            + "(); } }\n");
                }
            }
        } catch (Exception e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    @DynamicPropertySource
    static void sqlite(DynamicPropertyRegistry r) {
        r.add("dylext.sqlite.path", () -> DIR.resolve("load.db").toString());
    }

    @AfterAll
    static void removeFixture() throws Exception {
        FileSystemUtils.deleteRecursively(DIR);
    }

    @Autowired
    private IndexUseCase index;
    @Autowired
    private RetrieveUseCase retrieve;

    @Test
    void readersAndOneWriterUnderLoadNeverSurfaceABusyError() throws Exception {
        index.index("read", DIR.resolve("read").toString());
        ConcurrentLinkedQueue<String> errors = new ConcurrentLinkedQueue<>();
        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicInteger reads = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(9);
        long t0 = System.nanoTime();
        pool.submit(() -> {
            try {
                for (int round = 0; round < 3; round++) {
                    index.index("write" + round, DIR.resolve("write").toString());
                }
            } catch (RuntimeException e) {
                errors.add("writer: " + e);
            } finally {
                writing.set(false);
            }
        });
        for (int r = 0; r < 8; r++) {
            int seed = r;
            pool.submit(() -> {
                int i = seed;
                while (writing.get()) {
                    try {
                        retrieve.searchSymbols("read", "m" + (i++ % 150), 5);
                        retrieve.outline("read", "p/C" + (i % 150) + ".java");
                        reads.incrementAndGet();
                    } catch (RuntimeException e) {
                        errors.add("reader: " + e);
                    }
                }
            });
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(5, TimeUnit.MINUTES)).isTrue();
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.printf("[UC-G30.8] 3 full indexes of 150 files with 8 readers: %d ms, %d reads%n", ms, reads.get());

        assertThat(errors).as("no SQLITE_BUSY / locked error reaches a caller").isEmpty();
        assertThat(reads.get()).as("readers were not starved").isPositive();
    }
}
