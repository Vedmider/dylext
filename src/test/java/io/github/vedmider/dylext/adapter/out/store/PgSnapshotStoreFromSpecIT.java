package io.github.vedmider.dylext.adapter.out.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.model.Snapshot.Status;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Authored from specs/S2.1-snapshot-entity-and-store.md, not from any implementation. */
@Testcontainers
@SpringBootTest
class PgSnapshotStoreFromSpecIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @Autowired
    private SnapshotStore snapshots;

    private static String repo() {
        return "snap-" + UUID.randomUUID();
    }

    @Test
    void beginCreatesABuildingCleanSnapshotWithATimeOrderedId() {
        Snapshot s = snapshots.begin(repo(), "aaa111", null, null);

        assertThat(s.status()).isEqualTo(Status.BUILDING);
        assertThat(s.isDirty()).isFalse();
        assertThat(s.parentRevision()).isNull();
        assertThat(UUID.fromString(s.snapshotId()).version()).isEqualTo(7);
    }

    @Test
    void sameIdentityIsReusedAndADifferentBaseRevisionIsANewSnapshot() {
        String r = repo();
        Snapshot a = snapshots.begin(r, "aaa111", null, null);

        assertThat(snapshots.begin(r, "aaa111", null, null).snapshotId()).isEqualTo(a.snapshotId());
        assertThat(snapshots.begin(r, "bbb222", "aaa111", null).snapshotId()).isNotEqualTo(a.snapshotId());
    }

    @Test
    void aFingerprintMakesADistinctDirtySnapshotOfTheSameBaseRevision() {
        String r = repo();
        Snapshot clean = snapshots.begin(r, "aaa111", null, null);
        Snapshot dirty = snapshots.begin(r, "aaa111", null, "fp-1");

        assertThat(dirty.snapshotId()).isNotEqualTo(clean.snapshotId());
        assertThat(dirty.isDirty()).isTrue();
        assertThat(snapshots.findByIdentity(r, "aaa111", "fp-1")).map(Snapshot::snapshotId)
                .contains(dirty.snapshotId());
        assertThat(snapshots.begin(r, "aaa111", null, "fp-2").snapshotId()).isNotEqualTo(dirty.snapshotId());
    }

    @Test
    void lifecycleTransitionsAreOnlyAllowedFromBuilding() {
        Snapshot s = snapshots.begin(repo(), "aaa111", null, null);
        snapshots.markReady(s.snapshotId());

        assertThat(snapshots.find(s.snapshotId()).orElseThrow().status()).isEqualTo(Status.READY);
        assertThatThrownBy(() -> snapshots.markReady(s.snapshotId())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> snapshots.markFailed(s.snapshotId())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> snapshots.markReady("no-such-id")).isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void aFailedIdentityIsReopenedAsBuildingWithTheSameId() {
        String r = repo();
        Snapshot s = snapshots.begin(r, "aaa111", null, null);
        snapshots.markFailed(s.snapshotId());

        Snapshot again = snapshots.begin(r, "aaa111", null, null);

        assertThat(again.snapshotId()).isEqualTo(s.snapshotId());
        assertThat(again.status()).isEqualTo(Status.BUILDING);
    }

    @Test
    void latestReadyIgnoresUnfinishedSnapshotsAndPrefersTheMostRecentlyTouched() {
        String r = repo();
        assertThat(snapshots.latestReady(r)).isEmpty();
        Snapshot a = snapshots.begin(r, "aaa111", null, null);
        snapshots.markReady(a.snapshotId());
        Snapshot b = snapshots.begin(r, "bbb222", "aaa111", null);
        assertThat(snapshots.latestReady(r)).map(Snapshot::snapshotId).contains(a.snapshotId());
        snapshots.markReady(b.snapshotId());
        assertThat(snapshots.latestReady(r)).map(Snapshot::snapshotId).contains(b.snapshotId());

        snapshots.begin(r, "aaa111", null, null);

        assertThat(snapshots.latestReady(r)).map(Snapshot::snapshotId).contains(a.snapshotId());
    }

    @Test
    void nullRepoOrBaseRevisionIsRejected() {
        assertThatThrownBy(() -> snapshots.begin(null, "aaa111", null, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> snapshots.begin(repo(), null, null, null)).isInstanceOf(NullPointerException.class);
    }
}
