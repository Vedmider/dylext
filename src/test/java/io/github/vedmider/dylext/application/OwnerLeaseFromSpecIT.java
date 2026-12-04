package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.SharedPostgresTestBase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.OwnerLeaseStore;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Authored from specs/S5.30-store-operations.md (part 1), not from any implementation. */
@SpringBootTest(properties = {"dylext.snapshots.async=false", "dylext.store.lease.enabled=true",
        "dylext.store.lease.ttl=PT30S", "dylext.store.lease.renew-ms=3600000"})
class OwnerLeaseFromSpecIT extends SharedPostgresTestBase {

    private static final long TTL = 30_000;

    @Autowired
    private OwnerLeaseStore leases;
    @Autowired
    private OwnerLease own;
    @Autowired
    private StoreRole role;
    @Autowired
    private DigestStore digests;
    @Autowired
    private JdbcTemplate jdbc;

    private final AtomicLong clock = new AtomicLong(System.currentTimeMillis());

    private OwnerLease other(String id) {
        return new OwnerLease(leases, true, TTL, id, clock::get);
    }

    @Test
    void secondOwnerCannotWrite() {
        own.renew();
        OwnerLease second = other("second");

        second.renew();

        assertThat(own.held()).isTrue();
        assertThat(second.held()).isFalse();
        assertThatThrownBy(second::checkFence).hasMessageContaining("write lease");
        assertThat(role.reader()).as("the lease holder is an owner").isFalse();
    }

    @Test
    void anotherOwnerTakesOverAfterExpiryWithANewToken() {
        jdbc.update("DELETE FROM owner_lease");   // the context's own instance took it at start
        OwnerLease first = other("first");
        first.renew();
        assertThat(first.held()).isTrue();
        long token = first.token();
        OwnerLease second = other("second");

        clock.addAndGet(TTL + 1);
        second.renew();

        assertThat(second.held()).isTrue();
        assertThat(second.token()).isGreaterThan(token);
        assertThatThrownBy(first::checkFence).as("the paused holder is fenced").hasMessageContaining("write lease");
    }

    @Test
    void aStaleHolderCannotCommitAFileWriteAndBecomesAReader() {
        own.renew();
        jdbc.update("UPDATE owner_lease SET holder = 'someone-else', token = token + 1, expires_at = ?",
                System.currentTimeMillis() + 60_000);

        assertThatThrownBy(() -> digests.atomically(() -> { })).hasMessageContaining("write lease");
        own.renew();
        assertThat(role.reader()).as("an owner without the lease answers as a reader").isTrue();
    }
}
