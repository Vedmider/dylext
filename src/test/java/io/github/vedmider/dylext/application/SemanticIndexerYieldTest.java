package io.github.vedmider.dylext.application;

import io.github.vedmider.dylext.domain.port.out.Embedder;
import io.github.vedmider.dylext.domain.port.out.EmbeddingStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Authored from specs/S5.11b-background-symbol-embeddings.md (background work yields to tool calls). */
class SemanticIndexerYieldTest {

    private final EmbeddingStore store = mock(EmbeddingStore.class);
    private final Embedder embedder = mock(Embedder.class);

    private SemanticIndexer indexer(InteractiveActivity activity) {
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("embedder", embedder);
        SemanticIndexer s = new SemanticIndexer(store, beans.getBeanProvider(Embedder.class), 32, 600_000, null,
                activity, 3000);
        when(embedder.model()).thenReturn("m");
        when(store.missing(anyString(), anyInt(), anyList())).thenReturn(List.of());
        return s;
    }

    @Test
    void noBatchRunsWhileToolCallsAreArriving() throws Exception {
        InteractiveActivity activity = new InteractiveActivity();
        activity.touch();

        indexer(activity).scheduled();
        Thread.sleep(200);

        verify(store, never()).missing(anyString(), anyInt(), anyList());
    }

    @Test
    void anIdleServerEmbeds() {
        indexer(new InteractiveActivity()).scheduled();

        verify(store, timeout(2000)).missing("m", 32, List.of());
    }

    @Test
    void aRepoAnAgentIsWaitingOnIsEmbeddedEvenWhileToolCallsArrive() throws Exception {
        InteractiveActivity activity = new InteractiveActivity();
        activity.touch();
        SemanticIndexer s = indexer(activity);
        when(store.missing(anyString(), anyInt(), anyList())).thenReturn(List.of(
                new EmbeddingStore.Pending("k-wanted", "t", true), new EmbeddingStore.Pending("k-other", "t", false)));
        when(embedder.embed(anyList()))
                .thenReturn(new Embedder.Batch("m", 2, List.of(new float[] {1, 0})));
        s.want("r1");

        s.scheduled();

        verify(store, timeout(2000)).save(eq("m"), eq(2), eq(List.of("k-wanted")), any());
        verify(embedder, timeout(2000)).embed(List.of("t"));
    }
}
