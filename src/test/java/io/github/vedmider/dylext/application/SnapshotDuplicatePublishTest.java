package io.github.vedmider.dylext.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** F-043: two syncs that share one BUILDING snapshot both schedule its publish; the second must be a no-op. */
class SnapshotDuplicatePublishTest {

    private final SnapshotStore store = mock(SnapshotStore.class);

    private void status(Snapshot.Status st) {
        when(store.find("s1")).thenReturn(Optional.of(new Snapshot("s1", "r", "head", null, null, st,
                Instant.now(), Instant.now())));
    }

    @Test
    void publishingAnAlreadyReadySnapshotNeitherRecapturesNorMarksItFailed() {
        status(Snapshot.Status.READY);
        new SnapshotRecorder(store).ready(Optional.of("s1"));
        verify(store, never()).captureFiles(anyString());
        verify(store, never()).markReady(anyString());
        verify(store, never()).markFailed(anyString());
    }

    @Test
    void anIncrementalPublishOfAFailedSnapshotIsAlsoANoOp() {
        status(Snapshot.Status.FAILED);
        new SnapshotRecorder(store).ready(Optional.of("s1"), List.of("a.java"));
        verify(store, never()).captureIncremental(anyString(), any());
        verify(store, never()).markFailed(anyString());
    }

    @Test
    void aBuildingSnapshotIsStillCapturedAndPublished() {
        status(Snapshot.Status.BUILDING);
        new SnapshotRecorder(store).ready(Optional.of("s1"));
        verify(store).captureFiles("s1");
        verify(store).markReady("s1");
    }
}
