package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.36-impact-depth.md, not from any implementation. */
class GlobalRankFromSpecTest {

    private static Evidence row(String id, EvidenceCategory cat, ImpactCertainty cert, int distance) {
        return new Evidence(id, cat, "repo://r/F" + id + ".java#T", "F" + id + ".java", 1, 1, "rev", "dylext_ast",
                Freshness.VERIFIED, "x", 1, true, cert).withDistance(distance);
    }

    @Test
    void aConfirmedTestRanksBeforeAPotentialCaller() {
        Evidence fanOutCaller = row("e1", EvidenceCategory.CALLER, ImpactCertainty.POTENTIAL_IMPACT, 1);
        Evidence confirmedCaller = row("e2", EvidenceCategory.CALLER, ImpactCertainty.CONFIRMED, 1);
        Evidence test = row("e3", EvidenceCategory.TEST_REF, ImpactCertainty.CONFIRMED, 1);
        Evidence typeRef = row("e4", EvidenceCategory.TYPE_REF, ImpactCertainty.POTENTIAL_IMPACT, 1);

        List<Evidence> ranked = EvidenceRanker.globalOrder(List.of(fanOutCaller, confirmedCaller, test, typeRef));

        assertThat(ranked).extracting(Evidence::evidenceId).containsExactly("e2", "e3", "e1", "e4");
    }

    @Test
    void withinOneCertaintyACloserRowRanksFirstThenTheCategoryOrder() {
        Evidence farCaller = row("e1", EvidenceCategory.CALLER, ImpactCertainty.POTENTIAL_IMPACT, 2);
        Evidence nearTypeRef = row("e2", EvidenceCategory.TYPE_REF, ImpactCertainty.POTENTIAL_IMPACT, 1);
        Evidence nearCaller = row("e3", EvidenceCategory.CALLER, ImpactCertainty.POTENTIAL_IMPACT, 1);

        List<Evidence> ranked = EvidenceRanker.globalOrder(List.of(farCaller, nearTypeRef, nearCaller));

        assertThat(ranked).extracting(Evidence::evidenceId).containsExactly("e3", "e2", "e1");
    }
}
