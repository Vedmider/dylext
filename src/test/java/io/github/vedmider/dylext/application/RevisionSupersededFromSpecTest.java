package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.model.EpochRef;
import io.github.vedmider.dylext.domain.port.in.RepoCatalogUseCase;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.3b-revision-superseded.md, not from any implementation. */
class RevisionSupersededFromSpecTest {

    private final AnalysisStore store = mock(AnalysisStore.class);
    private final RepoCatalogUseCase catalog = mock(RepoCatalogUseCase.class);
    private GetEvidenceService svc;

    @BeforeEach
    void setup() {
        Evidence ev = new Evidence("e1", EvidenceCategory.CALLER, "repo://r/a#A", "a", 1, 2, "rev1", "dylext_ast",
                Freshness.VERIFIED, "sig", 1, true);
        AnalysisResult r = new AnalysisResult("A-1", "r", "rev1", "analyze_impact", 0, 0, List.of(), List.of(),
                Instant.now().plusSeconds(60), List.of(ev));
        when(store.find(org.mockito.ArgumentMatchers.eq("A-1"), any(Instant.class))).thenReturn(Optional.of(r));
        when(store.findEvidence(org.mockito.ArgumentMatchers.eq("A-1"), any(), any())).thenReturn(List.of(ev));
        svc = new GetEvidenceService(store, () -> catalog, null, null, () -> null);
    }

    private AnalysisEnvelope drill() {
        return svc.getEvidence("A-1", List.of("e1"), 0);
    }

    @Test
    void unchangedHeadAddsNothing() {
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "rev1"));
        AnalysisEnvelope e = drill();
        assertThat(e.limitations()).doesNotContain(Limitation.REVISION_SUPERSEDED);
        assertThat(((GetEvidencePayload) e.payload()).supersededBy()).isNull();
    }

    @Test
    void advancedHeadIsDisclosedAndEvidenceIsUnchanged() {
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", "rev2"));
        AnalysisEnvelope e = drill();
        assertThat(e.limitations()).containsExactly(Limitation.REVISION_SUPERSEDED);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.supersededBy()).isEqualTo("rev2");
        assertThat(p.evidence().get(0).revision()).isEqualTo("rev1");
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
    }

    @Test
    void unindexedRepoAndCatalogFailureAddNothing() {
        when(catalog.epochFor("r")).thenReturn(EpochRef.committed("r", null));
        assertThat(drill().limitations()).isEmpty();
        when(catalog.epochFor("r")).thenThrow(new IllegalStateException("db"));
        assertThat(drill().limitations()).isEmpty();
    }
}
