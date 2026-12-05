package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.port.in.SyncUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import io.github.vedmider.dylext.domain.port.out.VcsClient;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.30-store-operations.md (UC-G30.6), not from any implementation. */
class ReaderBranchFromSpecTest {

    private final DigestStore store = mock(DigestStore.class);
    private final VcsClient vcs = mock(VcsClient.class);
    private final FreshnessGate gate = new FreshnessGate(store, vcs, mock(SyncUseCase.class), true,
            new SimpleMeterRegistry(), FreshnessGate.Settings.DEFAULTS, null, new StoreRole(StoreRole.READER), null);

    private void indexed(String branch, String cursor, String localBranch, String localHead) {
        when(store.repoRoot("r")).thenReturn(Optional.of("/tmp/r"));
        when(store.repoBranch("r")).thenReturn(Optional.ofNullable(branch));
        when(store.repoCursor("r")).thenReturn(Optional.of(cursor));
        when(vcs.isRepo("/tmp/r")).thenReturn(true);
        when(vcs.currentBranch("/tmp/r")).thenReturn(localBranch);
        when(vcs.headSha("/tmp/r")).thenReturn(localHead);
    }

    @Test
    void aReaderOnABranchTheOwnerNeverIndexedReportsBranchNotIndexed() {
        indexed("main", "abc", "feature", "def");

        gate.ensureFresh("r");

        assertThat(gate.branchNotIndexed("r")).isTrue();
        assertThat(gate.isStale("r")).isTrue();
    }

    @Test
    void aReaderOnTheIndexedBranchBehindHeadIsOnlyStale() {
        indexed("main", "abc", "main", "def");

        gate.ensureFresh("r");

        assertThat(gate.branchNotIndexed("r")).isFalse();
        assertThat(gate.isStale("r")).isTrue();
    }

    @Test
    void aReaderAtTheIndexedHeadIsFreshAgainAfterBeingStale() {
        indexed("main", "abc", "main", "def");
        gate.ensureFresh("r");
        indexed("main", "def", "main", "def");

        gate.ensureFresh("r");

        assertThat(gate.isStale("r")).isFalse();
    }
}
