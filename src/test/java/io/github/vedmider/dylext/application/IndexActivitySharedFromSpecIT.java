package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.out.IndexActivityStore;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Authored from specs/S5.37-multi-instance-state.md (UC-G37.2), not from any implementation. */
@SpringBootTest(properties = "dylext.snapshots.async=false")
class IndexActivitySharedFromSpecIT extends SharedPostgresTestBase {

    @Autowired
    private IndexActivityStore store;

    private final AtomicLong clock = new AtomicLong(System.currentTimeMillis());

    private IndexActivity instance(String id) {
        return new IndexActivity(store, id, 30_000, 0, clock::get);
    }

    @Test
    void aSecondInstanceSeesAnotherInstancesIndexAndItsHead() {
        IndexActivity a = instance("a");
        IndexActivity b = instance("b");

        a.begin("r", "abc123");

        assertThat(b.isBuilding("r")).isTrue();
        assertThat(b.buildingHead("r")).contains("abc123");
        a.end("r");
        assertThat(b.isBuilding("r")).isFalse();
    }

    @Test
    void aCrashedInstancesActivityExpiresWithoutHeartbeat() {
        IndexActivity a = instance("a");
        IndexActivity b = instance("b");
        a.begin("r", "abc123");

        clock.addAndGet(31_000);

        assertThat(b.isBuilding("r")).as("no heartbeat for longer than the ttl").isFalse();
        a.heartbeat();
        assertThat(b.isBuilding("r")).as("a live index keeps its row fresh").isTrue();
    }
}
