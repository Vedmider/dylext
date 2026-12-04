package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Mutation survivors (S5.19): a snapshot is comparable only if it describes exactly the indexed state. */
class SnapshotResolverComparableTest {

    private final SnapshotStore snapshots = mock(SnapshotStore.class);
    private final DigestStore digests = mock(DigestStore.class);
    private final SnapshotResolver resolver = new SnapshotResolver(snapshots, digests, "on");
    private final Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
    private final Snapshot ready = new Snapshot("s1", "r", "c1", null, "fp", Snapshot.Status.READY, t0, t0);

    @BeforeEach
    void currentState() {
        when(snapshots.latestReady("r")).thenReturn(Optional.of(ready));
        when(snapshots.latest("r")).thenReturn(Optional.of(ready));
        when(digests.worktreeFingerprint("r")).thenReturn(Optional.of("fp"));
        when(snapshots.graphVersionOf("s1")).thenReturn(7L);
        when(digests.graphVersion("r")).thenReturn(7L);
        when(snapshots.isComplete("s1")).thenReturn(true);
    }

    @Test
    void theReadySnapshotOfTheIndexedStateIsComparable() {
        assertThat(resolver.comparable("r", "c1")).contains(ready);
    }

    @Test
    void aNewerBuildingSnapshotMakesTheReadyOneStale() {
        when(snapshots.latest("r")).thenReturn(Optional.of(new Snapshot("s2", "r", "c1", null, "fp",
                Snapshot.Status.BUILDING, t0.plusSeconds(5), t0.plusSeconds(5))));
        assertThat(resolver.comparable("r", "c1")).isEmpty();
    }

    @Test
    void anOlderBuildingSnapshotDoesNot() {
        when(snapshots.latest("r")).thenReturn(Optional.of(new Snapshot("s0", "r", "c1", null, "fp",
                Snapshot.Status.BUILDING, t0.minusSeconds(5), t0.minusSeconds(5))));
        assertThat(resolver.comparable("r", "c1")).contains(ready);
    }

    @Test
    void aNewerFailedSnapshotDoesNot() {
        when(snapshots.latest("r")).thenReturn(Optional.of(new Snapshot("s2", "r", "c1", null, "fp",
                Snapshot.Status.FAILED, t0.plusSeconds(5), t0.plusSeconds(5))));
        assertThat(resolver.comparable("r", "c1")).contains(ready);
    }

    @Test
    void onModeReadsTheComparableSnapshotAndOtherwiseTheLiveIndex() {
        assertThat(resolver.readerFor("r", "c1").snapshotId()).isEqualTo("s1");
        assertThat(resolver.readerFor("r", "c2").snapshotId()).as("not comparable").isNull();
        assertThat(new SnapshotResolver(snapshots, digests, "off").readerFor("r", "c1").snapshotId()).isNull();
        assertThat(new SnapshotResolver(snapshots, digests, "shadow").readerFor("r", "c1").snapshotId()).isNull();
        when(snapshots.latestReady("r")).thenThrow(new IllegalStateException("db down"));
        assertThat(resolver.readerFor("r", "c1").snapshotId()).as("store failure").isNull();
    }

    @Test
    void anotherRevisionFingerprintGraphVersionOrAnIncompleteCaptureIsNotComparable() {
        assertThat(resolver.comparable("r", "c2")).as("revision").isEmpty();
        when(digests.worktreeFingerprint("r")).thenReturn(Optional.of("other"));
        assertThat(resolver.comparable("r", "c1")).as("fingerprint").isEmpty();
        when(digests.worktreeFingerprint("r")).thenReturn(Optional.of("fp"));
        when(digests.graphVersion("r")).thenReturn(8L);
        assertThat(resolver.comparable("r", "c1")).as("graph version").isEmpty();
        when(digests.graphVersion("r")).thenReturn(7L);
        when(snapshots.graphVersionOf("s1")).thenReturn(null);
        assertThat(resolver.comparable("r", "c1")).as("unknown version").isEmpty();
        when(snapshots.graphVersionOf("s1")).thenReturn(7L);
        when(snapshots.isComplete("s1")).thenReturn(false);
        assertThat(resolver.comparable("r", "c1")).as("incomplete").isEmpty();
    }
}
