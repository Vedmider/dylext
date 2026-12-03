package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.in.IndexUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;

import static org.assertj.core.api.Assertions.assertThat;

/** Authored from specs/S5.26-declared-type-call-resolution.md (F-060: concurrent resolves must not duplicate fan-outs). */
@SpringBootTest
class ConcurrentResolveFromSpecIT extends SharedPostgresTestBase {

    @Autowired IndexUseCase index;
    @Autowired DigestStore store;
    @Autowired JdbcTemplate jdbc;

    @Test
    void twoConcurrentResolvesOfOneRepoLeaveEachFanOutOnce(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve("demo"));
        for (String k : new String[]{"A", "B", "C"}) {
            Files.writeString(dir.resolve("demo/" + k + ".java"),
                    "package demo;\npublic class " + k + " { public void describe() {} }\n");
        }
        StringBuilder callers = new StringBuilder("package demo;\npublic class Caller {\n    Object pick() { return null; }\n");
        for (int i = 0; i < 300; i++) {
            callers.append("    void c").append(i).append("() { ((A) pick()).describe(); }\n");
        }
        Files.writeString(dir.resolve("demo/Caller.java"), callers.append("}\n").toString());
        index.index("conc", dir.toString());

        for (int round = 0; round < 3; round++) {
            jdbc.update("DELETE FROM edges WHERE repo = 'conc' AND ambiguous AND id NOT IN "
                    + "(SELECT min(id) FROM edges WHERE repo = 'conc' GROUP BY src_id, dst_name)");
            jdbc.update("UPDATE edges SET dst_id = NULL, ambiguous = false, resolution_status = NULL "
                    + "WHERE repo = 'conc' AND dst_name = 'describe'");
            CyclicBarrier start = new CyclicBarrier(2);
            Runnable resolve = () -> {
                try {
                    start.await();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                store.resolvePendingEdges("conc");
            };
            CompletableFuture.allOf(CompletableFuture.runAsync(resolve), CompletableFuture.runAsync(resolve)).get();

            Integer dups = jdbc.queryForObject("SELECT count(*) FROM (SELECT src_id, dst_id FROM edges WHERE repo = 'conc' "
                    + "AND dst_name = 'describe' GROUP BY src_id, dst_id HAVING count(*) > 1) x", Integer.class);
            assertThat(dups).as("round %d", round).isZero();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM edges WHERE repo = 'conc' AND dst_name = 'describe'",
                    Integer.class)).isEqualTo(900);
        }
    }
}
