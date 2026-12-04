package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.model.IndexGeneration;
import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class FreshnessGateTest {

    private static FreshnessGate driftingGate(DigestStore store, VcsClient vcs, SyncUseCase sync) {
        when(store.repoRoot("r")).thenReturn(Optional.of("/tmp/r"));
        when(vcs.isRepo("/tmp/r")).thenReturn(true);
        when(vcs.headSha("/tmp/r")).thenReturn("new");
        when(store.repoCursor("r")).thenReturn(Optional.of("old"));
        when(store.indexGeneration("r")).thenReturn(Integer.MAX_VALUE);
        return new FreshnessGate(store, vcs, sync, true, new io.micrometer.core.instrument.simple.SimpleMeterRegistry());
    }

    @Test
    void aSlowSyncIsWaitedForBoundedSharedByConcurrentReadersAndFlaggedStaleUntilItFinishes() throws Exception {
        DigestStore store = mock(DigestStore.class);
        VcsClient vcs = mock(VcsClient.class);
        SyncUseCase sync = mock(SyncUseCase.class);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        when(sync.sync("r", "/tmp/r")).thenAnswer(i -> {
            release.await();
            return null;
        });
        driftingGate(store, vcs, sync);
        FreshnessGate gate = new FreshnessGate(store, vcs, sync, true, new SimpleMeterRegistry(),
                FreshnessGate.Settings.DEFAULTS.withMaxWaitMs(100), null, null, null);

        long t0 = System.nanoTime();
        gate.ensureFresh("r");
        gate.ensureFresh("r");
        assertThat(java.time.Duration.ofNanos(System.nanoTime() - t0)).isLessThan(java.time.Duration.ofSeconds(2));
        assertThat(gate.isStale("r")).isTrue();
        org.mockito.Mockito.verify(sync, org.mockito.Mockito.times(1)).sync("r", "/tmp/r");

        release.countDown();
        long deadline = System.currentTimeMillis() + 5000;
        while (gate.isStale("r") && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertThat(gate.isStale("r")).isFalse();
    }

    @Test
    void anInstantlyFailingSyncNeverLeavesItsFutureBehind() {
        for (int i = 0; i < 300; i++) {
            DigestStore store = mock(DigestStore.class);
            VcsClient vcs = mock(VcsClient.class);
            SyncUseCase sync = mock(SyncUseCase.class);
            when(sync.sync("r", "/tmp/r")).thenThrow(new IllegalStateException("git broke")).thenReturn(null);
            FreshnessGate gate = driftingGate(store, vcs, sync);
            gate.ensureFresh("r");
            gate.ensureFresh("r");
            assertThat(gate.isStale("r")).as("run %d", i).isFalse();
        }
    }

    @Test
    void aFailedSyncMarksTheRepoStaleUntilALaterSyncSucceeds() {
        DigestStore store = mock(DigestStore.class);
        VcsClient vcs = mock(VcsClient.class);
        SyncUseCase sync = mock(SyncUseCase.class);
        when(sync.sync("r", "/tmp/r")).thenThrow(new IllegalStateException("git broke")).thenReturn(null);
        FreshnessGate gate = driftingGate(store, vcs, sync);

        gate.ensureFresh("r");
        assertThat(gate.isStale("r")).isTrue();
        gate.ensureFresh("r");
        assertThat(gate.isStale("r")).isFalse();
    }

    @Test
    void aRepoThatWasNeverIndexedIsSkippedWithoutTouchingGit() {
        DigestStore store = mock(DigestStore.class);
        VcsClient vcs = mock(VcsClient.class);
        SyncUseCase sync = mock(SyncUseCase.class);
        org.mockito.Mockito.when(store.repoRoot("unknown")).thenReturn(java.util.Optional.empty());

        new FreshnessGate(store, vcs, sync, true, new io.micrometer.core.instrument.simple.SimpleMeterRegistry())
                .ensureFresh("unknown");

        org.mockito.Mockito.verifyNoInteractions(vcs, sync);
    }

    @Test
    void aFailedSyncDoesNotFailTheReadButIsCountedPerRepo() {
        DigestStore store = mock(DigestStore.class);
        VcsClient vcs = mock(VcsClient.class);
        SyncUseCase sync = mock(SyncUseCase.class);
        when(store.repoRoot("r")).thenReturn(Optional.of("/tmp/r"));
        when(vcs.isRepo("/tmp/r")).thenReturn(true);
        when(vcs.headSha("/tmp/r")).thenReturn("new");
        when(store.repoCursor("r")).thenReturn(Optional.of("old"));
        when(store.indexGeneration("r")).thenReturn(IndexGeneration.CURRENT);
        when(sync.sync(anyString(), anyString())).thenThrow(new IllegalStateException("boom"));
        SimpleMeterRegistry metrics = new SimpleMeterRegistry();

        new FreshnessGate(store, vcs, sync, true, metrics).ensureFresh("r");

        assertThat(metrics.counter("dylext.freshness.sync.failures", "repo", "r").count()).isEqualTo(1.0);
    }
}
