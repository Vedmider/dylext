package io.github.vedmider.dylext.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** S2.10: a snapshot blocked by a queued reopen is retried exactly maxRetries times, then marked FAILED. */
class SnapshotPendingRetryTest {

    @Test
    void aSnapshotStillBlockedAfterTheLastRetryIsMarkedFailedWithoutAnExtraAttempt() throws Exception {
        SnapshotStore store = mock(SnapshotStore.class);
        DigestStore gate = mock(DigestStore.class);
        when(store.find("s1")).thenReturn(Optional.of(new Snapshot("s1", "r", "head", null, null,
                Snapshot.Status.BUILDING, Instant.now(), Instant.now())));
        when(gate.hasPendingReopen("r")).thenReturn(true);
        SnapshotRecorder recorder = new SnapshotRecorder(store, 20, true, gate, null, List.of());
        recorder.setPendingRetry(1, 3);

        recorder.ready(Optional.of("s1"));

        verify(store, timeout(5000)).markFailed("s1");
        Thread.sleep(100);
        verify(gate, times(4)).hasPendingReopen("r");
        verify(store, never()).markReady("s1");
        recorder.shutdown();
    }
}
