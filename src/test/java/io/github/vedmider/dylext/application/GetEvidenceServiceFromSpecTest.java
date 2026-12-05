package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.vedmider.dylext.domain.analysis.AnalysisEnvelope;
import io.github.vedmider.dylext.domain.analysis.AnalysisResult;
import io.github.vedmider.dylext.domain.analysis.AnalysisStatus;
import io.github.vedmider.dylext.domain.analysis.DylextToolException;
import io.github.vedmider.dylext.domain.analysis.ErrorCode;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.GetEvidencePayload;
import io.github.vedmider.dylext.domain.port.out.AnalysisStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.3-get-evidence-tool.md, not from any implementation. */
class GetEvidenceServiceFromSpecTest {

    private static Evidence ev(String id, int cost) {
        return new Evidence(id, EvidenceCategory.CALLER, "repo://dylext/A.java#A.m()", "A.java",
                1, 2, "r1", "dylext_ast", Freshness.VERIFIED, "body " + id, cost, true);
    }

    /** In-memory AnalysisStore honoring the S1.2 contract (TTL + request-order findEvidence). */
    private static final class FakeStore implements AnalysisStore {
        private AnalysisResult result;

        FakeStore(AnalysisResult r) {
            this.result = r;
        }

        @Override
        public void save(AnalysisResult r) {
            this.result = r;
        }

        @Override
        public Optional<AnalysisResult> find(String analysisId, Instant now) {
            if (result == null || !result.analysisId().equals(analysisId)
                    || !now.isBefore(result.expiresAt())) {
                return Optional.empty();
            }
            return Optional.of(result);
        }

        @Override
        public List<Evidence> findEvidence(String analysisId, List<String> ids, Instant now) {
            if (find(analysisId, now).isEmpty()) {
                return List.of();
            }
            List<Evidence> out = new ArrayList<>();
            for (String id : ids) {
                result.evidence().stream().filter(e -> e.evidenceId().equals(id))
                        .findFirst().ifPresent(out::add);
            }
            return out;
        }

        @Override
        public int sweepExpired(Instant now) {
            return 0;
        }

        @Override
        public int enforceRing(int maxAnalyses) {
            return 0;
        }
    }

    private static GetEvidenceService serviceWith(List<Evidence> evidence) {
        AnalysisResult r = new AnalysisResult("A-1", "dylext", "r1", "analyze_impact", 1000, 0,
                List.of(), List.of(), Instant.now().plusSeconds(3600), evidence);
        return new GetEvidenceService(new FakeStore(r));
    }

    @Test
    void drillTwoIdsWithinBudgetReturnsBothInOrder() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5), ev("e2", 7)))
                .getEvidence("A-1", List.of("e1", "e2"), 100);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.evidence()).extracting(Evidence::evidenceId).containsExactly("e1", "e2");
        assertThat(p.missing()).isEmpty();
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
        assertThat(e.tokensUsed()).isEqualTo(12);
        assertThat(e.tokenBudget()).isEqualTo(100);
    }

    @Test
    void aNegativeBudgetIsReportedAsZeroUnbounded() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5))).getEvidence("A-1", List.of("e1"), -7);
        assertThat(e.tokenBudget()).isZero();
    }

    @Test
    void aZeroBudgetIsUnboundedAndReturnsEveryRow() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5), ev("e2", 7))).getEvidence("A-1", List.of("e1", "e2"), 0);
        assertThat(((GetEvidencePayload) e.payload()).evidence()).extracting(Evidence::evidenceId)
                .containsExactly("e1", "e2");
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
    }

    @Test
    void unknownEvidenceIdIsReportedAsMissingNotAnError() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5)))
                .getEvidence("A-1", List.of("e1", "nope"), 100);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.evidence()).extracting(Evidence::evidenceId).containsExactly("e1");
        assertThat(p.missing()).containsExactly("nope");
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
    }

    @Test
    void budgetThatFitsOnlyFirstOmitsSecond() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5), ev("e2", 7)))
                .getEvidence("A-1", List.of("e1", "e2"), 6);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.evidence()).extracting(Evidence::evidenceId).containsExactly("e1");
        assertThat(e.tokensUsed()).isEqualTo(5);
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
        assertThat(e.omitted()).singleElement().satisfies(o -> {
            assertThat(o.category()).isEqualTo("budget");
            assertThat(o.evidenceIds()).containsExactly("e2");
        });
    }

    @Test
    void firstItemOverBudgetIsOmittedWithZeroTokensUsed() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 50)))
                .getEvidence("A-1", List.of("e1"), 10);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.evidence()).isEmpty();
        assertThat(e.tokensUsed()).isZero();
        assertThat(e.status()).isEqualTo(AnalysisStatus.PARTIAL);
    }

    @Test
    void nonPositiveBudgetIsUnbounded() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5), ev("e2", 7)))
                .getEvidence("A-1", List.of("e1", "e2"), 0);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.evidence()).hasSize(2);
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
    }

    @Test
    void emptyEvidenceIdsIsComplete() {
        AnalysisEnvelope e = serviceWith(List.of(ev("e1", 5)))
                .getEvidence("A-1", List.of(), 100);
        GetEvidencePayload p = (GetEvidencePayload) e.payload();
        assertThat(p.evidence()).isEmpty();
        assertThat(p.missing()).isEmpty();
        assertThat(e.status()).isEqualTo(AnalysisStatus.COMPLETE);
    }

    @Test
    void unknownAnalysisIdIsAnalysisExpired() {
        assertThatThrownBy(() -> serviceWith(List.of(ev("e1", 5)))
                .getEvidence("missing", List.of("e1"), 100))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.ANALYSIS_EXPIRED));
    }

    @Test
    void expiredAnalysisIdIsAnalysisExpired() {
        AnalysisResult expired = new AnalysisResult("A-1", "dylext", "r1", "analyze_impact", 1000, 0,
                List.of(), List.of(), Instant.now().minusSeconds(60), List.of(ev("e1", 5)));
        GetEvidenceService svc = new GetEvidenceService(new FakeStore(expired));
        assertThatThrownBy(() -> svc.getEvidence("A-1", List.of("e1"), 100))
                .isInstanceOf(DylextToolException.class)
                .satisfies(ex -> assertThat(((DylextToolException) ex).errorCode())
                        .isEqualTo(ErrorCode.ANALYSIS_EXPIRED));
    }
}
