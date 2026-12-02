package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.port.in.CodeCorpusUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.1-code-corpus-freshness.md (UC-G1.3, UC-G1.4). */
class CodeCorpusServiceTest {

    private final DigestStore store = mock(DigestStore.class);
    private final FreshnessGate gate = mock(FreshnessGate.class);

    @Test
    void aSyncPastTheBoundIsReportedAsStalenessUnverified() {
        when(store.findSymbols(anyList())).thenReturn(List.of());
        when(store.repoCursor("a")).thenReturn(Optional.of("rev"));
        when(gate.isStale("a")).thenReturn(true);

        CodeCorpusUseCase.Verified v = new CodeCorpusService(store, gate).verify(List.of("a:X.java:X"));

        assertThat(v.stalenessStatus()).isEqualTo("staleness_unverified");
    }

    @Test
    void idsOfTwoReposAreSyncedOncePerRepo() {
        when(store.findSymbols(anyList())).thenReturn(List.of());
        when(store.repoCursor("a")).thenReturn(Optional.of("rev"));

        new CodeCorpusService(store, gate).verify(List.of("a:X.java:X", "b:Y.java:Y", "a:Z.java:Z", "noprefix"));

        verify(gate, times(1)).ensureFresh("a");
        verify(gate, times(1)).ensureFresh("b");
        verify(gate, times(2)).ensureFresh(org.mockito.ArgumentMatchers.anyString());
    }
}
