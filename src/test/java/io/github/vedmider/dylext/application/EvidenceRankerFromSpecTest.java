package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.RankItem;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Authored from specs/S1.10-evidence-ranking.md, not from any implementation. */
class EvidenceRankerFromSpecTest {

    private static RankItem item(String id, int distance, ImpactCertainty c, double weight, int cost) {
        return new RankItem(id, distance, c, weight, cost);
    }

    private static List<String> ids(List<RankItem> items) {
        return items.stream().map(RankItem::id).toList();
    }

    @Test
    void lowerDistanceBeatsHeavierSignal() {
        var ranked = EvidenceRanker.rank(List.of(
                item("far-hot", 2, ImpactCertainty.CONFIRMED, 9.0, 1),
                item("near-cold", 1, ImpactCertainty.CONFIRMED, 0.0, 99)));
        assertThat(ids(ranked)).containsExactly("near-cold", "far-hot");
    }

    @Test
    void certaintyOrdersConfirmedThenPotentialThenUnknown() {
        var ranked = EvidenceRanker.rank(List.of(
                item("u", 1, ImpactCertainty.UNKNOWN, 0, 1),
                item("p", 1, ImpactCertainty.POTENTIAL_IMPACT, 0, 1),
                item("c", 1, ImpactCertainty.CONFIRMED, 0, 1)));
        assertThat(ids(ranked)).containsExactly("c", "p", "u");
    }

    @Test
    void higherSignalWeightFirstWhenDistanceAndCertaintyTie() {
        var ranked = EvidenceRanker.rank(List.of(
                item("cold", 1, ImpactCertainty.CONFIRMED, 0.1, 1),
                item("hot", 1, ImpactCertainty.CONFIRMED, 5.0, 1)));
        assertThat(ids(ranked)).containsExactly("hot", "cold");
    }

    @Test
    void cheaperItemFirstWhenOtherwiseEqual() {
        var ranked = EvidenceRanker.rank(List.of(
                item("big", 1, ImpactCertainty.CONFIRMED, 0, 500),
                item("small", 1, ImpactCertainty.CONFIRMED, 0, 10)));
        assertThat(ids(ranked)).containsExactly("small", "big");
    }

    @Test
    void fullyTiedItemsKeepOriginalOrder() {
        var ranked = EvidenceRanker.rank(List.of(
                item("a", 1, ImpactCertainty.CONFIRMED, 0, 5),
                item("b", 1, ImpactCertainty.CONFIRMED, 0, 5),
                item("c", 1, ImpactCertainty.CONFIRMED, 0, 5)));
        assertThat(ids(ranked)).containsExactly("a", "b", "c");
    }

    @Test
    void emptyAndSingleListsAreUnchanged() {
        assertThat(EvidenceRanker.rank(List.of())).isEmpty();
        assertThat(ids(EvidenceRanker.rank(List.of(item("x", 1, ImpactCertainty.CONFIRMED, 0, 1)))))
                .containsExactly("x");
    }

    @Test
    void eachFilesFirstRowRanksBeforeAnyFilesSecondRow() {
        var ranked = EvidenceRanker.rank(List.of(
                item("repo://r/BigTest.java#BigTest#a()", 1, ImpactCertainty.CONFIRMED, 0, 1),
                item("repo://r/BigTest.java#BigTest#b()", 1, ImpactCertainty.CONFIRMED, 0, 2),
                item("repo://r/BigTest.java#BigTest#c()", 1, ImpactCertainty.CONFIRMED, 0, 3),
                item("repo://r/OtherTest.java#OtherTest#x()", 1, ImpactCertainty.CONFIRMED, 0, 9)));

        assertThat(ids(ranked)).containsExactly("repo://r/BigTest.java#BigTest#a()",
                "repo://r/OtherTest.java#OtherTest#x()", "repo://r/BigTest.java#BigTest#b()",
                "repo://r/BigTest.java#BigTest#c()");
    }

    @Test
    void rankerNeitherAddsNorDropsItems() {
        var in = List.of(item("a", 3, ImpactCertainty.UNKNOWN, 0, 9), item("b", 1, ImpactCertainty.CONFIRMED, 2, 1),
                item("c", 2, ImpactCertainty.POTENTIAL_IMPACT, 1, 5));
        assertThat(ids(EvidenceRanker.rank(in))).containsExactlyInAnyOrder("a", "b", "c");
    }

    @Test
    void aPreciselyBoundRowRanksBeforeACheaperRowReachedOnlyThroughAFanOut() {
        var cheapFanOut = new io.github.vedmider.dylext.domain.analysis.Evidence("e1",
                io.github.vedmider.dylext.domain.analysis.EvidenceCategory.TEST_REF, "repo://r/T.java#T#cheap()", "T.java",
                1, 2, "rev", "dylext_ast", io.github.vedmider.dylext.domain.analysis.Freshness.VERIFIED, "void cheap()", 3, true);
        var exactTest = new io.github.vedmider.dylext.domain.analysis.Evidence("e2",
                io.github.vedmider.dylext.domain.analysis.EvidenceCategory.TEST_REF, "repo://r/CacheTest.java#CacheTest#hit()",
                "CacheTest.java", 1, 30, "rev", "dylext_ast", io.github.vedmider.dylext.domain.analysis.Freshness.VERIFIED,
                "void hit()", 90, true);
        var im = new io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact("r:Cache.java:Cache", List.of(),
                List.of("r:T.java:T#cheap()", "r:CacheTest.java:CacheTest#hit()"), true);

        var ranked = EvidenceRanker.rankDrafts(List.of(cheapFanOut, exactTest), im,
                java.util.Set.of("r:T.java:T#cheap()"));

        assertThat(ranked).extracting(io.github.vedmider.dylext.domain.analysis.Evidence::evidenceId)
                .containsExactly("e2", "e1");
    }
}
