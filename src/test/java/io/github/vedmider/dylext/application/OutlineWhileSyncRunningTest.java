package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class OutlineWhileSyncRunningTest {

    private final DigestStore store = mock(DigestStore.class);
    private final FreshnessGate freshness = mock(FreshnessGate.class);
    private final ContextService context =
            new ContextService(store, mock(LedgerUseCase.class), mock(SummaryService.class), freshness);

    @Test
    void anUnknownPathWhileTheSyncIsStillRunningSaysRetryInsteadOfCheckThePath() {
        when(store.repoRoot("r")).thenReturn(Optional.of("/tmp/r"));
        when(store.symbolsInFile("r", "New.java")).thenReturn(List.of());
        when(freshness.isStale("r")).thenReturn(true);

        assertThatThrownBy(() -> context.outline("r", "New.java"))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining("sync still running")
                .hasMessageContaining("retry");
    }

    @Test
    void anUnknownPathOnAFreshIndexStillAsksToCheckThePath() {
        when(store.repoRoot("r")).thenReturn(Optional.of("/tmp/r"));
        when(store.symbolsInFile("r", "Nope.java")).thenReturn(List.of());

        assertThatThrownBy(() -> context.outline("r", "Nope.java"))
                .hasMessageContaining("check the path");
    }

    @Test
    void aQueryLongerThanTheLimitIsAnInvalidArgumentNotAScan() {
        when(store.repoRoot("r")).thenReturn(Optional.of("/tmp/r"));

        assertThatThrownBy(() -> context.searchSymbols("r", "x".repeat(ContextService.MAX_QUERY_CHARS + 1), 5))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("query too long");
    }
}
