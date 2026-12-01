package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.model.ParityResult;
import io.github.vedmider.dylext.domain.model.Snapshot;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.SnapshotStore;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** Authored from specs/S2.6-snapshot-read-parity.md, not from any implementation. */
class SnapshotParityCheckFromSpecTest {

    private static final String SYM = "r:A.java:A#hot()";
    private final SnapshotStore snapshots = mock(SnapshotStore.class);
    private final DigestStore digests = mock(DigestStore.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private static Snapshot snap(String id, String base, Snapshot.Status st, long at) {
        return new Snapshot(id, "r", base, null, null, st, Instant.ofEpochSecond(at), Instant.ofEpochSecond(at));
    }

    private SnapshotParityCheck check(String mode, double sample) {
        return new SnapshotParityCheck(snapshots, digests, meters, mode, sample, Runnable::run);
    }

    private ParityResult recorded() {
        ArgumentCaptor<ParityResult> c = ArgumentCaptor.forClass(ParityResult.class);
        verify(snapshots).recordParity(c.capture());
        return c.getValue();
    }

    @BeforeEach
    void setup() {
        Snapshot ready = snap("s1", "abc", Snapshot.Status.READY, 10);
        when(snapshots.latestReady("r")).thenReturn(Optional.of(ready));
        when(snapshots.latest("r")).thenReturn(Optional.of(ready));
        when(digests.callersOf(SYM)).thenReturn(List.of("r:B.java:B#b()", "r:C.java:C#c()"));
        when(snapshots.isComplete(anyString())).thenReturn(true);
    }

    @Test
    void equalCallerSetsAreAMatch() {
        when(snapshots.callersOf("s1", SYM)).thenReturn(List.of("r:C.java:C#c()", "r:B.java:B#b()"));

        check("shadow", 1.0).afterAnalyze("A-1", "r", "abc", SYM);

        ParityResult r = recorded();
        assertThat(r.outcome()).isEqualTo("match");
        assertThat(r.globalCount()).isEqualTo(2);
        assertThat(r.snapshotCount()).isEqualTo(2);
        assertThat(r.snapshotId()).isEqualTo("s1");
        assertThat(meters.counter("dylext.snapshot.parity", "outcome", "match").count()).isEqualTo(1.0);
    }

    @Test
    void differingSetsAreAMismatchNamingMissingAndExtraIds() {
        when(snapshots.callersOf("s1", SYM)).thenReturn(List.of("r:B.java:B#b()", "r:Z.java:Z#z()"));

        check("shadow", 1.0).afterAnalyze("A-1", "r", "abc", SYM);

        ParityResult r = recorded();
        assertThat(r.outcome()).isEqualTo("mismatch");
        assertThat(r.missingSample()).containsExactly("r:C.java:C#c()");
        assertThat(r.extraSample()).containsExactly("r:Z.java:Z#z()");
    }

    @Test
    void noReadySnapshotAtTheEpochCommitOrANewerBuildingOneIsLag() {
        check("shadow", 1.0).afterAnalyze("A-1", "r", "other-commit", SYM);
        assertThat(recorded().outcome()).isEqualTo("lag");

        org.mockito.Mockito.reset(snapshots);
        when(snapshots.latestReady("r")).thenReturn(Optional.of(snap("s1", "abc", Snapshot.Status.READY, 10)));
        when(snapshots.latest("r")).thenReturn(Optional.of(snap("s2", "abc", Snapshot.Status.BUILDING, 20)));
        when(snapshots.isComplete(anyString())).thenReturn(true);
        check("shadow", 1.0).afterAnalyze("A-2", "r", "abc", SYM);
        assertThat(recorded().outcome()).isEqualTo("lag");
        verify(snapshots, never()).callersOf(anyString(), anyString());
    }

    @Test
    void aThrowingCheckIsRecordedAsErrorAndNeverPropagates() {
        when(snapshots.callersOf("s1", SYM)).thenThrow(new IllegalStateException("db"));

        check("shadow", 1.0).afterAnalyze("A-1", "r", "abc", SYM);

        assertThat(recorded().outcome()).isEqualTo("error");
    }

    @Test
    void offAndAZeroSampleDoNothing() {
        check("off", 1.0).afterAnalyze("A-1", "r", "abc", SYM);
        check("shadow", 0.0).afterAnalyze("A-1", "r", "abc", SYM);

        verify(snapshots, never()).recordParity(any());
        verify(snapshots, never()).latestReady(anyString());
    }

    @Test
    void anInvalidModeOrSampleIsRejected() {
        assertThatThrownBy(() -> check("bogus", 1.0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> check("shadow", 1.5)).isInstanceOf(IllegalArgumentException.class);
    }
}
