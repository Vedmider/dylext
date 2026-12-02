package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.model.Digest;
import io.github.vedmider.dylext.domain.model.Skeleton;
import io.github.vedmider.dylext.domain.model.Symbol;
import io.github.vedmider.dylext.domain.model.SymbolKind;
import io.github.vedmider.dylext.domain.port.in.LedgerUseCase;
import io.github.vedmider.dylext.domain.port.out.DigestStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;

/** F-046: evidence rows for N symbols cost one freshness check and two bulk reads, and are not ledger "served". */
class EvidenceDigestBatchingTest {

    private final DigestStore store = mock(DigestStore.class);
    private final LedgerUseCase ledger = mock(LedgerUseCase.class);
    private final FreshnessGate freshness = mock(FreshnessGate.class);
    private final ContextService context = new ContextService(store, ledger, mock(SummaryService.class), freshness);

    private static Symbol sym(String id) {
        return new Symbol(id, "r", "A.java", "java", SymbolKind.METHOD, "m", id.split(":", 3)[2], "void m()", "",
                1, 2, List.of(), "h");
    }

    private List<String> ids(int n) {
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ids.add("r:A.java:A#m" + i + "()");
        }
        return ids;
    }

    @Test
    void manyEvidenceDigestsAreReadInBulkWithOneFreshnessCheckAndNoLedgerEntry() {
        List<String> ids = ids(300);
        when(store.findSymbols(any())).thenReturn(ids.stream().map(EvidenceDigestBatchingTest::sym).toList());
        when(store.findSkeletons(any())).thenReturn(ids.stream().map(id -> new Skeleton(id, "h", "void m()", 2)).toList());

        Map<String, Digest> out = context.evidenceDigests(ids);

        assertThat(out.keySet()).containsExactlyElementsOf(ids);
        verify(freshness, times(1)).ensureFresh("r");
        verify(store, times(1)).findSymbols(any());
        verify(store, times(1)).findSkeletons(any());
        verify(store, never()).findSymbol(anyString());
        verify(ledger, never()).recordServed(any(), anyString(), anyString(), anyString());
    }

    @Test
    void aMissingSymbolFailsTheBatchLikeASingleDigestWould() {
        List<String> ids = ids(2);
        when(store.findSymbols(any())).thenReturn(List.of(sym(ids.get(0))));
        when(store.findSkeletons(any())).thenReturn(List.of(new Skeleton(ids.get(0), "h", "void m()", 2)));

        assertThatThrownBy(() -> context.evidenceDigests(ids)).isInstanceOf(NoSuchElementException.class)
                .hasMessageContaining(ids.get(1));
    }
}
