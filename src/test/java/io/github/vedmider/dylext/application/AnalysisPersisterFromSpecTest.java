package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

/** Authored from specs/S1.2b-retention-wiring.md, not from any implementation. */
class AnalysisPersisterFromSpecTest {

    private final AnalysisStore store = mock(AnalysisStore.class);
    private final AnalysisPersister persister = new AnalysisPersister(store, 7);
    private final AnalysisResult result = new AnalysisResult("a", "r", "rev", "w", 0, 0, List.of(),
            List.of(), Instant.now().plusSeconds(60), List.of());

    @Test
    void savesThenSweepsThenEnforcesRingInOrder() {
        persister.persist(result);
        InOrder o = inOrder(store);
        o.verify(store).save(result);
        o.verify(store).sweepExpired(any(Instant.class));
        o.verify(store).enforceRing(7);
    }

    @Test
    void sweepFailureDoesNotFailPersistAndRingStillRuns() {
        when(store.sweepExpired(any())).thenThrow(new IllegalStateException("db"));
        persister.persist(result);
        verify(store).enforceRing(7);
    }

    @Test
    void ringFailureDoesNotFailPersist() {
        when(store.enforceRing(7)).thenThrow(new IllegalStateException("db"));
        persister.persist(result);
        verify(store).save(result);
    }

    @Test
    void saveFailurePropagatesAndSkipsHousekeeping() {
        doThrow(new IllegalStateException("db")).when(store).save(result);
        assertThatThrownBy(() -> persister.persist(result)).isInstanceOf(IllegalStateException.class);
        verify(store, never()).sweepExpired(any());
        verify(store, never()).enforceRing(7);
        assertThat(true).isTrue();
    }
}
