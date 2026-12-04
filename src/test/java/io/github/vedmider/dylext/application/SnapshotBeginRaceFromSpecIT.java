package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.30-store-operations.md (UC-G30.2), not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class SnapshotBeginRaceFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private SnapshotStore snapshots;

    @Test
    void concurrentBeginsOfDifferentRevisionsPickTheSameParent() throws Exception {
        Snapshot base = snapshots.begin("race", "p0", null);
        snapshots.markReady(base.snapshotId());
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Snapshot>> begun = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            String head = "h" + i;
            begun.add(pool.submit(() -> {
                go.await();
                return snapshots.begin("race", head, null);
            }));
        }
        go.countDown();
        List<String> parents = new ArrayList<>();
        for (Future<Snapshot> f : begun) {
            parents.add(f.get().parentRevision());
        }
        pool.shutdown();

        assertThat(parents).containsOnly("p0");
    }

    @Test
    void concurrentBeginsOfOneRevisionShareOneSnapshot() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Snapshot>> begun = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            begun.add(pool.submit(() -> {
                go.await();
                return snapshots.begin("race1", "h", null);
            }));
        }
        go.countDown();
        List<String> ids = new ArrayList<>();
        for (Future<Snapshot> f : begun) {
            ids.add(f.get().snapshotId());
        }
        pool.shutdown();

        assertThat(ids).as("one snapshot per identity, no duplicate-key error").hasSize(8).containsOnly(ids.get(0));
    }
}
