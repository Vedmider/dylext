package io.github.vedmider.dylext.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.Limitation;
import io.github.vedmider.dylext.domain.analysis.OmittedEntry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.1-unified-analysis-envelope.md, not from any implementation. */
class AnalysisEnvelopeFromSpecTest {

    private static AnalysisEnvelope envelope() {
        return AnalysisEnvelope.builder()
                .repoId("dylext")
                .repoRevision("abc123")
                .status(AnalysisStatus.COMPLETE)
                .payload(List.of("skeleton"))
                .tokensUsed(10)
                .tokenBudget(100)
                .build();
    }

    @Test
    void statusMapsToItsWireStringAndBack() {
        for (AnalysisStatus s : AnalysisStatus.values()) {
            assertEquals(s, AnalysisStatus.fromWire(s.wire()));
        }
        assertEquals("complete", AnalysisStatus.COMPLETE.wire());
        assertEquals("partial", AnalysisStatus.PARTIAL.wire());
        assertEquals("building", AnalysisStatus.BUILDING.wire());
        assertEquals("failed", AnalysisStatus.FAILED.wire());
    }

    @Test
    void limitationMapsToItsWireStringAndBack() {
        for (Limitation l : Limitation.values()) {
            assertEquals(l, Limitation.fromWire(l.wire()));
        }
        assertEquals("sestacon_unavailable", Limitation.SESTACON_UNAVAILABLE.wire());
        assertEquals("unresolved_dynamic_edges", Limitation.UNRESOLVED_DYNAMIC_EDGES.wire());
        assertEquals("metadata_heavy", Limitation.METADATA_HEAVY.wire());
    }

    @Test
    void unknownWireStatusIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> AnalysisStatus.fromWire("done"));
    }

    @Test
    void unknownWireLimitationIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> Limitation.fromWire("made_up"));
    }

    @Test
    void builtEnvelopeExposesSuppliedFields() {
        AnalysisEnvelope e = envelope();
        assertEquals("dylext", e.repoId());
        assertEquals("abc123", e.repoRevision());
        assertEquals(AnalysisStatus.COMPLETE, e.status());
        assertEquals(List.of("skeleton"), e.payload());
        assertEquals(10, e.tokensUsed());
        assertEquals(100, e.tokenBudget());
    }

    @Test
    void nullCollectionsReadBackAsEmpty() {
        AnalysisEnvelope e = AnalysisEnvelope.builder()
                .repoId("dylext").repoRevision("r").status(AnalysisStatus.COMPLETE)
                .payload("p").tokensUsed(0).tokenBudget(0)
                .omitted(null).limitations(null)
                .build();
        assertTrue(e.omitted().isEmpty());
        assertTrue(e.limitations().isEmpty());
    }

    @Test
    void returnedCollectionsAreUnmodifiable() {
        AnalysisEnvelope e = envelope();
        assertThrows(UnsupportedOperationException.class,
                () -> e.limitations().add(Limitation.INDEX_PARTIAL));
        assertThrows(UnsupportedOperationException.class,
                () -> e.omitted().add(new OmittedEntry("caller", 1, List.of("x"))));
    }

    @Test
    void duplicateLimitationsCollapsePreservingOrder() {
        AnalysisEnvelope e = AnalysisEnvelope.builder()
                .repoId("dylext").repoRevision("r").status(AnalysisStatus.PARTIAL)
                .payload("p").tokensUsed(0).tokenBudget(0)
                .limitations(List.of(Limitation.SESTACON_UNAVAILABLE,
                        Limitation.INDEX_PARTIAL, Limitation.SESTACON_UNAVAILABLE))
                .build();
        assertEquals(List.of(Limitation.SESTACON_UNAVAILABLE, Limitation.INDEX_PARTIAL),
                e.limitations());
    }

    @Test
    void generatedAnalysisIdIsUuidVersion7() {
        UUID id = UUID.fromString(envelope().analysisId());
        assertEquals(7, id.version());
    }

    @Test
    void successiveEnvelopesHaveDistinctAnalysisIds() {
        assertNotEquals(envelope().analysisId(), envelope().analysisId());
    }

    @Test
    void nullRequiredFieldIsRejected() {
        assertThrows(NullPointerException.class, () -> AnalysisEnvelope.builder()
                .repoId("dylext").repoRevision("r").status(null)
                .payload("p").tokensUsed(0).tokenBudget(0).build());
    }
}
