package io.github.vedmider.dylext.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.vedmider.dylext.domain.analysis.CompactEvidence;
import io.github.vedmider.dylext.domain.analysis.Evidence;
import io.github.vedmider.dylext.domain.analysis.EvidenceCategory;
import io.github.vedmider.dylext.domain.analysis.Freshness;
import io.github.vedmider.dylext.domain.analysis.ImpactCertainty;
import io.github.vedmider.dylext.domain.analysis.SymbolUri;
import io.github.vedmider.dylext.domain.analysis.Verbosity;
import io.github.vedmider.dylext.domain.port.in.ImpactUseCase.Impact;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Authored from specs/S5.29-identity-and-api-details.md (UC-G29.4 / G28.5), not from any implementation. */
class PerItemCertaintyFromSpecTest {

    private static Evidence row(String id, EvidenceCategory cat) {
        return new Evidence("PENDING", cat, SymbolUri.fromId(id), "A.java", 1, 2, "rev", "dylext_ast",
                Freshness.VERIFIED, "void m()", 3, false);
    }

    private static Map<String, ImpactCertainty> byId(List<Evidence> ranked) {
        return ranked.stream().collect(Collectors.toMap(e -> SymbolUri.toId(e.subjectUri()), Evidence::certainty));
    }

    @Test
    void typeRefsDoNotDowngradeConfirmedCallers() {
        Impact im = new Impact("r:T.java:T", List.of("r:A.java:A#a()"), List.of());
        Map<String, ImpactCertainty> callers = byId(EvidenceRanker.rankDrafts(
                List.of(row("r:A.java:A#a()", EvidenceCategory.CALLER)), im, Set.of()));
        Map<String, ImpactCertainty> typeRefs = byId(EvidenceRanker.rankDrafts(
                List.of(row("r:F.java:F#f", EvidenceCategory.TYPE_REF)), im, Set.of()));

        assertThat(callers).containsEntry("r:A.java:A#a()", ImpactCertainty.CONFIRMED);
        assertThat(typeRefs).containsEntry("r:F.java:F#f", ImpactCertainty.POTENTIAL_IMPACT);
    }

    @Test
    void aFanOutCallerIsPotentialAndAPreciseOneConfirmedInTheSameCategory() {
        Impact im = new Impact("r:T.java:T#m()", List.of("r:A.java:A#a()", "r:B.java:B#b()"), List.of());
        Map<String, ImpactCertainty> c = byId(EvidenceRanker.rankDrafts(List.of(row("r:A.java:A#a()",
                EvidenceCategory.CALLER), row("r:B.java:B#b()", EvidenceCategory.CALLER)), im, Set.of("r:B.java:B#b()")));
        assertThat(c).containsEntry("r:A.java:A#a()", ImpactCertainty.CONFIRMED)
                .containsEntry("r:B.java:B#b()", ImpactCertainty.POTENTIAL_IMPACT);
    }

    @Test
    void compactRowsStateCertaintyOnlyWhenNotConfirmed() {
        Impact im = new Impact("r:T.java:T#m()", List.of("r:A.java:A#a()", "r:B.java:B#b()"), List.of());
        Map<String, CompactEvidence> rows = EvidenceRanker.rankDrafts(List.of(row("r:A.java:A#a()",
                EvidenceCategory.CALLER), row("r:B.java:B#b()", EvidenceCategory.CALLER)), im, Set.of("r:B.java:B#b()"))
                .stream().map(e -> (CompactEvidence) EvidenceView.row(e, Verbosity.COMPACT))
                .collect(Collectors.toMap(CompactEvidence::sym, Function.identity()));
        assertThat(rows.get("A#a()").cert()).isNull();
        assertThat(rows.get("B#b()").cert()).isEqualTo("potential_impact");
    }

    @Test
    void certaintySurvivesMaterialization() {
        Evidence e = row("r:A.java:A#a()", EvidenceCategory.CALLER).withCertainty(ImpactCertainty.POTENTIAL_IMPACT);
        assertThat(e.withContent("x", 1, Freshness.VERIFIED).certainty()).isEqualTo(ImpactCertainty.POTENTIAL_IMPACT);
    }
}
